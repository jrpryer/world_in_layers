# Deploying World in Layers on an Arch Linux server

The whole app is one Java program (a Spring Boot jar, with every map file inside it) plus a PostgreSQL
database with PostGIS. On the server it looks like this:

```
visitors ──HTTPS──▶ Cloudflare ◀── tunnel ── cloudflared ──▶ the app (127.0.0.1:8080) ──▶ PostgreSQL (localhost)
                                (outbound)                     │
                                                               └── fetches news, quakes, weather, map tiles... (HTTPS out)
```

A Cloudflare Tunnel publishes the site: `cloudflared` on the server connects *out* to Cloudflare, which serves
your domain over HTTPS. Nothing on the server listens to the internet: no web ports to open, no certificates
to manage.

Everything server-side lives in [`deploy/`](deploy/):

| File | What it's for |
|---|---|
| `sql/01-create-database.sql` | One-time: the app's database role, the database and PostGIS |
| `sql/02-reset-database.sql` | Build the database anew (deletes everything in it) |
| `sql/03-check-database.sql` | Health report: versions, migrations applied, news collected |
| `world-in-layers.service` | Runs the app under systemd, as its own unprivileged user |
| `env.example` | The app's settings (database login, port, optional schedule key) |
| `deploy.sh` | Pull, build, install, restart, check, and roll back if it fails |
| `world-in-layers-backup.service` / `.timer` | Nightly database backup, the last 14 kept |
| `cloudflared.yml.example` | The tunnel's settings, if you'd rather keep them in a file than in the dashboard |

The tables aren't in these scripts: the app creates and upgrades them itself on start-up (Flyway,
`src/main/resources/db/migration`), so a new version that changes the schema needs no manual step.

## What you need

- An Arch Linux server with about **1 GB of free memory** and outbound internet access (the app collects
  news and live data itself).
- A **domain on Cloudflare** (its DNS managed by Cloudflare; the free plan is fine).
- SSH access with `sudo`.

## One-time setup

Run these on the server.

### 1. Install the packages

```bash
sudo pacman -Syu --needed jdk21-openjdk postgresql postgis git cloudflared
```

### 2. Start PostgreSQL

```bash
sudo -iu postgres initdb -D /var/lib/postgres/data --locale=C.UTF-8 --encoding=UTF8 --data-checksums \
     --auth-local=peer --auth-host=scram-sha-256
sudo systemctl enable --now postgresql
```

PostgreSQL only listens on `localhost`; leave it that way.

### 3. Get the code

```bash
git clone git@github.com:jrpryer/world_in_layers.git ~/world_in_layers
cd ~/world_in_layers
```

