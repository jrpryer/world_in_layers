# world_in_layers
An interactive world map that visually displays data and news from around the world for education and discovery

**Status:** the interactive map is up and running. It has an Equal Earth base map, a layer panel, a timeline back to 1900, and a country focus panel, with five data layers: **News impact**, **Major earthquakes**, **Languages**, **Currency value** and **Currency areas**. News is collected around the clock from RSS feeds and GDELT, then located, classified Regional/Global and stored in PostgreSQL + PostGIS. The plan and the decisions behind it are in [docs/tooling-survey.md](docs/tooling-survey.md).

## Run it

You need JDK 21 or newer, and PostgreSQL with the PostGIS extension. Maven doesn't need to be installed; the wrapper (`mvnw`) downloads it on first run.

**One-time database setup:** create the `world_in_layers` role and two databases (`world_in_layers` for development, `world_in_layers_test` for the tests), each with PostGIS enabled. The exact SQL is in [config/application.properties.example](config/application.properties.example). Copy that file to `config/application.properties` and put the role's password in it; that copy is git-ignored. Flyway creates and updates the tables automatically at startup from `src/main/resources/db/migration/`. On a server, set `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD` instead.

```powershell
.\mvnw.cmd spring-boot:run
```

Then open <http://localhost:8080>. (On macOS/Linux/Git Bash use `./mvnw` instead of `.\mvnw.cmd`.) The app listens on `PORT` if that environment variable is set, otherwise 8080.

Run the tests (they use the `world_in_layers_test` database and never touch the internet):

```powershell
.\mvnw.cmd test
```

**Settings** (in `config/application.properties` or as environment variables):

| Setting | Default | What it does |
|---|---|---|
| `news.ingest.enabled` | `true` | Collect news on a timer (RSS every 15 min, GDELT as each 15-minute file appears) |
| `news.gdelt.backfill-hours` | `24` | On startup, also load this many past hours of GDELT files |
| `news.rss.interval` | `PT15M` | How often to read the RSS feeds |
| `currency.rates.offline` | `false` | Never fetch exchange rates (the tests set this) |

## Deploying

To run it on a Linux server (Arch: PostgreSQL + PostGIS, systemd, published through a Cloudflare Tunnel, nightly backups),
follow [DEPLOY.md](DEPLOY.md). The server files and database scripts are in [`deploy/`](deploy/).

## Admin mode (QA tools)

