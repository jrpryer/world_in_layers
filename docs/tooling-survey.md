# Tooling Survey — world_in_layers

A first pass at the tools, libraries, data sources and hosting options that could build the three parts of the project:

1. **Ingest & classify** — collect world news, tag it by country, and sort it into *Regional / Global* impact (see [D1](#d1-impact-tiers-regional-and-global)), plus a *disaster / crisis* track.
2. **Interactive map** — an Equal Earth world map with layers you can toggle, a focus view per country, and a timeline.
3. **Web hosting** — deployed on your own domain, with no settings shared between visitors.

This is a survey, not a decision. Each section ends with a **starting pick** that is easy to change later.

_Last checked: 2026-11-30_

---

## 0. The big picture

```
 ┌───────────────────────── Java backend (Spring Boot) ─────────────────────────┐
 │                                                                               │
 │  Scheduled ingesters ──► Classifier ──► PostgreSQL + PostGIS ◄── REST/GeoJSON │
 │  (GDELT, RSS, disaster     (keywords,      (articles, events,        API      │
 │   feeds, advisories)        geoparsing)     borders, layers)          │       │
 └───────────────────────────────────────────────────────────────────────┼───────┘
                                                                         │
                         Browser (JavaScript map library, Equal Earth) ◄─┘
                         layer toggles · country focus · timeline (state kept in the browser)
```

**Key point:** even though the app is Java, **the map itself has to be drawn by JavaScript in the browser.** Java's job is to collect the data, store it, and serve it as JSON/GeoJSON. Every serious interactive web map runs in the browser.

---

## 1. Projection: Equal Earth

- The UN General Assembly **endorsed the Equal Earth projection on 2026-09-04**. The resolution is non-binding and does not ban Mercator ([Visual Capitalist](https://www.visualcapitalist.com/mapped-new-world-map-un-endorsed-equal-earth/), [The Conversation](https://theconversation.com/as-the-un-adopts-an-equal-world-map-meet-the-three-geographers-who-disputed-how-the-earth-was-charted-2000-years-ago-293297), [Wikipedia](https://en.wikipedia.org/wiki/Equal_Earth_projection)).
- The CRS code is **EPSG:8857** (WGS 84 / Equal Earth Greenwich). EPSG:8858 (Americas-centred) and EPSG:8859 (Asia-Pacific-centred) are the same projection with a different central meridian. They could help when re-centering on a focused country ([epsg.io/8857](https://epsg.io/8857)).
- **Support today:**

| Tool | Equal Earth support |
|---|---|
| **d3-geo** (JS) | Built in: `d3.geoEqualEarth()` |
| **OpenLayers** (JS) | Through proj4js; there is an [official example](https://openlayers.org/en/latest/examples/equal-earth-geojson.html) |
| **PostGIS** (DB) | `ST_Transform(geom, 8857)`, which uses PROJ (Equal Earth has been in PROJ since 5.2) |
| **GeoServer** (Java server) | Any EPSG code, including 8857 |
| **MapLibre GL / Mapbox GL** | ❌ Web Mercator / globe only, so **not a fit** |
| **Leaflet** | ⚠️ Mercator-first; the Proj4Leaflet plugin works, but awkwardly |
| **proj4j** (Java) | ⚠️ Unconfirmed. Not needed if the browser or PostGIS handles the projection |

---

## 2. Data sources

### 2a. News ingestion

| Source | What it gives you | Cost / access | Notes |
|---|---|---|---|
| **[GDELT 2.0](https://www.gdeltproject.org/)** | Worldwide news in 65+ languages, updated every 15 min; events with country codes, conflict/cooperation scores (CAMEO / Goldstein) and tone | Free, no key | **Best single fit.** The DOC 2.0 API searches the past year and the GEO API the past week; raw event files go back to 1979 |
| RSS/Atom feeds (Reuters, AP, BBC, Al Jazeera, regional outlets) | Headlines + links from sources you choose | Free | Easy to control. Respect each site's terms |
| Commercial news APIs (NewsAPI.org, NewsData.io, Event Registry / NewsAPI.ai, GNews, Mediastack) | Cleaner article metadata, some with categories/sentiment | Free tiers are limited; paid tiers cost money | Check free-tier rules carefully. Some forbid production use or delay results |
| Wikipedia "Current events" portal + Wikidata | Curated major events by date | Free | Good for the **historical timeline** |

> **Copyright note:** store the headline, link, source, date, short snippet and your tags, **not full article text**. Prefer APIs and RSS over raw scraping, and honour `robots.txt`.

### 2b. Disasters & crises

| Source | Coverage | Access |
|---|---|---|
| **[GDACS](https://www.gdacs.org/)** (UN/EU) | Earthquakes, cyclones, floods, volcanoes, droughts with green/orange/red alert levels | Free RSS/JSON, no key |
| **[USGS Earthquake feeds](https://earthquake.usgs.gov/earthquakes/feed/)** | Global earthquakes, GeoJSON | Free |
| **[NASA EONET](https://eonet.gsfc.nasa.gov/)** | Wildfires, storms, volcanoes, sea ice (natural events) | Free |
| **[ReliefWeb API](https://apidoc.reliefweb.int/)** (UN OCHA) | Humanitarian crises, disasters, situation reports | Free; needs a registered `appname` |
| [ACLED](https://acleddata.com/) / [UCDP](https://ucdp.uu.se/) | Armed conflict events (UCDP has history back to 1946/1989) | ACLED needs registration and has license terms; UCDP is open |

### 2c. Borders (current & historical)

| Dataset | Use | License |
|---|---|---|
| **[Natural Earth](https://www.naturalearthdata.com/)** | Countries (admin-0), states/provinces (admin-1); offers "point-of-view" variants for disputed borders | Public domain ✅ |
| **[geoBoundaries](https://www.geoboundaries.org/)** | More detailed admin levels (ADM0–ADM5) | Open (CC-BY) ✅ |
| GADM | Very detailed admin levels | ⚠️ Non-commercial only |
| **[CShapes 2.0](https://icr.ethz.ch/data/cshapes/)** | State borders by date, **1886 → ~2019** | Open (academic). Ideal for the timeline's "year by year back to 1900" |
| [historical-basemaps](https://github.com/aourednik/historical-basemaps) | Ready-made GeoJSON world maps by year | Open; self-described work in progress |

> Borders are political. Pick one point of view (e.g. Natural Earth's default or UN view) and say so on the site.

### 2d. Country focus panel

| Need | Source |
|---|---|
| **Travel status** | US State Dept travel advisories (an official-looking JSON endpoint at `cadataapi.state.gov`, documented by [apis.io](https://apis.io/apis/state-dept/state-dept-travel-advisories-api/); still **to verify**) · UK FCDO advice through the GOV.UK Content API · Canada/Australia publish their own (to verify) |
| **Notable relations** | GDELT events between country pairs (actor1 ↔ actor2), averaged on the Goldstein cooperation/conflict scale over 72h/30d. Optional extras: UN voting data, OpenSanctions (license terms apply) |
| **Basic facts** | REST Countries, Wikidata, World Bank API |

### 2e. Language spread beyond borders

**Decided: present day only, from CLDR.** See [D3](#d3-languages-layer-present-day-only).

- **[Unicode CLDR](https://cldr.unicode.org/)** `territoryInfo`: estimated speaker population for each language in each country. A good baseline for "where is language X spoken outside its home country." ⭐ Chosen.
- **[Glottolog](https://glottolog.org/)**: open catalogue of languages with coordinates (CC-BY).
- *(Deferred)* **Your own data:** GDELT records each article's source language, so you could measure *which languages are covering country X* over time.
- *(Deferred, paid)* Ethnologue is the gold standard.

---

## 3. Java backend tooling

| Concern | Starting pick | Alternatives |
|---|---|---|
| Framework | **Spring Boot 3.x** (works with your installed JDK 21) | Quarkus, Micronaut, Javalin (lighter) |
| Build | **Gradle or Maven wrapper** (generated by [start.spring.io](https://start.spring.io)), so no global install is needed | — |
| Scheduling ingest jobs | Spring `@Scheduled` | Quartz, JobRunr (has a dashboard) |
| HTTP / RSS / HTML | Java `HttpClient`, **Rome** (RSS/Atom), **Jsoup** (HTML) | Readability4J (pulls the main article text) |
| Keyword classification | Rules engine of your own + **PostgreSQL full-text search** or **Apache Lucene** analyzers (stemming, many languages) | — |
| Language detection | **Lingua** (JVM, very accurate) | Apache Tika, OpenNLP |
| "Which country is this about?" | **CLAVIN** (Java geoparser using the GeoNames gazetteer) + GDELT's own country tags | Apache OpenNLP NER (Stanford CoreNLP is GPL, so watch the license) |
| Optional smarter classification | An LLM pass on articles where keyword rules are unclear (Anthropic publishes an official Java SDK) | — |
| Geometry in Java | **JTS** (LocationTech) + **Hibernate Spatial** | GeoTools (large, full GIS toolkit) |
| Database | **PostgreSQL + PostGIS** | + TimescaleDB if time-series queries get heavy |
| Migrations | **Flyway** | Liquibase |
| Map tile / feature server (optional, later) | **GeoServer** (Java, serves any EPSG including 8857) | Serve plain GeoJSON/TopoJSON from Spring at first |

**Classifying impact:** decided. It is a keyword lookup with manual promote/demote QA; see [D1](#d1-impact-tiers-regional-and-global). Coverage counts and GDELT scores could become extra signals later, once the QA loop shows where keywords fall short.

---

## 4. Map / frontend tooling

| Option | Pros | Cons |
|---|---|---|
| **OpenLayers + proj4js** ⭐ | Real map engine: layers on/off, zoom/pan, clicking a country, vector + raster layers, official Equal Earth example | Plainer look out of the box |
| **D3.js (d3-geo)** | Built-in Equal Earth, full visual control, great for choropleths and animated transitions | You build zoom, hit-testing and layers yourself; SVG slows down with very detailed borders (use Canvas) |
| Vaadin (pure Java UI) | Write the UI in Java; its Map component is built on OpenLayers | Keeps state on the server for every visitor (heavier hosting); custom-projection support needs checking |
| MapLibre / Leaflet | Popular and fast | ❌ Wrong projection (see §1) |

**Starting pick:** OpenLayers + proj4js for the map, with D3 helpers (scales, colour ramps, the timeline scrubber).

Supporting tools:
- **[Mapshaper](https://mapshaper.org/)** / **TopoJSON**: shrink border files 10–50× so the map loads fast.
- **[QGIS](https://qgis.org/)** (desktop, free): inspect and fix geodata, and preview it in EPSG:8857.
- UI shell: start with plain HTML + JS modules served by Spring (no Node needed). Move to **Vite + Svelte/React** if the UI grows.

---

## 5. Hosting, domain & per-visitor isolation

### Keeping each visitor's session separate (requirement 3)
- Make the public API **read-only and stateless**. Nothing a visitor does can change what another visitor sees.
- Keep all view state (layers on/off, selected country, timeline position) **in the browser**: in-memory JS plus the **URL query string** (e.g. `?country=KE&t=2025-06&layers=borders,crisis`). That also makes views shareable and bookmarkable.
- Use `sessionStorage` (per tab, cleared on close) instead of `localStorage` if anything must survive a page refresh.
- Admin features (editing keyword lists, re-running ingest) go behind **Spring Security** on a separate path.

### Packaging
- **Jib** (Gradle/Maven plugin) builds container images **without Docker installed**.
- Docker Desktop or Podman are useful locally for running PostGIS (`postgis/postgis` image). The alternative is the native PostgreSQL Windows installer + Stack Builder → PostGIS.

### Where to run it

| Option | Fit | Notes |
|---|---|---|
| **VPS** (Hetzner, DigitalOcean, Linode) + Docker Compose + **Caddy** | ⭐ Cheapest for an always-on scraper + database | You manage updates/backups; Caddy handles HTTPS automatically |
| PaaS (Render, Railway, Fly.io) | Easiest deploys, managed Postgres | Confirm **PostGIS** support and always-on workers on the plan you pick |
| Big cloud (AWS ECS/Beanstalk + RDS, GCP Cloud Run + Cloud SQL, Azure) | Scales furthest; RDS and Cloud SQL both support PostGIS | More setup and cost; scale-to-zero platforms need a separate scheduled job for ingest |

### Domain & delivery
- Registrar: Cloudflare Registrar, Porkbun, Namecheap, etc. Point an A/CNAME record at the host.
- **Cloudflare** (free tier) in front: CDN caching for the large, rarely-changing border files, plus DDoS protection.
- **GitHub Actions** (the repo is already on GitHub): build → test → push image → deploy.

---

## 6. What to install locally

| Tool | Status on this machine |
|---|---|
| JDK 21 (Temurin) | ✅ installed |
| Maven / Gradle | ❌ not needed globally if you use the generated wrapper (`mvnw` / `gradlew`) |
| Docker Desktop or Podman | ❌ optional (handy for local PostGIS) |
| PostgreSQL + PostGIS | ❌ needed (natively or in Docker) |
| Node.js | ❌ only if you adopt a JS build tool (Vite) |
| IDE | IntelliJ IDEA Community or VS Code + Java extensions |
| QGIS | Recommended for geodata work |

---

## 7. Suggested build order

**Done (2026-11-30):**
- Spring Boot 4.2 skeleton.
- The step-4 classifier with keyword lists and Wikidata-generated country and leader lists.
- The layer contract (D5) and the read-only layer API.
- **Map v0** (step 2): an OpenLayers + proj4 Equal Earth map.
  - Natural Earth borders at two detail levels, and a lat/long grid.
  - Hover tooltips, click or search to focus a country, and a country panel.
  - The layer panel and timeline, with URL-based per-visitor state.
  - Light/dark and phone layouts.
- **Layers:** Major earthquakes (step 6's first hazard source, with the timeline back to 1900) and Languages (step 9).
- 58 passing tests.

- An `AREAS` layer kind for free-standing shapes, checked on the map with sample shapes.
- **Database:** local PostgreSQL 19 + PostGIS 3.7, with separate dev and test databases and an app role (not the admin). Flyway's V1 migration creates the `story` table with the D1 QA columns. 64 passing tests.

- **News collection** (D6): RSS + GDELT, located, classified and crisis-flagged, feeding the News impact layer and the country panel's headlines.
- **Currency layers** (D7).
- The layer contract gained link rows, summary tables, and log-scale and category legends. 85 passing tests.

- **Admin mode** (D8): local-only QA tools to promote, demote and hide stories, and to hide whole layers, layer items and leaders. 90 passing tests.

- **Map round 2:** a 3D globe with a 2D/3D switch (D9), states/provinces and a gazetteer search for places and features (D10), an Update button with a site-wide 15-minute cooldown (D11), speaker totals and a "biggest first" language list (D3), and smooth live redrawing while panning and zooming. 92 passing tests.

**Not started:** news retention, relations, travel advisories, a GDACS disasters layer and historical borders.

1. **Skeleton:** Spring Boot ✅ + PostGIS ✅ + Flyway ✅; load Natural Earth borders ✅ (served as static GeoJSON for now).
2. **Map v0:** OpenLayers page in Equal Earth showing borders; click a country → empty side panel.
3. **Ingest v0:** pull from the GDELT DOC API + a few RSS feeds on a schedule; store articles tagged with country codes.
4. **Classify v0:** YAML keyword lists + lookup classifier + sample-headline tests → Regional / Global; 72-hour choropleth layer.
5. **QA v0:** login-protected page with Promote / Demote / Clear override, plus the disagreement report.
6. **Disasters layer:** GDACS + USGS + EONET points and alerts.
7. **Country panel:** article list, travel advisory, top relations from GDELT pair scores.
8. **Timeline:** monthly for the last 12 months (own data); yearly to 1900 (Wikidata-seeded `historical_event` table + CShapes borders).
9. **Language layer:** CLDR present-day data; time slider disabled for this layer.
10. **Deploy:** container via Jib → host → domain + Cloudflare → GitHub Actions.

---

## Decisions (2026-11-30)

### D1. Impact tiers: Regional and Global

Each story gets one of **two** tiers. The earlier "local" tier is folded into Regional. Disaster/crisis stays a separate flag, independent of tier.

- **Global:** the story's title or summary contains a term from any of the global lists below.
- **Regional:** none of them match. The story only concerns the city or country where it happened.

| Global list | Examples | Where the list comes from |
|---|---|---|
| Finance & economy | stock market, inflation, interest rates, central bank, tariff, sanctions, bailout, oil price, recession | Hand-written |
| Global politics | treaty, summit, ceasefire, embassy, annexation, trade deal, diplomatic | Hand-written |
| International bodies | UN, Security Council, NATO, EU, WHO, IMF, World Bank, WTO, G7, G20, ASEAN, African Union, OPEC, ICC | Hand-written, with aliases ("United Nations" = "UN") |
| Named political leaders | Current heads of state and government | Generated from Wikidata (P35 / P6), refreshed weekly |
| Other countries | Any country name or demonym other than the story's home country | Natural Earth / CLDR country names |

**The classifier is a simple lookup, run on every story:**

```
classify(story, lists):
    text = normalize(story.title + " " + story.summary)   // lowercase, strip accents
    hits = []
    for each list, for each term:
        if wholeWordMatch(text, term): hits.add(list.name, term)
    for each country != story.homeCountry:
        if mentions(text, country.names + country.demonyms): hits.add("other_country", country)
    return (hits.isEmpty() ? REGIONAL : GLOBAL, hits)
```

- **Same input, same answer.** Nothing is learned or random, so after editing a list you can re-run it over every stored story.
- **Keyword lists live as YAML files in the repo** (`src/main/resources/keywords/*.yml`). That way every list change is tracked in git and reviewable. A unit test file of sample headlines with their expected tiers guards against regressions.
- **Match whole words and phrases** so "bank" doesn't match "riverbank". Match acronyms case-sensitively, so "UN" doesn't match the French/Spanish word "un".
- **Start with English-language sources** (GDELT's DOC API can filter by source language). Add translated lists later.
- **Each story stores the terms that matched**, so the QA screen can show *why* it was tagged Global.
- **Expect noise from "other countries"**: a local story that mentions a foreign tourist becomes Global. The QA loop will show how often that happens before we change any rule.
- **Known noise to watch in QA:**
  - Country names that are also other things: Georgia (US state), Jordan and Chad (first names), Turkey (the bird).
  - Broad demonyms: "American" inside "Latin American", "Indian" in "Indian Ocean".
  - Words like "summit" or "Red Cross" in purely local stories.
  - Per D1 as written, **naming a country's own leader also counts as Global** (e.g. "Macron unveils pension reform" in France). Each leader's country is stored, so this is easy to narrow later if QA shows it's too broad.

**Manual QA (early builds):**

| Column | Purpose |
|---|---|
| `tier_auto` | What the classifier said. Rewritten on every re-run |
| `tier_override` | Manual Promote → Global / Demote → Regional. Empty if not reviewed |
| `override_by`, `override_at`, `override_note` | Who changed it, when, and why |
| *effective tier* | `tier_override` if set, otherwise `tier_auto`. This is what the map shows |

- A login-protected **QA page** lists recent stories with the matched terms highlighted. Each story has **Promote to Global**, **Demote to Regional** and **Clear override** buttons.
- Re-running the classifier **never wipes a manual override**.
- A **disagreement report** lists stories where the override ≠ auto, showing which terms to add or remove. Those reviewed stories become the classifier's test set. They are also the "tested method" for judging paid data later (D4).

### D2. History before 1979: major events only, linked to Wikipedia

- **Timeline:** month by month for the last 12 months, using the app's own ingested news (GDELT + RSS). Year by year before that, back to 1900.
- **Older than 12 months:** a curated `historical_event` table with year, title, countries, Wikipedia URL and Wikidata ID. Only the title and link are stored, never article text.
- **Seeding the table:** a Wikidata SPARQL query for wars, revolutions, treaties, independence, disasters and pandemics with a date and country. Rank events by how many Wikipedia language editions cover them ("sitelinks"), which is a good proxy for how major they were. Keep the top ~10–30 per year, then trim by hand with an include/exclude QA flag.
- **Borders change with the slider**, using CShapes 2.0 (1886–2019; current borders after that).
- Using the same table for 1979 → last year keeps one simple rule: our own data covers the last 12 months, and curated history covers everything older. GDELT's older records are mostly event codes without article links, so they wouldn't add much there.

### D3. Languages layer: present day only

- **Source:** Unicode CLDR `territoryInfo`, which lists each country's languages, % of population, and official status. It is free and updated regularly.
- **Display:** pick a language → countries shaded by % of speakers. Countries where the language is spoken but **isn't official** are where it has spread "beyond its borders." The default view shows the most-spoken language per country.
- **Country-level only**, since CLDR has no province detail. Province-level data can come later if needed.
- **The time slider is disabled for this layer** and greyed out with a "present day only" note. Change over time is a possible much-later feature.
- **Speakers worldwide:** the chosen language's total (first and second language, summed from CLDR's per-country population shares), plus how many countries speak it, where it's official, and the top six countries. These are estimates, labelled as such.
- **Drop-down order:** languages with over 100 million speakers first (largest first), then the rest A–Z.

### D4. Paid data sources: deferred

- Start with free sources only: GDELT, RSS feeds, GDACS, USGS, NASA EONET, ReliefWeb, Natural Earth, CShapes, CLDR, Wikidata/Wikipedia.
- Look at paid news APIs (or Ethnologue) once the classify → QA loop is working and tested. The D1 disagreement rate is the yardstick for whether a paid source actually helps.

### D5. Layers are the extension point

The languages layer is only one of many. The foundation is built so **new data layers can be added without touching the API or the map code**:

- **One layer = one Java class** implementing `DataLayer`. Spring finds it automatically and lists it at `GET /api/layers`.
- **Every layer returns GeoJSON**, which the browser map library reads directly.
- **Four kinds, one generic renderer each:**
  - `REGION_SHADING`: countries/provinces coloured by a value. Features carry a `region` code and no geometry; the map joins them to its border shapes.
  - `AREAS`: shapes with their own outlines, **independent of countries and borders**, e.g. storm or flood zones, wildfire perimeters, language areas or historical empires. Each is drawn on its own map layer, and several can be on at once.
  - `LINES`: e.g. relations between two countries.
  - `POINTS`: e.g. earthquakes or disaster alerts.
- **Stacking order:** base map < country shading < areas < lines < points, so small marks are never buried under large shapes.
- **Shared timeline rules:** `PRESENT_ONLY` (slider greyed out, e.g. languages), `RECENT_MONTHS` (last 12 months), `FULL_TIMELINE` (recent months + yearly to 1900). The API rejects positions a layer can't serve.
- **Grouping:** each layer names a group ("News", "Hazards", "People & culture", …) that the toggle panel lists it under.
- **Options:** a layer can declare drop-downs (e.g. which language). Their values travel in the visitor's URL, and the server checks them against the allowed choices.
- **Legend and data credit:** each response carries a `legend` (title, unit, min, max), and each layer names its source. The map shows both while the layer is on.
- **Country panel:** a layer can add a section to the country focus panel by implementing `countrySection`.
- **One shading layer at a time (for now):** turning on a second `REGION_SHADING` layer turns the first off, because two colour scales on the same countries can't be read together. Area, line and point layers stack freely. Letting some layers combine (e.g. two related shadings) may come later.

**Built so far:**

| Layer | Source | Kind | Time |
|---|---|---|---|
| News impact | RSS + GDELT | `REGION_SHADING` | last 12 months |
| Major earthquakes | USGS | `POINTS` | full timeline |
| Languages | CLDR | `REGION_SHADING` | present only |
| Currency value | ExchangeRate-API / ECB | `REGION_SHADING` | present only |
| Currency areas | CLDR currency history | `REGION_SHADING` | full timeline |

**Planned:** disasters & crises as their own layer (GDACS), country relations, travel advisories, historical borders/events.

### D6. News sources: RSS first, GDELT second (2026-11-30)

- **RSS feeds** are the primary source because they carry real headlines and summaries, which the classifier needs. There are 15 English-language international outlets in `news/rss-feeds.yml`, read every 15 minutes.
- **GDELT** adds worldwide coverage from its 15-minute event files: about 200 articles per file (~20,000 a day), each geolocated.
  - GDELT's search (DOC) API isn't used, because it rate-limited even our first request.
  - The event files carry no headlines, so titles were rebuilt from article URLs and addresses without a readable title were skipped. Since 2026-12-04 (D35) the real titles come from GDELT's Knowledge Graph file instead.
  - GDELT country codes are FIPS 10-4; they're converted with Wikidata's FIPS codes (P901).
- **Locating:** an RSS story's country is the one whose name, demonym or capital its headline/summary mentions most (headline counts double). A GDELT story uses GDELT's own event location.
- **Crisis track:** a separate term list (`news/crisis-terms.yml`) plus GDELT's violent-event codes. Crisis terms do *not* make a story Global.
- **Not yet done:** the D1 QA screen (it needs login protection before deployment). The retention policy was added on 2026-12-04 (D35).

### D8. Admin is a separate, local-only instance, with no login (2026-11-30)

- **How it runs:** the QA tools are the app's `admin` profile, started separately (`AdminApplication`, port 8090).
  - It listens only on 127.0.0.1 and refuses to start otherwise unless `admin.allow-remote=true`, which is meant only for a private network or VPN.
  - The public app never enables the profile, so admin pages (`admin-static/`) and `/admin/api/*` are 404 there.
  - No authentication is needed, because nothing administrative is reachable from the internet.
- **Database:** admin mode edits flags in whichever database it points at, local or production. The public app re-reads them within 30 seconds.
- **What can be hidden** (hidden = still stored, just never shown):
  - **Stories:** a `hidden` flag. They drop out of every count, layer and panel, and the row acts as a tombstone, so ingestion never takes the story in again. Promote / Demote / Clear set `tier_override` (decision D1).
  - **Anything in a layer:** table `hidden_item(layer_id, item_id)`.
    - `item_id = '*'` hides the whole layer.
    - A feature id or region code hides that feature (e.g. a country in a shading layer, or one earthquake).
    - A row id hides that row in summaries and country panels (e.g. a currency or language code). Layers also use the hidden set where it should change what they compute (a hidden currency leaves its countries unshaded).
  - **Leaders:** `layer_id = 'leaders'`, by Wikidata id.
- **Where it's applied:** the `Visibility` service, used by the public API controllers. Layers don't need to know about it unless hiding should change a calculation.
- **Later, if wanted:** split admin into its own Maven module so the public artifact doesn't even contain the admin code, and add a "re-run classifier on all stories" action.

### D7. Currencies (2026-11-30)

- **Where currencies are used:** Unicode CLDR's currency history. Each country's currencies come with from/to dates, back to 1900; at any date the first one in effect is the main currency.
- **What they're worth:** ExchangeRate-API's open endpoint (160+ currencies, attribution required) with the European Central Bank's daily rates as fallback. If both fail, the last good rates are kept. Rates refresh every 6 hours.
- **Two layers:**
  - *Currency value*: today's value of each country's main currency against a chosen base, on a log scale, with the 10 most valuable currencies listed.
  - *Currency areas*: where a chosen currency is the main currency or also legal tender, on the full timeline.
- **Country panel:** lists every currency in use, main first, with today's value when viewing the present.

### D9. 3D globe beside the flat map (2026-11-30)

- **Engine:** MapLibre GL JS 5.24 (BSD licence, WebGL) in its globe projection, served as a WebJar and loaded only the first time someone opens 3D (~1 MB). A first version drew the globe with D3 on a canvas; it could only afford the coarse 1:110m shapes, so it was replaced. Others considered: CesiumJS (much heavier, built for 3D terrain) and ol-cesium (OpenLayers' bridge to Cesium, which doesn't carry OpenLayers' own click and hover handling into 3D).
- **Same detail and features as 2D:** the 1:50m countries and the states/provinces, cut into tiles on the fly so only what's in view is drawn at the detail the zoom needs. Shading, markers, areas, lines, hover tooltips, popups that follow their marker, state hover and click, the picked-place highlight, the search pin, the base-map switches and both themes all work on the globe.
- **Framing and switching:** search and country clicks run the flat map's own fit (same padding and zoom limits) on the hidden flat map, then fly the globe to the same place and ground scale (metres per pixel). The 2D/3D buttons do the same in either direction, so `view=` in the link always describes the view in flat-map terms. On phones the globe centres itself above the country sheet.
- **Borders on the globe** are lines from the country shapes minus the edges that only exist because a flat file cuts the world: along the 180th meridian (Russia, Fiji, Antarctica) and Antarctica's run down to the South Pole. Drawn as outlines, those showed a ring round the pole and seams across the land.
- **Hover speed:** hover outlines use per-feature state rather than filters (changing a filter makes MapLibre re-cut a whole source, the 5 MB of states included, on every mouse move), and what's under the mouse is looked up once per frame.

### D10. States, provinces and a place search (2026-11-30)

- **Subdivisions:** Natural Earth 10m admin-1 (about 4,400 states, provinces, regions and constituent countries such as Scotland), simplified and served as `data/subdivisions.json`. A base-map toggle draws them. Hovering one names it and its country, and picking it in search shades it and opens its country's panel with "📍 name · kind".
- **Search ("Find a country, state, city, or geographic feature"):** a gazetteer (`data/places.json`, built by `scripts/PrepareMapData.java places`) of countries, groupings like the Canary Islands or Wales, subdivisions, capitals and other cities, and physical features (mountains, lakes, rivers, seas, deserts, islands), all from Natural Earth. Matching is accent-blind (exact, then starts-with, then word-start, then contains), and capitals and big cities rank ahead of same-named regions.

### D11. When data is collected, and the Update button (2026-11-30)

- **Loading the page doesn't collect anything.** Collection runs on the server's schedule: news every 15 minutes, earthquakes fetched from USGS at most every 10 minutes, exchange rates every 6 hours. Each page load reads what's already collected.
- **Update button:** collects the latest news (RSS + the newest GDELT file), earthquakes and exchange rates right away (`POST /api/refresh`). It has **one 15-minute cooldown for the whole site**, not per visitor, so it can't be used to hammer the sources. The panel shows when data was last collected and when the button unlocks (`GET /api/status`).

### D12. Country card: flags, capitals, narrowed news, and number keys (2026-11-30)

- **Flags** (from Wikidata, see `scripts/PrepareMapData.java flags` and `/api/flags/{id}`): the country's beside its name, and for a picked place the flags from its region down to it, e.g. France > Île-de-France > Paris. Every flag that stands for a place on the map can be clicked to select it; the country's flag goes back to the whole country.
- **Capital:** from the search index (Natural Earth's capital cities), shown under the country's name with its flag and clickable like a flag.
- **Reading order:** static facts first (capital, leaders, then the sections of the layers that are switched on, then the others) and the news last.
- **Narrowed news:** with a state, region or city picked, the news lists only the country's stories that mention it as a whole word in the headline or summary (`GET /api/countries/{iso}?place=Paris`, with and without accents). Clicking the country's flag, "Show all news for France", or switching off "States, provinces & regions" in the layer panel goes back to the whole country's news.
- **Number keys show a layer while held:** 1 the states, provinces and regions (off by default), 2 News impact, 3 Major earthquakes, then the other layers in panel order. Letting go puts everything back, including a shading layer the held one replaced. **Shift + the number** switches the layer on or off for good, like its box in the layer panel. Shift is read from the physical key, since Shift+1 arrives as "!" on a US keyboard. The layer panel shows each key.
- **Flat-map hover speed:** states and countries under the mouse are found through the base map's spatial index instead of OpenLayers' pixel hit test (that took ~70 ms per mouse move across 4,400 states), and states are drawn as a cached image. Measured with a 150-frame sweep across Africa and South America: median frame 75 ms → 12.5 ms, worst 408 ms → 42 ms.

### D13. Time zones and historical borders (2026-11-30)

- **Time zones** are a base-map switch (key 0): Natural Earth's 119 zones (`data/timezones.json`, built by
  `scripts/PrepareMapData.java timezones`), every other zone faintly tinted, with dashed edges. Hover adds
  "🕒 09:32 standard time · UTC−05:00" to the country or state under the mouse; over open sea it names the
  zone and example places. Only standard time is shown, because Natural Earth's zone names don't fit their
  shapes (the UTC−5 zone is tagged New York but also holds Colombia and Peru, which don't shift).
- **Historical borders** come from CShapes 2.0 (Schvitz et al. 2022, ETH Zürich): 708 versions of every
  state's and dependent territory's borders, 1886–2019, each with the days it was in force
  (`data/borders-history.json`, 4.9 MB, simplified to ~3 km, built by `PrepareMapData.java history`). When
  the timeline is on a past year up to 2019, the map draws the borders of 1 January that year (CShapes' own
  convention) in place of today's lines. Monthly positions and 2020 on use today's borders. The file only
  loads the first time the timeline goes into the past.
- **What stays on today's countries:** the country shapes under the lines, selection, the country card and
  data shading. Hover says what the place was then ("In 1950: German Democratic Republic"). Turning
  country borders on also keeps the timeline usable on its own.
- **Licence:** CShapes is CC BY-NC-SA 4.0 (non-commercial, share-alike). The credit line names it whenever
  past borders are shown. If the site ever becomes commercial, this data has to be replaced.

### D14. Population (2026-11-30)

- **Source:** the World Bank's World Development Indicators, "Population, total" (SP.POP.TOTL, CC BY 4.0, no
  key): every country, every year from 1960. `scripts/PrepareMapData.java population` fetches it once and
  bundles it (`src/main/resources/data/population.json`, 119 KB), like the other reference data, so the app
  needs no network for it and tests stay offline. Re-run the step yearly.
- **Layer:** country shading on the full timeline, logarithmic (a few thousand to 1.4 billion). Before 1960 it
  shows nothing; the present, the last 12 months and years not yet published show the newest year (2025 at
  the time of writing), and the labels always name the year used. The panel lists the world total and the
  ten most populous countries.
- **Country card:** the chosen year (when in the past), the latest figure, 1960, the change since 1960
  ("+45%", or "×3.4" once it has more than doubled) and the share of the world.
- **Gaps:** Taiwan isn't in World Bank data, so it stays unshaded. The data is by today's countries, so in
  past years it is shaded on today's shapes under that year's border lines.
- Legends now write big counts briefly (93K, 10M, 1.1B) for any layer.

### D15. Volcanoes, tropical storms and fires (2026-11-30)

All three sit in "Hazards" next to Major earthquakes and follow the same time rules: a year or month on the
timeline shows what was going on then, and "now" means the last 12 months (fires: the last 7 days).

- **Volcanic eruptions** (points drawn as triangles): the Smithsonian Global Volcanism Program's Volcanoes of
  the World (4,369 confirmed eruptions since 1880, plus older ones still going after 1900), bundled as
  `src/main/resources/data/eruptions.json`. The service answers at most 5,000 rows, so the script fetches
  it in date ranges. Unknown months and days widen to the start or end of the year. Eruptions marked
  continuing (end date ">") count as going on today. Sized by the Volcanic Explosivity Index; the country
  card lists that country's eruptions. **Terms: non-commercial use with credit**, the same constraint as
  CShapes.
- **Tropical storms** (lines): NOAA's IBTrACS v04r01 (public domain). The script streams the 333 MB archive
  and keeps each storm's six-hourly fixes since 1900 (11,670 storms, 2.8 MB). It keeps "main" tracks and the
  "PROVISIONAL"/"US-PROVISIONAL" ones NOAA uses for recent storms; "_spur" branches are dropped. The app adds
  the newest storms from the 12 MB "last 3 years" file at most every 12 hours. Tracks are split at the 180th
  meridian. Line width follows peak wind, and labels name the kind by basin (hurricane, typhoon, cyclone) and
  the Saffir-Simpson category. Each storm links to its IBTrACS page.
- **Active fires** (points drawn as squares): NASA FIRMS' open MODIS file for the last 7 days (no key).
  Detections under 50% confidence are dropped, and the rest are grouped into 1° squares: ~57,000
  detections become ~2,800 points. The size scale tops out at the 95th percentile so a few huge squares
  don't flatten the rest. MODIS sees all fires, wildfires and farm or land-clearing burns alike, hence the
  title. Present day only: history needs FIRMS' archive (an account) or GWIS statistics.
- **Shapes:** point layers share one colour, so a feature's `marker` property picks its shape (circle,
  triangle, square). On the flat map these are OpenLayers RegularShapes. On the globe, triangles and squares
  are images drawn at runtime and scaled per feature, since MapLibre's circle layer can't draw other shapes.
- **Keys** follow a fixed list (News 2, earthquakes 3, volcanoes 4, storms 5, fires 6, currency areas 7,
  currency value 8, languages 9, population "-") so a new layer never renumbers the existing ones. "-" and
  "=" extend the number row.

### D16. Picking states of the past, with their history (2026-11-30)

- **Selection follows the borders on screen.** On a year up to 2019, hover and click pick that year's states
  (CShapes), outlined in that year's shape, on the flat map and the globe. Selection is kept in the link as
  `past=<CShapes state code>` and survives timeline moves while the state exists (in that year's borders).
  Moving to today turns it into the country that holds its capital today; otherwise it is cleared. Search
  picks the state a place belonged to that year.
- **Names by period:** CShapes keeps one name per state code ("Russia (Soviet Union)" for 1886–1991), so a
  curated list in `PrepareMapData.java` (`HISTORICAL_STATES`, ~20 states) names the main periods (Russian
  Empire, Russian SFSR, Soviet Union, Russia; German Empire, Weimar Republic, Nazi Germany; Ottoman Empire;
  Qing dynasty; Empire of Japan; British Raj...). Their Wikidata ids are looked up from the Wikipedia titles.
  Each state also gets a successor: today's country holding its most recent capital.
- **The card** shows:
  - the name for the period;
  - when these borders were in force, and the capital;
  - the first sentences of its English Wikipedia article (`GET /api/summary/{wikidataId}`, fetched once and
    cached, like the flags);
  - notable events of that year;
  - "Today this land is", today's countries with their share of its land, worked out by sampling points on
    the map;
  - today's country's data for that year, when the two are essentially the same country (each covers at
    least 85% of the other, e.g. France in 1956).
- **Events** (`static/data/history-events.json`, ~760, from `PrepareMapData.java events`):
  - What's included: Wikidata items of chosen types from 1886–2019, with articles in at least 10
    Wikipedias. The types are war, civil war, proxy war, war of independence, revolution, rebellion, coup,
    annexation, occupation, invasion, military expedition, independence (declaration, referendum,
    secession), peace treaty, armistice, constitution and genocide.
  - How they match a state: by its Wikidata id or by today's countries on its land. Participants without a
    country code are followed to one through their own country or what replaced them.
  - What a year shows: events that started that year, plus wars and occupations still going on.
- **Limits:** CShapes has no colony flag, so a colony reads as its later country (Algeria in 1956, with
  today's introduction). Wikidata classifies events unevenly, so some well-known ones are missing (the
  Prague Spring isn't typed as any of the above).

### D17. Card sections tied to the map, and time zones in the card (2026-11-30)

- **Highlight:** a card section whose layer is switched on gets a light accent tint, a thin accent edge and an
  "On the map" tag, so it's clear which numbers the map is drawing. Sections come from the layer that
  provides them: the currency list belongs to Currency areas, not Currency value.
- **Time zones in the card**, from Natural Earth's zones (standard time only, as on the map):
  - a city or feature: the zone at its point;
  - a state, region or grouping (Scotland): every zone its shape spans;
  - a country (and a past state): its zone, or its range when it spans several ("UTC−10:00 to UTC−05:00 ·
    6 zones"). France's range includes its overseas departments.
  - How zones are found: every piece of the shape counts its middle, so islands aren't missed; big pieces
    are also sampled on a 12×12 grid. Zones under 3% of the samples are dropped as outline artefacts, so a
    sliver like El Paso's Mountain Time in Texas doesn't show.
  - The time-zone line is highlighted while the Time zones switch is on.

### D18. Card rows that filter the map (2026-12-01)

- **What it does:** in a card, a row whose id is one of its layer's choices is a button. Clicking "Chinese
  Yuan (CNY)" in China's card switches Currency areas on with CNY chosen. Clicking "Korean" in South
  Korea's card switches Languages on with Korean chosen; if Population was on, it switches off (one shading
  layer at a time, D5). The selection and card stay. The layer panel's drop-down follows, and the row then
  carries a small "Shown" tag.
- **Generic, with no per-layer code:** a row is clickable when the section's layer has an option whose
  choices include the row's id (`Row.id`). Today that's Currency areas (currency codes), Languages
  (language codes) and Currency value (its "Compared with" currency). Languages under the drop-down's
  cut-off, and rows whose ids are countries (Population, News), stay plain text.
- **Past cards:** the same rows in the "today's" sections of a past state's card work too: France in 1970 →
  French Franc shows the 9 places that used it then.
- **Data gap:** the currency data (Unicode CLDR) starts the French franc in 1960, so France before 1960 has
  no currency rows to click.

### D19. The Flights tool and airport maps, on free data only (2026-12-01)

- **Free data only** (the user's choice; a personal project). No keys and no accounts. Times, gates,
  terminals, baggage and the inbound plane need a paid feed, so they're left out, and the card says so.
- **Airports:** OurAirports (public domain), bundled by `PrepareMapData.java airports`. The 4,008 airports
  with scheduled flights and an IATA code go in `static/data/airports.json`, shared by the server (layer,
  card) and the browser (search). It's the "Airports" points layer in a new Travel group, drawn as gold
  diamonds (`--series-travel`) apart from the hazards' orange.
- **Airport card** (`/api/airports/{code}`, `?airport=JFK`):
  - weather now and forecast from aviationweather.gov (NOAA, public domain), decoded into plain words, kept
    10 min;
  - US delays, ground stops and closures from the FAA's NAS status feed, kept 5 min; partial closures
    ("closed to private planes") are left out;
  - planes nearby from adsb.lol (`/traffic`, within 25 nm, kept 15 s).
- **Flights** (`/api/flights/{number}`, `?flight=BA172`, the search box):
  - route and airline from adsbdb, which accepts "BA172" or "BAW172" and returns the ICAO callsign;
  - live position from adsb.lol (ODbL) by that callsign;
  - aircraft type and owner from adsbdb by the transponder's hex code. adsbdb's photos are left out, as
    they come from a third-party photo site.
  - Unknown routes still show a broadcasting plane.
  - All caches are in memory; `aviation.offline=true` keeps tests off the network.
- **Close-up on the globe:**
  - OpenFreeMap vector tiles (OpenStreetMap, OpenMapTiles schema, no key) from zoom 9, with Terrarium
    hillshading from AWS Terrain Tiles. Fonts come from OpenFreeMap too.
  - Natural Earth's coarse coastlines and outlines fade out there, the sea comes from OSM water, and
    country hover and clicks are ignored, so a click doesn't drop the airport.
  - The flat map's max zoom is now 8: past 7.25 it hands over to the globe at the same spot (the open
    airport, offset for the card), and zooming back out below 6.5 returns.
- **Not done:** US on-time history (BTS; about 70 MB a month to boil down), 3D terrain tilt (the globe keeps
  pitch off), and gate highlighting (no free gate data).

### D20. Travel advisories and travel info (2026-12-01)

- **Advice belongs to the government that gives it.** `travel/Advisories` fetches four governments' advice,
  twice a day, on a background thread of its own. The app's scheduler only runs with news ingestion, so it
  can't be relied on here.
  - US State Department RSS: levels 1-4, destinations by ISO alpha-3 in the link.
  - UK FCDO via the GOV.UK Content API: one request per country, 150 ms apart, matched by name; the
    strongest `alert_status` wins.
  - Global Affairs Canada open data: `advisory-state` 0-3, ISO codes.
  - German Federal Foreign Office open data: warning flags, ISO codes.
- **One scale:** 1 normal precautions, 2 increased caution (or against travel to parts), 3 reconsider / avoid
  non-essential travel (or against all travel to parts), 4 do not travel. Each government's own words are
  kept for the card.
- **Layer:** "Travel advisories" (REGION_SHADING, Travel group, present only), with an "Advice from" option,
  US by default. There's no automatic "the selected country's view": the issuing country's card offers it
  as a button instead (its row id is the option's choice, so the D18 card-filter mechanism does it with no
  extra code).
- **Card:** "Travel info" is ordered after News. It shows:
  - visitor facts from Wikidata, bundled as `data/travel-facts.json` (plug letters converted from Wikidata's
    standard names, e.g. NEMA 5-15 to B, BS 1363 to G);
  - what each government advises about the country;
  - for the US, UK, Canada and Germany, their own advice summed up.
- **Not done:** visas by passport (the open Passport Index dataset needs a licence check), CDC health notices,
  and Australia (no open feed found).

### D21. Country relations (2026-12-01)

- **Data:** Wikidata (CC0), bundled as `data/relations.json` by `PrepareMapData.java relations`.
  - **Groups:** a curated list of 31 military alliances, economic blocs and political groups. Members come
    from Wikidata's "member of" (P463), written out where Wikidata is incomplete (GCC, AUKUS, Five Eyes,
    Quad). Near-universal bodies (UN, WTO) are left out: membership says nothing about a relation.
  - **Conflicts:** wars, armed conflicts and trade wars started since 2000 with no end date, with articles
    in 20 or more Wikipedias, and participants from P710.
- **Layer "Relations"** (Politics group, present only, REGION_SHADING). "Relations of" picks the country.
  Each other country is shaded by its strongest tie: same bloc/group 1, military ally 2, trade war 3, same war
  or armed conflict 4. Wikidata doesn't say which side participants are on, so "same conflict" is all it
  claims.
- **Card:** a "Relations" section: alliances, blocs, groups, each conflict (with the others involved, linked
  to Wikipedia), and an "Its ties" row whose id is the country, which the D18 card-filter mechanism turns
  into "show these on the map".
- The card's old "Planned for this panel" note is gone (relations and advisories both exist now).

### D22. Panel order, number keys, local time (2026-12-01)

- **Panel order** comes from `LayerRegistry`: `GROUP_PLACE` puts News first and Hazards last, the other groups
  A-Z between, and layers A-Z within a group.
- **Number keys follow the panel**, replacing D12's fixed list. The keys 1-9, 0, then "−" and "=" go down
  the base map's States and Time zones (Country borders has none), then the data layers in panel order.
  - A new layer shifts the keys after it. The user chose list order over stable keys.
  - Layers past "=" get no key: today Tropical storms and Volcanic eruptions.
- **Local time:** `summariseZones` returns the zone text (offsets only) and, for a single zone, `clock`. The
  card draws that on its own line (`localTimeLine`: label, 22 px bold clock, "standard time") under the
  zone lines, for a picked city or region, an airport, or a one-zone country. It's still standard time
  only, as in D13.

### D23. A drawn timeline track (2026-12-01)

- **Why:** the browser's range input spaces every step evenly, so the months can't widen. `timeline.js` now
  draws the track itself (`#timeline-rail`: line, fill, months band, thumb), with labels in
  `#timeline-ticks`.
- **Widths:** the months' band is 3.5% of the track folded and 34% open, with a 5% gap before Now. The years
  share the rest evenly. `fraction(i)` gives a position's place along the track; pointer positions map back
  to the nearest one.
- **When it opens:** while the position is past the last year (a month or Now); folded on any year.
  - Moving between years and months by the buttons or the keyboard opens or folds the band straight away,
    with a 0.35 s CSS animation.
  - During a drag the scale holds still and only settles on release, so the thumb never jumps under the
    pointer.
- **Folded label:** the year ("2026"), or "2025–26" when the 12 months span two years.
- **Labels:** open, each month gets its initial (the chosen one bold), and the 2000 label steps aside. On a
  phone only the chosen month's initial shows.
- **Accessibility:** the real `<input type="range">` stays underneath, invisible and without pointer
  events, so arrows, Home/End and screen readers work as before. Its focus ring is drawn on the thumb.
- **Now:** the "Now" label is a button that returns to the present; it's disabled while already there. The
  separate Now button is gone.
- **On a phone** (≤ 760 px, the same breakpoint as the CSS), the open months fill the whole track. Only the
  year before them stays, as a "‹ 2025" stub at the left edge (17%); the older years are off the track and
  can't be picked. Sliding onto the stub, or ‹ from the first month, picks 2025, and the months fold back
  into the year-by-year track. Folded, the band and the gap before Now are wider there (6% and 12%) so
  "2026" and "Now" don't touch. Every month's initial shows again. The layout follows the breakpoint live,
  e.g. when a phone turns sideways.
- **Timeline note:** the borders notes are gone ("Borders shown are today's." and "Borders as they were on 1
  January 1978"); the user found them redundant, as the borders follow the year shown. The note line now
  only explains a greyed-out timeline, and folds away when empty, which saves a row on a phone. CShapes is
  still credited in the attribution line.

### D24. OpenStreetMap from state scale, through this server (2026-12-01)

The user found the globe's mid zoom ugly: Natural Earth's world-scale shapes, coarse at state and county
scale, plus a hillshade "texture" that added nothing without 3D tilt. The close-up detail also never
loaded in one browser (Dia; Firefox was fine).

- **Tiles through the app:** `MapTiles` + `MapTilesController` serve `/tiles/planet/{z}/{x}/{y}.pbf` and
  `/tiles/fonts/{stack}/{range}.pbf` from OpenFreeMap.
  - The current weekly build is read from its TileJSON, rechecked hourly.
  - A 64 MB in-memory cache; browsers may keep tiles for a day. Tiles are gzip-compressed (85 KB → 53 KB).
  - Empty tiles answer 204, and failures 503 with no-store.
  - The browser only talks to this site, as with flags and summaries. `tiles.offline` is the test flag.
- **No hillshade:** the terrain source and layer are gone.
- **OSM takes over at `BASE_ZOOM` (6, about state scale),** fading between 5.5 and 6.5:
  - **In:** OSM water on a land-coloured background (accurate coastlines), OSM country (admin 2) and state
    (admin 4, dashed) borders, roads by importance (motorways from 5.5, primary 7, secondary 8.5, minor
    11), and place names (cities from 5.5, towns 8, villages and suburbs 11.5).
  - **Out:** Natural Earth's land fill and borders. A shading layer (e.g. Population) keeps 35%.
  - **Faint:** selection and hover outlines fade to 30%; they still say what's picked.
- **Unchanged:** the airport-scale detail from `DETAIL_ZOOM` (9): every road, buildings from 13, runways,
  taxiways, aprons, gate numbers from 15.
- **Airport names** (OSM's `aerodrome_label`) show only while the Airports layer is on. Runways and
  taxiways stay as map detail.
- **Roads are neutral grey:** gold stays for travel data (airports, routes).
- **3D links keep their zoom:** a link zoomed in past the flat map's deepest zoom used to come back
  clamped to it; the globe now looks at the link's own scale.

### D25. The local time, simply (2026-12-01)

The user found D22's bold "Local time in Paris 09:02 AM standard time" line too busy. Now:
- **Just the clock** ("01:40 PM") in cyan (`--clock`: #22d3ee dark, #0e7490 light), with no label.
- **Where:** at the right of the card's header row (code, Wikipedia), which had room. On an airport card,
  whose header row is full, it goes at the end of the country and city row.
- **Which time:** the picked place's (a city, or a one-zone region); otherwise a one-zone country's.
  Countries across several zones show none.
- **What it is** goes on hover: "Local time in Paris (standard time; daylight saving isn't applied)".
- **Time zone lines** are unchanged.

### D26. Clickable place names, the hand-over, a lock (2026-12-01)

- **Place names on the globe are clickable** from `BASE_ZOOM` (6), where they appear.
  - A city, town or village opens its card as if searched for, without moving the map.
  - It uses the gazetteer's entry (flag, Wikidata) when a city of the same name is within 40 km, and
    otherwise the map's own name in the country under it.
  - An airport name (Airports layer on) opens the airport's card, but only for airports in OurAirports'
    scheduled-service list; other airstrips aren't clickable.
  - With states and provinces on (switched or held), names aren't clickable: a click picks the state.
- **Antarctica on the globe:** the country shapes are no longer simplified (`tolerance: 0`).
  - Simplifying Antarctica, whose outline runs round the pole along 89.999°S, made it cross itself in
    the polar tiles, and wedges of the continent went missing.
  - Unsimplified is about 2.5 times the triangles (about 130k for the whole globe) and about 85 ms more
    to cut into tiles.
- **2D → 3D keeps the scale:** the globe carries on from exactly what the flat map showed. It no longer
  flies on in to street level.
  - The flat map's `maxZoom` is 9, not 8. OpenLayers counts whole zoom steps from the minimum zoom, and
    `fitWorld`'s minimum is fractional, so the real limit fell short. It was 7.77 with 8, and in some
    window sizes under the hand-over at 7.25, so the hand-over never came.
- **3D → 2D with the switch** lands at zoom 7 at most, just short of the hand-over, so it doesn't bounce
  straight back to the globe.
- **A lock under the 2D / 3D switch** (`lock=1` in the link) turns both automatic hand-overs off.
  - The map type then changes only with the switch, and the lock stays on.
  - The lock also shows on phones, where pinching causes hand-overs too.

### D27. Countries and regions from Overture Maps (2026-12-01)

The user saw three sets of shapes disagree on the globe's close-up: Natural Earth's 1:50m countries (fills,
shading and clicks), its 1:10m states (lines running out to sea), and OpenStreetMap's own border lines (shown
even with States off). They chose **OpenStreetMap everywhere, via Overture Maps' divisions** (option B) over
Natural Earth trimmed to the coast. Detail was the priority, provided performance held up.

- **The data:** countries, dependencies and first-level regions clipped to land, plus their land borders, from
  Overture's release of 2026-11-18. `tools/divisions` (a separate Maven module; Planetiler 0.10.1, the newest for
  Java 21, and DuckDB) fetches only those rows from the public bucket: ~90 s to stream ~5 GB, keeping ~0.6 GB.
- **The globe** draws from one PMTiles archive (zoom 0–11, ~330 MB, 2.4M tiles), built in ~20 s and served from
  disk by `DivisionTiles` at `/tiles/divisions/...` (with TileJSON). A rebuilt file is picked up within 10 s.
  Without it the globe falls back to Natural Earth.
  - One set of shapes for fills, shading, hover, selection and borders at every zoom; OpenStreetMap's own
    border lines are no longer drawn. Fills stay solid close in, since they match the coast exactly.
  - From the close-up map on, borders change from a gap in the land colour to an ink line, so they stand out
    over roads and shading.
- **The app's codes:** the tiles carry the app's own country code (Natural Earth, which keys the cards and data
  layers). Overture's separate overseas places are filed under their country (`AppCountries.PART_OF`); disputed
  areas go to the country the flat map has there. Regions are keyed by ISO 3166-2 (Overture's id where there's
  none).
- **The flat map's states** (`subdivisions.json`) come from the same regions. Each country is simplified as a
  coverage (JTS), so neighbours share one border. 0.04° gives ~280k points and 5 MB, like Natural Earth's file.
- **The meaning of "States, provinces & regions"** is now OpenStreetMap's first level: the UK's four nations,
  France's 13 regions, Ireland's counties. Natural Earth's groupings (Scotland and so on) are no longer needed.
  The search index and region flags are rebuilt from it (1,664 of 3,931 regions have a flag).
- **Credits:** "© OpenStreetMap contributors, Overture Maps" (ODbL) in the map's credits line.

### D28. Size comparisons (2026-12-01)

The user asked whether Equal Earth makes a "true size" overlay tool (like thetruesize.com) redundant.
Equal Earth already draws every country at its true relative size, so the Mercator correction isn't needed;
but laying one country over another is what makes a comparison land. Built as the app's own take:

- **Adding:** "⇄ Compare size" on a card lays a bright, translucent copy of the country (or the picked state)
  over the map; up to 6 copies, each its own colour. Antarctica is left out (it covers a pole).
- **Moving:** dragged on either map; the map doesn't pan meanwhile (an OpenLayers Pointer interaction ahead of
  panning; MapLibre layer events with preventDefault). The copy is moved over the sphere (`compare.js`: along
  its meridian, then round the axis, so north stays up at its middle) and projected afresh. Its area is exact
  everywhere; on the flat map it bends to the local distortion, on the globe it keeps its true shape. Pieces are
  cut at the 180° meridian for the flat map; a position where a pole would fall inside the copy is refused.
- **Main part:** a country's largest piece and the pieces near it (Sicily, Hokkaido), not far-off ones (Alaska,
  French Guiana), which would drag along an ocean away; the list then says "(main part)".
- **The list:** "Comparing sizes" at the top of the layer panel (also when it's collapsed, so on phones): colour,
  name, area, remove; Clear. Hovering a copy gives its area in km² and square miles.
- **Links:** `compare=US@20.50/12.00,FR@...` (code @ longitude/latitude of its middle) restores the copies.

### D29. One key for a whole group (2026-12-01)

The number keys still run down the layer panel (D22), but the user wanted Travel and Hazards as one key each:
9 shows Airports and Travel advisories together, 0 every hazard layer (`GROUPS_WITH_ONE_KEY` in main.js). Holding
the key shows whichever of the group's layers are off and puts them back on release (a shading layer it
displaces comes back too); Shift + the key switches the whole group on, or off when it's all on already. The
key's badge sits on the group's heading in the panel. "-" and "=" are free again.

### D30. Colours of your own (2026-12-01)

Every shading layer shared one blue ramp (News impact and Currency value looked alike), so the user asked for
recolourable layers and comparison copies, at least for a session. They're kept in the link like everything
else, so they also survive a reload and travel with a shared link.

- **Layers:** a legend's colours (the ramp, class swatches, sample markers or lines) are a button that opens a
  small picker (`color-picker.js`): ten preset colours, "Custom…" (the device's own picker) and Reset. A shading
  layer gets a five-step ramp from the chosen colour (`theme.rampFrom`), running light-to-dark on the light map
  and dark-to-light on the dark one, as the theme's own ramp does; points, lines and areas take it directly.
  Both maps recolour (the globe gives each layer its own marker images). Link: `colors=news-impact@2f9e44`.
- **Comparison copies:** the colour swatch in the "Comparing sizes" list opens the same picker; the colour is kept
  with the copy in the link (`compare=US@20.50/12.00@2f9e44`).
- **Defaults:** the user then chose default colours for six shading layers, for everyone (`LAYER_COLORS` in
  theme.js): Currency areas lime `#82c91e`, Currency value green `#2f9e44`, Languages teal `#1098ad`,
  Population brown `#8c5a3c`, Relations pink `#d6336c`, Travel advisories red `#e03131`. News impact keeps
  the theme's blue. Reset goes back to these; picking a layer's default leaves no entry in the link.

### D31. Relations follow the selection (2026-12-01)

Relations shows the ties of the country selected on the map: selecting a country (or switching Relations on with
one selected) points its "Relations of" at that country, where Relations has it among its choices
(`FOLLOWS_SELECTION` in main.js). The drop-down still picks any other country until the next selection. A link
that spells out a choice keeps it (`relations.with=US` with France's card open stays the US); without one, it
follows the link's selected country.

### D32. Disputed borders on a state's card (2026-12-03)

The globe draws the border lines Overture (from OpenStreetMap) marks disputed as dashed lines, and the user asked
for a note on the card of each state, province or region with one, as a teaching aid: "Disputed border. Part of
Ladakh's border is disputed, with Aksai Chin, Xinjiang and Xizang (China). On the globe, disputed borders are
dashed." It shows only for today's borders, with its credit in the [i] box.

- **Data:** `tools/divisions` `FindDisputedBorders` writes `static/data/disputed-borders.json` (16 KB, 73
  regions; loaded the first time a state is picked) from the files already fetched, so nothing new is
  downloaded. Overture's boundaries only say *that* a line is disputed, so the sides come from geometry: points
  every ~1 km along each of the 47 lines, and the regions (or, where the data has none, countries) within
  ~0.5 km of the same stretch, at least 3 km of it. A patch drawn as two claim lines, each touching one side,
  is joined; every pairing is listed both ways.
- **Where it says less:** Cyprus's Green Line (Northern Cyprus isn't one of the app's countries), Western Sahara
  and Halaib have a note without "with".
- Overture's "perspectives" (who disputes a line) would name the parties exactly; that means fetching the
  borders again, so it waits until it's needed.

### D33. News impact's story list, and a card that folds on phones (2026-12-03)

The user asked for the stories themselves in the layer panel instead of a top-8 table, with space on phones in
mind.

- **The panel:** one line names the country with the most coverage for the Show filter ("Most coverage in the
  last 72 hours: United States (1,523)"; it selects that country), then Show, then every story the filter
  counts, newest first, whatever the country. A story's headline links to the article; anywhere else on its line
  (or its country's name) selects the country and opens the card scrolled to its News.
- **Paging:** the 72 hours hold thousands of stories (~6,500 Global-impact, ~38,600 in all, locally), too many
  for the layer response. `GET /api/layers/{id}/feed` serves 40 at a time, keyed by the last story's time and id,
  so stories collected while the list is open don't shift it; the next page loads as the end of the list comes
  into view. Any layer can have a list: `DataLayer.feed`, named by the summary's `feed`; the line above the
  options is the summary's `lead`.
- **[i] descriptions:** every data layer's description moved from under its title (and the row's tooltip) to a
  small [i] beside the title: shown on hover, focus or tap, in a box outside the scrolling list.
- **Phones:** the card has a minimise button next to its close button; minimised, it's its title row only, and
  it stays so as the selection changes until unfolded (the button, or a tap on the title). The card and the
  Layers panel are never both open (the user's follow-up): opening Layers folds the card, which comes back when
  Layers closes unless the visitor had folded it themselves; unfolding the card closes Layers; picking a
  country, past state, airport or flight closes Layers. Selections the visitor didn't make (unticking States in
  the panel, the timeline back to today) leave Layers open.


### D34. The globe's detail follows the camera's height, not the zoom number (2026-12-03)

The user noticed that, zoomed out just past where roads and city names go in Europe, dragging the globe south
brought them back without any zooming, as if the ground had come closer. It hadn't: measured in the app, a drag
from 52°N to 35°N kept the globe's scale on screen exactly (97.5 px a degree before and after), so the camera
stayed at the same height. MapLibre's zoom *number* rose from 5.40 to 5.82, by design: on a globe it keeps a
zoom level meaning the same scale as a flat web map at the centre's latitude, so at one height the number is
higher towards the equator (by log2 of the ratio of the latitudes' cosines). The close-up map's thresholds
(OpenStreetMap from 5.5, city names and main roads from 5.5, ...) were written against that number.

- **Fix (globe.js):** every zoom in the globe's style (layers' min and max zoom, zoom stops in paint) is written
  as it applies at 45°N/S, where the close-up map was tuned, and moves with the centre's latitude by the same
  correction: +0.5 at the equator, -0.5 at 60°, held at -1 (~69°) towards the poles, in steps of 0.05. The
  click rules keyed to BASE_ZOOM and DETAIL_ZOOM use the same "distance zoom". After the fix the same drag keeps
  cities and roads hidden all the way to 23°N, and zooming in brings them in at the same height everywhere.
- **How:** layers are added through `addLayer`/`setPaint`, which keep each layer's zooms as written. Min/max
  zoom are set on MapLibre's own layer objects: its public `setLayerZoomRange` also makes every tile of the
  layer's source be cut again (all of OpenStreetMap's), which a pan across a continent would trigger a dozen
  times. The tiles are cut once with the widest range any latitude needs. If a MapLibre upgrade stops reading
  those fields, detail falls back to following the zoom number, as before.
- **Left on the zoom number:** text sizes (changing them lays every label out again, for a difference no one
  sees), paint that reads feature data (changing it re-cuts the source's tiles), and which tiles MapLibre loads.

### D35. Real GDELT headlines, a card that follows Show, and a month of stories (2026-12-04)

The user asked why some headlines read badly ("I prefer accuracy over everything"), why a Global US story in the
list was missing from the US card, and how to stop news filling the server's disk.

- **Real headlines:** GDELT's events file has no titles, so most stories (92% of the 400 newest Global-impact
  ones) had headlines rebuilt from their web addresses. Each events file has a Global Knowledge Graph file for the same 15 minutes
  (`{stamp}.gkg.csv.zip`, ~2 MB against 36 KB) whose last column holds the page's own `<PAGE_TITLE>` and, for
  about 70%, `<PAGE_PRECISEPUBTIMESTAMP>`. In a sample, 121 of the events file's 122 articles were in it.
  `GkgPages` reads it:
  - Titles are tidied: HTML codes decoded (`&#x2014;` was in 7%), and the site's name taken off the start or
    end when it matches the address ("| The Maitland Mercury" on maitlandmercury.com.au, "Harden Murrumburrah
    Express" on hardenexpress.com.au). A dash that is part of the headline stays.
  - Not headlines, so left out: a title that is only the site's name ("Deadline"), and a title a site gives
    two or more different articles in the file (a generic page title, e.g. China Daily's "Connecting China
    Connecting the World"). The same headline on two papers' sites is kept.
  - An article's own time replaces GDELT's (typically 2-3 hours later) when it's no later than GDELT's and at
    most 72 hours earlier; some pages carry dates years old.
  - Without a usable title (about 1 article in 100), or without the GKG file, the headline is rebuilt from the
    address as before, and `title_from_url` says so. Addresses with no words in them, skipped before, are now
    kept when the GKG names them: ~250-340 articles a file instead of ~120.
  - Cost: the GKG file is only fetched for files with articles not yet stored, so the back-fill after a restart,
    which goes over a day already collected, mostly skips it (it would be ~200 MB). The first run after this
    change does fetch them, for the articles skipped before. Normal running adds ~2 MB every 15 minutes
    (~190 MB a day).
- **The card follows Show:** the card's News listed RSS headlines first (because GDELT's read badly), ignored the
  Show filter and showed 10, so a Global US story in the list could be missing from the US card. It now shows
  the 10 newest stories with the layer's Show filter, like the list, titled for the filter ("Global-impact news
  in the last 72 hours (newest 10 of 93)").
- **A month of stories:** stories published more than `news.keep-days` (31) days ago are deleted every 6 hours
  (first run 2 minutes after start; the cut-off is a UTC midnight, so a day is never half kept). In the same
  statement they're added to `story_count` (V4): per day, country, tier and crisis flag, what the layer counts.
  So the timeline's past months keep their counts while the database stays about a month deep: over 20,000
  GDELT stories a day at ~760 bytes each with indexes (measured locally), so about 0.6 GB.
  - Counts for a deleted day freeze its QA overrides as they were; hidden stories were never counted and still
    aren't. A story older than the cut-off isn't taken in again (a hidden one would otherwise come back, its
    stored copy gone).
  - Where a window reaches back past the cut-off, the layer's list counts what it still has ("812 of the
    1,234 Global-impact stories, newest first: headlines are kept for 31 days"), or, with none left, has no list
    and says so; the card ends with "Headlines are kept for 31 days: older stories are only counted on the map."
  - Deleted rows' space is reused by PostgreSQL for new stories; the files don't shrink without a
    `VACUUM FULL`, but they stop growing once a month is stored.

### D36. A list's "From" filter follows the selected country (2026-12-04)

The user noticed Ukraine's card showed "newest 10 of 472" and asked first for a scrolling card, then instead
("Or wait…") for a country filter on the layer's list that the selection sets, World with nothing selected,
with the card kept to 10.

- **The filter:** under Show, "From: World / {country}". Selecting a country (on the map, by search, from the
  card's flags) sets every list's From to it; nothing selected (or an airport, a flight or a past state) puts it
  back to World and greys it out ("Select a country to list only its stories"). The visitor can choose World
  while a country is selected; selecting another country narrows the list again. Picking a story from the
  World list selects its country but leaves the list on World, so the visitor doesn't lose their place.
- **The server:** `GET /api/layers/{id}/feed?region=UA` (two letters, else 400) lists only that country's
  stories, paged the same way, and its first page carries a heading for the list ("304 Global-impact stories
  about Ukraine, newest first", "No stories about France in the last 72 hours", or the D35 wording when the
  window reaches past the cut-off). `DataLayer.feed` takes the region; `Feed.heading` holds it.
- **The card:** still the 10 newest. When there are more, its News ends with "See the other 294 stories in the
  News impact list" (`CountrySection.more`), which switches the layer on if it's off, opens the Layers panel and
  brings the list, narrowed to the country, into view. A card narrowed to a picked place keeps its "Show all
  news for {country}" instead.

### D37. Dated flights and trips (2026-12-04)

Roadmap item 4. The user asked for it ("Dated flights and trips"), chose to try AeroDataBox's free tier for
schedules, and wanted gate walks now rather than later. This is the first data that isn't free to everyone:
D19's free-data-only rule now has one exception, with the user's OK.

- **A flight on a date:** `trip=LX38@2026-12-20` in the link opens that day's flight. The flight card has
  "Flying on a date?", and the search box understands "LX38 20 Dec", "BA286 tomorrow" or "2027-03-12".
- **Trips:** up to 8 flights in one link, `trip=BA286@2027-03-12,BA117@2027-03-13~dt0950~dg22`. After a leg,
  `~` and a two-letter key add what the visitor typed from their booking:
  - `dt` / `at`: departure and arrival time (`0950`)
  - `dg` / `ag`: gates
  - `dm` / `am`: terminals
  - `fr` / `to`: airports
  A trip can be saved in the browser ("My trips": localStorage, at most 30, listed when the empty search box
  is focused); there are no accounts. Each leg's card can type times and gates, remove the flight, or add
  another; every change rewrites the link and the saved trip. Legs go in date order; flights on one day stay
  in the order typed, so a missed connection shows as missed rather than being reordered.
- **Schedules (AeroDataBox, `travel/Schedules`):** `GET /flights/number/{number}/{date}` gives each leg of the
  number that day: scheduled and expected times, terminals, gates, check-in desks, baggage belts, status,
  aircraft. It costs 2 units a lookup, and the Basic plan on RapidAPI gives 400 units a month, for personal and
  non-commercial use, with credit to AeroDataBox (shown on the card). This is a public site, so:
  - Answers are kept in `flight_schedule`. They are asked again hourly around the day of travel and less often
    further out, and deleted after 7 days, as the terms allow.
  - Units are counted per month and per key in `api_usage` (named by a hash, never the key), and lookups stop
    at `aerodatabox.monthly-units` (380). Failures are refunded. An HTTP 402 from AeroDataBox marks the month
    as used up.
  - Calls are at least a second apart, the plan's rate limit.
  - RapidAPI's replies carry the plan's own count (`X-RateLimit-API-Units-Limit`, `-Remaining`, `-Reset`, in
    seconds; the first said 396 of 400 left, resetting in 31 days, as the plan's month starts on the day of
    subscribing). It's kept in `api_quota` (V6) and counts the key's use from anywhere, the development copy
    included. Lookups left are what remains of `monthly-units` by this count or the site's own, whichever is
    higher.
  - **Low-lookups warning (asked for by the user):** at `aerodatabox.warn-lookups-left` (10) or fewer, the
    trip card says "Only 8 free schedule lookups are left this month on this site…" and a pop-up says it once
    a visit (again when none are left). Every visitor sees it, since there are no accounts. Each lookup also
    logs a warning on the server.

  The key goes in `aerodatabox.key` (`AERODATABOX_KEY` on the server). `aerodatabox.via=auto` tells RapidAPI's
  keys from AeroDataBox's own (UUIDs) and API.Market's. Without a key, or once the month is used up, the card
  says so and the visitor types the times. Where the schedule and the booking disagree on a gate, the schedule
  wins and the card says what the booking said.

  AeroDataBox also gives a `predictedTime`, its forecast from how the flight has run before, even weeks ahead.
  The first real lookup (LX38, 16 days out) forecast an arrival 18 min after the timetable. The card shows it
  apart and muted ("Usually lands about 16:48 (18 min late)"). It never stands in for the timetable or an
  airline-revised time, so flight times and connection levels follow the booking. When a forecast late
  arrival would shorten a connection, the connection's advice says so.
- **Times typed from a booking:** each airport's IANA time zone (mwgg/Airports, MIT;
  `data/airport-zones.tsv`, built by `PrepareMapData airportzones`) turns local times into exact moments,
  summer time included. The arrival day is the one (from the day before to two days after) whose flight time
  is nearest what the distance suggests. A flight time far from that (under half, or over 1.6 times plus an
  hour) gets a "check the times" note.
- **Connections:** the time from landing to the next departure. International connections are tight under
  90 min and very tight under 60; domestic ones under 45 and 30. Also flagged: missed (the next flight leaves
  first), long (12 h or more), a change of airports, or unknown (a time missing). Airports set their own
  minimums, and the card says so.
- **Gate walks (`travel/GateWalks`):** OpenStreetMap's walkways inside the airport (footway, corridor,
  steps, pedestrian, path, elevator, jet bridges) and its `aeroway=gate` nodes, from the Overpass API. The
  query takes the aerodrome's outline, or 5 km around it, and falls back to a second public server when the
  first is busy. Each airport is fetched once and kept a week; a busy server isn't remembered.
  - A gate joins the walkways at every point on its floor within 75 m of its nearest point (150 m at most),
    at a quarter more than the straight distance. A nearest point may be a dead-end stub.
  - Dijkstra finds the shortest way, at 75 m a minute. Security, passport control and trains aren't counted.
    Where no walkway joins the gates (Zurich's E gates are across the apron, by train), the card says so
    rather than guessing.
  - Tested on Zurich: A01 to A86 is 491 m, B07 to A62 562 m.
  - The walk is drawn dotted on the map, visible on the globe's close-up.
- **Live, around the day:** from 30 h before departure to 1 h after landing, each leg shows the plane's live
  position (adsb.lol), the weather at both ends and FAA delays. The card then refreshes every minute, but not
  while the visitor is typing into it.
- **API:**
  - `GET /api/trips?legs=…` returns legs, connections, whether schedules are on, and why not (400 with the
    reason for a bad link).
  - `GET /api/airports/{code}/walk?from=B07&to=A62` returns the walk, or the problem, with `temporary` when
    asking again later may help.

### D38. Form of government and leaders' parties on the card (2026-12-10)

The user asked for the government type under Leaders ("a democracy, dictatorship, communist, etc.") and each
leader's party as a small tag after their name, e.g. "Donald Trump (Republican Party)". Offered three sources
for the government type, they chose the CIA World Factbook's wording only, without V-Dem's yearly
democracy/autocracy rating.

- **Government type:** the Factbook's "Government type" ("constitutional federal republic", "communist
  party-led state", "dictatorship, single-party communist state", "absolute monarchy"). The CIA ended the
  Factbook in February 2026, so this is its final edition, frozen (public domain), read from the
  factbook/factbook.json mirror (CC0) by `java scripts/RefreshReferenceLists.java government` into
  `reference/government-types.yml`. The mirror files countries by FIPS 10-4 code, which `countries.yml`
  already has; 194 of 196 countries are covered (not Palestine). The card shows a short form: the main
  clause without bracketed asides, plus qualifiers of up to three words ("presidential republic; highly
  authoritarian", "…; a Commonwealth realm"). The whole text is kept as `full` and shown on hover. Changes
  since the last edition go in the script's `GOVERNMENT_FIXES`. Wikidata's "basic form of government" (P122)
  was too uneven to use (Cuba: only "unitary state").
- **Parties:** Wikidata's "member of political party" (P102) on each leader, in `political-leaders.yml` as
  `party`. Current = no end date, not deprecated, party not dissolved. Where several remain: a preferred
  statement, then a real party over "independent politician" (shown as "Independent"), then the latest
  start date, then `PARTY_PICKS` (a choice among Wikidata's own candidates, never a new party). Leaders
  still ambiguous get no party, and the run lists them (Fiamē Naomi Mataʻafa, 2026-12-10). 236 of 326
  leaders have a party; monarchs and most others without one simply show their name.
- **The card:** under the Leaders heading, the form of government on its own line; each leader's party after
  the name, smaller and muted, moving whole to the next line when it doesn't fit. Both are present-day only,
  hidden on past years like the leaders. `GET /api/countries/{iso}` gained `government` (`type`, `full`) and
  each leader's `party`.
- **Wikidata labels:** the refresh found Angola's English label folded into the language-neutral "mul" label,
  which dropped Angola and its president from the lists. The country query now falls back to "mul", as the
  leaders query already did.
- **Typing on phones:** iOS zooms the page in when a text box under 16px gets focus, and doesn't zoom back
  out. On touch screens (`hover: none` and `pointer: coarse`) the search box and the trip fields are 16px.
  `maximum-scale=1` would also stop it, but takes pinch-zoom away on Android.

### D39. On phones, search and Layers slide away together (2026-12-10)

The user found the folded Layers panel (its header row) and the search bar still took a lot of a phone's
screen, and asked for both to slide into the left edge when Layers is folded, with a small chevron to bring
them back. They like the two staying separate cards, so they keep their own look and only share this state.

- **Phones only** (under 760px wide, like D33's folding card): folding Layers ("‹", "Hide search and
  layers") slides the search bar and the Layers panel off to the left (`.panels-tucked` on the body, a 0.25 s
  slide). They're also hidden from taps and from the keyboard. A "›" tab at the top-left edge brings both
  back with Layers open. Anything that folded Layers before (choosing a country, a search result, unfolding
  the card) now tucks both away, and opening Layers still folds the card, so the two are never both open.
- **On arrival:** the sources box opens inside the search bar, as OpenStreetMap's guidelines ask, so the search
  bar stays out until that box closes. The first tap elsewhere closes it and tucks both away. A tap on the
  search bar itself leaves them out.
- Wider screens are unchanged: Layers collapses to its header with "+", and the search bar always shows.

### D40. Plainer card wording: a Relations heading that switches the layer, traffic lanes as arrows (2026-12-10)

The user found some card text wordy and unclear.

- **Relations:** the last row, "Its ties with other countries · N countries" (a button that showed them on the
  map), is gone. Instead the section's **Relations** heading is the switch: it looks like the other headings
  with a dotted underline, says "Show Relations on the map" on hover, and switches the layer on, showing the
  selected country's relations (Relations follows the selection, D31). Clicked again it switches the layer
  off. Like any shading layer, switching it on turns off another shading layer, such as News impact. Other
  headings could do the same (`HEADING_TOGGLES` in `country-panel.js`); only Relations does so far.
- **Travel info:** "Traffic drives on the · right" is now "Traffic lane" with two arrows, the lane traffic
  keeps to bold and the oncoming one muted: driving on the right reads "↓ ↑", on the left "↑ ↓". Hovering
  says "Traffic drives on the right". The server still sends "right" or "left" (row id `traffic`), and the
  card draws the arrows.