(If the repository is private, add the server's SSH key to GitHub first, or clone over HTTPS with a token.)

### 4. Create the database

```bash
sudo -u postgres psql -f deploy/sql/01-create-database.sql
```

It asks you to choose the app's database password. Keep it for the next step.

### 5. Create the app's user, folder and settings

```bash
sudo useradd --system --home-dir /opt/world-in-layers --shell /usr/bin/nologin world-in-layers
sudo install -d -m 755 -o root -g root /opt/world-in-layers
sudo install -d -m 755 /etc/world-in-layers
sudo install -m 600 deploy/env.example /etc/world-in-layers/env
sudo nano /etc/world-in-layers/env        # put the password from step 4 in DATABASE_PASSWORD
```

### 6. Install the service, build and start

```bash
sudo install -m 644 deploy/world-in-layers.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable world-in-layers
./deploy/deploy.sh
```

`deploy.sh` builds the jar (the first build downloads Maven and the libraries, a few minutes), installs it
in `/opt/world-in-layers/app.jar`, starts the service and waits for it to report healthy. On its first
start the app creates its tables, and within a minute it begins collecting news.

### 7. The globe's countries and regions

The globe draws countries, states and provinces from one tile file (about 330 MB), built from Overture Maps
(OpenStreetMap's borders and coastlines, so they match the close-up map at every zoom). It isn't in git: build
it once, on your development machine or on the server. The build streams about 5 GB from Overture's public
bucket, keeps about 0.6 GB, and needs a few GB of memory for a minute or two:

```bash
./mvnw -q -f tools/divisions/pom.xml compile exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.FetchDivisions
./mvnw -q -f tools/divisions/pom.xml exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.BuildDivisionTiles
```

Then put it where the app reads it (built elsewhere? `scp` it to the server first):

```bash
sudo install -d -m 755 /var/lib/world-in-layers
sudo install -m 644 tools/divisions/work/divisions.pmtiles /var/lib/world-in-layers/
```

`env.example` already points the app there (`DIVISIONS_TILES`). A rebuilt file is picked up within ten
seconds, with no restart. Without it the globe still works, with the flat map's simpler shapes.
See [`tools/divisions/README.md`](tools/divisions/README.md) for refreshing the shapes.

### 8. Publish it with a Cloudflare Tunnel

1. In the Cloudflare dashboard, open **Zero Trust → Networks → Tunnels** and **create a tunnel** (type
   *Cloudflared*), named e.g. `world-in-layers`. Cloudflare shows an install command with a token.
2. On the server, install the tunnel as a service with that token (it starts now and at every boot):

   ```bash
   sudo cloudflared service install <TOKEN>
   ```

3. Back in the dashboard, on the tunnel's **public hostname** (published application) tab, add your
   hostname, e.g. `map.example.com`, with service type **HTTP** and URL **`localhost:8080`**.

The site is up at `https://map.example.com` within a minute. Cloudflare creates the DNS record and handles
the certificate.

(Prefer the tunnel's settings in a file? See `deploy/cloudflared.yml.example`.)

### 9. Firewall

With the tunnel, nothing needs to come in except SSH. With `ufw`:

```bash
sudo pacman -S --needed ufw
sudo ufw allow ssh
sudo ufw enable && sudo systemctl enable --now ufw
```

### 10. Nightly backups

```bash
sudo install -d -m 700 -o postgres -g postgres /var/backups/world-in-layers
sudo install -m 644 deploy/world-in-layers-backup.service deploy/world-in-layers-backup.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now world-in-layers-backup.timer
```

## Updating

Push from your development machine (after the tests pass there), then on the server:

```bash
cd ~/world_in_layers && ./deploy/deploy.sh
```

It pulls, builds, swaps the jar, restarts and waits for the health check. If the new version doesn't come up
within two minutes it prints the log and puts the previous jar back. Schema changes are applied on start by
the app itself. It also warns if the globe's shape tiles (step 7) aren't there.

The shape tiles aren't part of the build, so updating the code leaves them as they are. To refresh them from a
newer Overture release, follow [`tools/divisions/README.md`](tools/divisions/README.md) on your development
machine (it also regenerates the flat map's subdivisions and the search index; commit those), then copy the
new `divisions.pmtiles` over the old one as in step 7. The app picks it up within ten seconds.

## The database

**Check it** (as the app's role; it asks for the password):

```bash
psql -h localhost -U world_in_layers -d world_in_layers -f deploy/sql/03-check-database.sql
```

**Build it anew** (deletes all collected news, hidden stories and overrides):

```bash
sudo systemctl stop world-in-layers
sudo -u postgres psql -v confirm=yes -f deploy/sql/02-reset-database.sql
sudo systemctl start world-in-layers          # recreates the tables
```

**Backups** are in `/var/backups/world-in-layers` (one a night, 14 kept). To restore one:

```bash
sudo systemctl stop world-in-layers
sudo -u postgres psql -v confirm=yes -f deploy/sql/02-reset-database.sql
sudo -u postgres pg_restore --no-owner --role=world_in_layers -d world_in_layers \
     /var/backups/world-in-layers/world_in_layers-YYYYMMDD-HHMM.dump
sudo systemctl start world-in-layers
```

A backup now, by hand: `sudo systemctl start world-in-layers-backup`.

**Bringing your development data across** (optional; a fresh server collects its own news within hours, so
this only matters for stories you've hidden or promoted). On your development machine:

```powershell
pg_dump -h localhost -U world_in_layers -d world_in_layers --data-only --table=story --table=hidden_item -f wil-data.sql
scp wil-data.sql you@your-server:
```

Then on the server, after the app has started once (so the tables exist):

```bash
sudo systemctl stop world-in-layers
psql -h localhost -U world_in_layers -d world_in_layers -c 'TRUNCATE story, hidden_item'
psql -h localhost -U world_in_layers -d world_in_layers -f ~/wil-data.sql
sudo systemctl start world-in-layers
```

## Admin tools (hiding stories, promoting and demoting)

The admin tools have no login by design, so they never run on the server. Run them on your own computer
against the server's database, through an SSH tunnel:

```powershell
ssh -N -L 15432:localhost:5432 you@your-server
```

and in a second terminal, from your checkout:

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://localhost:15432/world_in_layers'
$env:SPRING_DATASOURCE_PASSWORD = '<the server app password>'
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=admin"
```

Then open `http://127.0.0.1:8090/admin/`. (The `SPRING_DATASOURCE_*` names matter: they override the local
password in `config/application.properties`.) The public site picks up every change within 30 seconds.

## When something's wrong

| Look at | Command |
|---|---|
| Is it running? | `systemctl status world-in-layers` |
| Its log, live | `journalctl -u world-in-layers -f` |
| Its health | `curl -s http://127.0.0.1:8080/actuator/health` |
| The tunnel | `journalctl -u cloudflared -n 50`, and its status (Healthy) in the Cloudflare dashboard |
| The database | `deploy/sql/03-check-database.sql` (above) |

- **"password authentication failed"**: the password in `/etc/world-in-layers/env` doesn't match the role's.
  Set it again with `sudo -u postgres psql -c '\password world_in_layers'`, update the file, restart.
- **"extension postgis is not available"**: install the `postgis` package, then run
  `deploy/sql/01-create-database.sql` again (it's safe to re-run).
- **After a `pacman -Syu` with a new PostgreSQL major version**, the server won't start until the data is
  upgraded with `pg_upgrade` (see the Arch wiki's PostgreSQL page). To upgrade on your own schedule, add
  `IgnorePkg = postgresql postgresql-libs postgis` to `/etc/pacman.conf` and lift it when you're ready.
- **Cloudflare shows "Bad gateway" (502)**: the tunnel works but the app isn't answering on `localhost:8080`;
  check `systemctl status world-in-layers` and the health URL above.
- **Some layers say "Couldn't load"**: an outside source is down or slow; the app keeps the last good copy
  and tries again on its own. The log names the source.

## Good to know

- **Non-commercial use only.** Two data sources require it: the historical borders (CShapes 2.0, CC BY-NC-SA)
  and the volcano data (Smithsonian GVP). The site credits every source on the map.
- **No API keys** are needed: every outside source the app uses is free and open. The only account is
  Cloudflare's, for the tunnel.
- **Cloudflare settings:** leave **Rocket Loader** off (it rewrites scripts and can break the map's
  JavaScript modules). Caching needs nothing: the app tells Cloudflare and browsers to check its scripts on
  every load, so an update shows at once.
- **Map tiles** for the globe's close-up (OpenStreetMap, via OpenFreeMap) are fetched by the server and cached
  in memory (64 MB), so visitors' browsers only ever talk to your site.
- **Countries and regions** on the globe and the flat map's states come from Overture Maps (ODbL, derived from
  OpenStreetMap); the map credits them. The globe's tile file is read straight from disk (step 7).
- **Memory:** the service caps the Java heap at 768 MB (`-Xmx768m` in the service file); raise it there if
  the log shows out-of-memory errors.
- **Port:** the app listens on `127.0.0.1:8080`. To change it, set `PORT` in `/etc/world-in-layers/env` and the
  tunnel's service URL.
- **Admin pages** never reach the tunnel: the public app doesn't include them (they only exist in the local
  `admin` profile).