The QA tools run as a **separate instance of the app on your own computer**, with no login:

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=admin"
```

Then open <http://127.0.0.1:8090/admin/>. (Or run the `AdminApplication` class from an IDE.)

- **Separate from the public app:** admin mode is the `admin` profile. It only listens on 127.0.0.1, and refuses to start otherwise unless `admin.allow-remote=true` (use that only behind your own VPN or private network). The public app never turns this profile on, so every admin page and endpoint is a 404 there.
- **Works on any database:** it edits flags in whichever database it points at (`DATABASE_URL` etc.). To moderate a hosted deployment, run admin mode locally against the production database. The public app picks up every change within 30 seconds.
- **Collects no news:** admin mode only edits; the public app does the collecting.

What it can do:

| Tab | Actions |
|---|---|
| **Stories** | Search and filter collected stories, with the classifier's matched terms shown on each. **Promote** to Global, **Demote** to Regional, **Clear** the override, **Hide** / **Unhide**. A hidden story disappears from every layer, count and panel, and is never collected again (its row stays as a marker). |
| **Layers** | Show or hide a **whole layer**. **Review items** lists everything a layer currently shows, for any option, and hides individual items. An item is a country in a shading layer, a single earthquake, or a row id such as a currency code or language. |
| **Leaders** | Hide a leader from the country panels. |
| **Hidden** | Everything hidden, with notes; unhide from here. |

The classifier try-out page is part of admin mode too: <http://127.0.0.1:8090/admin/classifier.html>.

## News collection

1. **RSS feeds** (`src/main/resources/news/rss-feeds.yml`): 15 international outlets, read every 15 minutes. They provide real headlines and summaries. A national outlet can name its country, which is used when a story names none.
2. **GDELT** (the 15-minute event files from gdeltproject.org): about 200 English-language articles worldwide per file, each with where the event happened. The files carry no headlines, so titles are rebuilt from the article's web address (stories with no readable address are skipped). GDELT's search API isn't used because it rate-limits too aggressively.

Every story is then:
- **located:** for RSS, by the country whose name, demonym or capital the headline mentions most; for GDELT, by its event location.
- **classified** Regional or Global by the impact classifier.
- **flagged as a crisis** when it matches `news/crisis-terms.yml` (or, for GDELT, a violent event).
- **stored** once per URL in the `story` table.

Only headlines, summaries, links and dates are stored, never full articles.

## The map

- **2D and 3D:**
  - **2D** is the flat Equal Earth map (EPSG:8857, endorsed by the UN General Assembly in 2026), drawn with [OpenLayers](https://openlayers.org/) and [proj4js](https://proj4js.org/).
  - **3D** is a globe drawn with [MapLibre GL JS](https://maplibre.org/): drag to spin it, scroll or pinch to zoom. Close in, it shows an OpenStreetMap street map (via OpenFreeMap), and the countries and regions come from Overture Maps tiles (see [`tools/divisions/`](tools/divisions/README.md)).
  - The **2D / 3D** switch sits above the zoom buttons. Both views show the same layers, tooltips, selection and search.
  - All libraries are served from Maven WebJars: no Node build, no CDN.
- **Base map:** on the flat map, Natural Earth country shapes (the 1:110m set for the world view; the 1:50m set loads in the background for zoomed-in views). Toggles:
  - country borders
  - **states, provinces & regions** (about 3,900 subdivisions worldwide from Overture Maps, loaded the first time it's switched on). Hovering one names it with its region and country, e.g. "Highland · Unitary district · Scotland · United Kingdom", and clicking one opens its country with the state named.
  - the latitude/longitude grid
- **Search:** "Find a country, state, city, or geographic feature" covers about 18,000 names: countries, states and provinces, regions such as Scotland or the Canary Islands, about 7,300 cities, and mountain ranges, deserts, seas, lakes, rivers and peaks. It loads the first time it's used.
  - A state or region is shaded and opens its country.
  - A city or feature gets a labelled pin.
- **Layers:** the panel is built from `GET /api/layers`, so a new server-side layer appears automatically, with its options, legend and data credit.
- **Update button:** in the Layers panel. It collects the latest news, earthquakes and exchange rates right away. One visitor's update refreshes the data for everyone, so it's limited to once every 15 minutes for the whole site. Collection also runs on its own schedule, so a page refresh shows data at most about 15 minutes old.
- **Timeline:** goes year by year from 1900, then month by month for the last 12 months, then Now. Layers that only have present-day data are hidden, with a note, when you move into the past.
- **Country focus:** click a country or use the search box. The map zooms to it and opens a panel with its current leaders and a section from every layer that has data for it.
- **Per-visitor state:** layers, options, timeline position, selected country, map view, theme and 2D/3D all live in the page URL and nowhere else. Nothing is shared between visitors, and any view can be shared as a link.
- **Light and dark mode:** the ◐ / ☀ / ☾ switch next to the title. ◐ follows the operating system, and the choice is kept in the URL (`theme=light|dark`). **On phones**, the panels become collapsible sheets.

## Project layout

| Path | What it is |
|---|---|
| `src/main/java/.../layers/` | The data-layer contract every map layer implements |
| `src/main/java/.../layers/news/` | News impact (stories per country, last 72 hours or by month) |
| `src/main/java/.../layers/earthquakes/` | Major earthquakes (USGS, live, back to 1900) |
| `src/main/java/.../layers/languages/` | Languages spoken today (Unicode CLDR) |
| `src/main/java/.../layers/currency/` | Currency value (today's rates) and currency areas (CLDR history back to 1900) |
| `src/main/java/.../news/` | News collection: RSS and GDELT ingesters, locating, crisis flags, storage |
| `src/main/resources/news/` | The RSS feed list and crisis terms |
| `src/main/java/.../classify/` | The news impact classifier (plain Java) |
| `src/main/java/.../api/` | Public REST endpoints (all read-only) |
| `src/main/java/.../admin/` | Admin mode: QA API, classifier try-out, safety check |
| `src/main/java/.../visibility/` | What the admin has hidden, applied to every public response |
| `src/main/resources/admin-static/` | Admin pages (served only in admin mode) |
| `src/main/resources/static/` | The map page: `index.html`, `css/map.css`, `js/*.js` (one module per concern) |
| `src/main/resources/static/data/` | Natural Earth country shapes, Overture subdivision shapes, and the search index (`places.json`), **generated** |
| `src/main/resources/data/` | CLDR language and currency data, **generated** |
| `src/main/resources/db/migration/` | Database schema, applied by Flyway (`V1__story.sql`, …) |
| `config/application.properties.example` | Template for local settings such as the database password |
| `src/main/resources/keywords/` | Hand-written classifier keyword lists |
| `src/main/resources/reference/` | Country and leader lists, **generated** from Wikidata |
| `scripts/PrepareMapData.java` | Regenerates the borders, search index, language and currency data from pinned releases |
| `tools/divisions/` | Builds the globe's country and region tiles and the flat map's subdivisions from Overture Maps (not part of the app's build) |
| `scripts/RefreshReferenceLists.java` | Regenerates the country and leader lists from Wikidata |

Both scripts need only a JDK. Run them from the repository root with `java scripts/<Name>.java`, then review the git diff before committing the regenerated files.

## Adding a data layer

Every map layer (news impact, disasters, relations, travel advisories, …) is one Java class:

1. Implement `layers.DataLayer` and annotate it with `@Component`.
2. In `descriptor()`, give it:
   - an id, title, group and data credit
   - a **kind**:
     - `REGION_SHADING`: colour the existing country shapes. Only one is on at a time.
     - `AREAS`: shapes with their own outlines, independent of borders, drawn on their own map layer.
     - `LINES`
     - `POINTS`
   - **time support**: `PRESENT_ONLY`, `RECENT_MONTHS` or `FULL_TIMELINE`
   - any **options** (drop-downs) the visitor can change
3. In `features(query)`, return GeoJSON for the requested time and options.
   - Put the number that drives colour, density or size in each feature's `value` property, and the tooltip text in `label`. An optional `url` property links to more detail.
   - Shading features carry a `region` (ISO code) and no geometry. Area features carry their own `Polygon`/`MultiPolygon` (`Geometry.polygon(...)`).
   - Include a `legend`: linear (`new Legend(...)`), logarithmic for values spanning orders of magnitude (`Legend.log(...)`), or named classes (`Legend.categories(...)`).
   - Optionally include a `summary` table, shown under the legend (e.g. "Most valuable currencies").
4. Optionally, implement `countrySection(iso, query)` to add a section to the country panel. Rows can link out (`new Row(label, value, url)`), as the news headlines do.

That's all: the layer panel, legend, timeline handling and country panel pick it up with no front-end change. `LanguagesLayer`, `EarthquakesLayer`, `NewsImpactLayer` and the two currency layers are worked examples.

## Impact classifier

Each news story is **Regional** or **Global** ([decision D1](docs/tooling-survey.md#d1-impact-tiers-regional-and-global)). It is Global if its title or summary mentions a keyword from the lists, a current head of state or government, or a country other than the one where it happened. Try it in admin mode at <http://127.0.0.1:8090/admin/classifier.html>, and correct individual stories on the admin Stories tab.

- **Keywords:** edit the YAML files in `src/main/resources/keywords/`. Every file there is loaded.
- **Countries and leaders:** regenerate them with `java scripts/RefreshReferenceLists.java`. Lasting corrections go in that script's `DISPLAY_NAMES` / `EXTRA_*` / `SKIP_*` tables.
- When you fix a misclassified story, add it to `src/test/resources/sample-headlines.yml` so it stays fixed.

## API

All public endpoints are read-only, except `POST /api/refresh`, which only fetches fresh data and has a site-wide cooldown. (The admin API, `/admin/api/*`, exists only in admin mode.)

| Endpoint | Returns |
|---|---|
| `GET /api/layers` | Every registered layer: kind, time support, options, data credit |
| `GET /api/layers/{id}?at=YYYY-MM\|YYYY&<option>=<value>` | A layer's GeoJSON and legend (omit `at` for the present) |
| `GET /api/countries/{iso}?at=…&<layer>.<option>=…` | A country's current leaders plus each layer's section |
| `GET /api/status` | When data was last collected, and when the next manual update is allowed |
| `POST /api/refresh` | The Update button: collect news, earthquakes and rates now (429 within 15 min of the last one) |
| `GET /actuator/health` | Health check for hosting platforms |

Errors come back as RFC 9457 problem details. The `detail` field says what went wrong, e.g. `Layer 'languages' has no language 'zz'`.

## Data sources

| Data | Source | License |
|---|---|---|
| Country shapes (flat map); cities and geographic features for search | [Natural Earth](https://www.naturalearthdata.com/) v5.1.2 | Public domain |
| Country and region shapes on the globe; states, provinces & regions | [Overture Maps](https://overturemaps.org/) divisions (from [OpenStreetMap](https://www.openstreetmap.org/copyright)) | ODbL |
| The globe's close-up street map | [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, served by [OpenFreeMap](https://openfreemap.org/) | ODbL |
| Languages | [Unicode CLDR](https://cldr.unicode.org/) release 49 | Unicode License v3 |
| Earthquakes | [USGS earthquake catalogue](https://earthquake.usgs.gov/fdsnws/event/1/) (fetched live, cached) | Public domain (US government) |
| Countries, capitals, leaders, FIPS codes | [Wikidata](https://www.wikidata.org/) | CC0 |
| News headlines | The outlets in `news/rss-feeds.yml` (headline, summary and link only) | Each outlet's terms |
| News events | [The GDELT Project](https://www.gdeltproject.org/) 2.0 event files | Free use with attribution |
| Currencies used per country (since 1900) | [Unicode CLDR](https://cldr.unicode.org/) release 49 | Unicode License v3 |
| Exchange rates | [Rates By Exchange Rate API](https://www.exchangerate-api.com); fallback: [European Central Bank](https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html) | Attribution required / free reuse |
