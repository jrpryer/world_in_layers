# Roadmap: features we want in the finished app

A working checklist, built up across sessions. Tick items as they land, and keep each item's notes
current so the next session can start from here without re-deriving anything. Design decisions behind
finished work are in `docs/tooling-survey.md` (the "Decisions" section, D1 onwards).

Each item says which layer kind it uses (see D5: country shading, shapes, lines, points) and its
timeline support (present only, last 12 months, or back to 1900).

## In progress

**Run order** (user's choice, 2026-11-30; the 1:05 AM scheduled task follows it and resumes at the first
unticked item): the card filters below → Flights section under "Tools" (phase 1, then detailed airport
maps, then live map extras; free data only) → the rest of the Travel layer → Country relations. Each slice
starts only while the 5-hour usage window is under 50%, so one run may stop partway.

- [ ] **Click a currency or language in the card to filter its layer** (staged 2026-11-30, scheduled to run
  at 1:05 AM on 2026-12-01).
  - **What the visitor sees:** with China selected, clicking "Chinese Yuan (CNY)" in the card switches the
    Currency areas layer on (if it was off) with its drop-down set to CNY. The map then shows every country
    that uses the yuan, and the layer panel gives that currency's overall figures. Same for languages: with
    South Korea selected and Population on, clicking "Korean" switches Population off and Languages on
    (only one shading layer at a time, D5), with the drop-down set to Korean. The selected country and its
    card stay open, and the card refreshes (the clicked layer's section is now highlighted "On the map", D17).
  - **How (generic, no per-layer code):** a card section names its layer (`CountrySection.layerId`), and its
    rows carry ids (`Row.id`: the currency code in Currency areas' rows, the language code in Languages').
    A row is clickable when that layer has an option whose choices include the row's id; the click calls
    `setLayerOn(descriptor, true)` then `setOption(descriptor, option.key, row.id)` in `main.js`. That works
    whether the layer was on or off, and the existing one-shading rule switches the other shading layer off.
    Rows whose id isn't a choice (e.g. languages under 1 million speakers, left out of the drop-down) stay
    plain text.
  - **Where:** `country-panel.js` (the `table()` rows of layer sections, and the "today's" sections in
    `showPast`). Pass the descriptors (or a lookup "layer id + row id → option") and an
    `onFilterLayer(descriptor, key, value)` callback from `main.js`. Style like the existing `.pick` buttons
    (text-looking, underline on hover), with a title such as "Show every country that uses the Chinese
    Yuan". Optionally mark the row matching the layer's current choice ("shown on the map").
  - **Checks:** a test in the browser for both examples above (China/CNY with Currency areas off and on;
    South Korea/Korean with Population on), plus the past card (France in 1956 → French Franc). Front end
    only, so the Java tests just need to stay green. Update this checklist, add a survey decision (D18) and
    the project memory.

## Queued

- [ ] **Travel layer** ("Travel" group). Split into pieces that can each land on their own:
  - [ ] **Travel advisories, from one country about another.** Advisories belong to the country that
    issues them: the US advisory for Iran ("do not travel") shows in the **USA's** card, not in Russia's.
    With the Travel layer on and a country selected, the map shades every other country by that country's
    advice ("do not travel" down to "normal precautions"). Where the selected country publishes no
    advisories we can read, fall back to the US and UK's advice, and say so ("No advisories from Brazil;
    showing the US's"). A drop-down picks the source directly (US, UK, ...; default: follow the selected
    country).
    Candidate sources (all free; check terms and formats before building):
    - US State Department advisories RSS (levels 1-4), travel.state.gov.
    - UK FCDO travel advice via the GOV.UK Content API (Open Government Licence), one JSON document per
      country.
    - Canada (travel.gc.ca open data), Germany (Auswärtiges Amt open data), Australia (Smartraveller): to
      check.
    - Levels differ by source (US 1-4, UK mostly whole-country or parts "advise against all travel"), so
      map each to a common 4-step scale and say so in the legend.
  - [ ] **Country card: a "Travel info" section, after News.** The selected country's own advisories:
    the countries it warns against, grouped by level ("Do not travel: Iran, North Korea, ..."), each linking
    to the full advice (or the US/UK fallback, labelled). Also, for visitors going there:
    - entry and visa requirements by passport (candidate: the open Passport Index dataset on GitHub; check
      licence and freshness);
    - plugs and voltage, driving side, emergency numbers;
    - health notices (CDC travel notices RSS);
    - local time and time zones (already in the card), currency and languages (already, and clickable once
      the scheduled filter item lands).
  - [ ] **Airports as a Travel sub-layer.** Built as Flights tool slices 1a and 1b (below): airport points
    from OurAirports, an airport card, and at high zoom the airport's layout ("Detailed airport maps").
  - The layer is present-day only; advisories refresh daily on the server and are cached.

- [ ] **Country relations in the card.** For the selected country, its notable relations with other
  nations: trade agreements, pacts and alliances, trade wars, declared wars. Possible sources: Wikidata
  (memberships, treaties, alliances; "participant in" for wars), GDELT event pairs from the news already
  collected (cooperation vs conflict tone). Shown as a card section, and optionally as lines between
  countries on the map.
- [ ] **Wildfire history.** Fires are present-day only for now (last 7 days). Past years need NASA FIRMS'
  archive (free account and key) or GWIS burned-area statistics per country (2002 on).

## Tools

Tools are things you *do* on the map rather than layers you switch on. They open from the search box or a
Tools button and use the same map, cards and link state.

### [ ] Flights tool (the first tool), modelled on the Flighty iOS app

Type a flight number (AA3455), an airline or an airport into the search box (or a Tools → Flights panel) to
get a flight card and see the flight on the map. The goal is to get as close to Flighty as free data
allows, then add a paid source for the parts that need one. Comparison, feature by feature:

| Flighty feature | Our source | Free? | How close |
|---|---|---|---|
| Search by airline, airport or flight number | OurAirports (airports, public domain) + an airline list (Wikidata IATA/ICAO codes, CC0) | Yes | Same |
| Route line on the map, distance, flight time | Great circle between the two airports | Yes | Same |
| Departure/arrival airports with local times and "no time zone change" | Airports + time zones; real local time needs IANA zones (e.g. the timezone-boundary-builder data, ODbL) rather than our standard-time zones | Yes | Same |
| Weather at each airport | aviationweather.gov Data API (METAR/TAF, NOAA, no key) | Yes | Same |
| Airport status: delays, ground stops | FAA NAS Status (US only, free); elsewhere none free | US only | Partial |
| Live position of the plane in the air | ADS-B: OpenSky Network (free with an account, OAuth2, non-commercial, daily credit limit), or adsb.lol / airplanes.live (check current terms) | Yes, non-commercial | Close, when the callsign is known (regional partners fly under their own callsigns: AA3455 may be "ENY3455") |
| Aircraft type, registration, age ("Where's my plane?") | Registration from the flight's ADS-B transponder; type, owner and build year from the FAA aircraft registry (US, public domain) and the OpenSky aircraft database | Mostly | Close once airborne; before take-off the assigned aircraft needs a paid source |
| Scheduled / estimated / actual times, taxi times, delays | Paid: FlightAware AeroAPI (Personal tier: about $5 of queries free each month, personal-use licence), AeroDataBox, aviationstack (100 free requests a month), Cirium/OAG (enterprise) | No | Needs a paid key |
| Gate, terminal, baggage claim | Paid status APIs only (AeroAPI and similar) | No | Needs a paid key |
| Inbound flight and its delay | Paid status APIs (the aircraft's previous leg) | No | Needs a paid key |
| Predicted take-off and landing (FlightAware Foresight) | AeroAPI's Foresight add-on (paid) | No | Paid only |
| Arrival forecast: share of late arrivals for this flight number | US Bureau of Transportation Statistics on-time data (free, monthly, about 2 months behind, US airlines only) | US only | Close for US flights, but months old rather than the last 60 days |
| Airports overview: on-time %, average delay, cancellations per airport | Worked out from flight data: needs a paid feed worldwide; BTS gives US history | No (live) | Partial |
| Airport maps: terminals, gates, taxiways, nearby aircraft | See "Detailed airport maps" below | Yes | Close at airport scale on the globe |
| My Flights, Friends, Passport, calendar sync, Live Share, Live Activity | App and account features; this site has no accounts by design (everything per visitor, in the link) | — | Out of scope, except a share link and a "followed flights" list kept in the link or the browser |

**Decided 2026-11-30:** this is a personal project, so the tool uses **free data only**. Order: the card
filters (In progress) first, then phase 1 below, then "Detailed airport maps and terrain". The paid phase is
parked.

- [ ] **1. Free foundations** (next). Slices, each finished, tested and ticked before the next starts:
  - [ ] **1a. Airports layer.** A `PrepareMapData.java airports` mode turns OurAirports' CSVs
    (`https://davidmegginson.github.io/ourairports-data/airports.csv` and `runways.csv`, public domain) into
    a bundled file: large and medium airports that have an IATA code (name, IATA/ICAO codes, type,
    position, elevation, country, city, longest runway). Served by a POINTS layer "Airports" in a new
    Travel group (present only, its own `marker` shape), with a tooltip like "JFK · John F. Kennedy
    International".
  - [ ] **1b. Airport card.** Clicking an airport, or searching "JFK", "KJFK" or its name, opens a card with:
    - name, codes, city and country (flags as in the country card), elevation, runways, local time;
    - live parts from a cached server endpoint `/api/airports/{code}`: METAR and TAF weather from the
      aviationweather.gov Data API (`/api/data/metar?ids=KJFK&format=json`, `/api/data/taf?...`; NOAA, no
      key), put into plain words (wind, visibility, cloud base, VFR/IFR);
    - for US airports, delays and ground stops from the FAA NAS Status feed
      (`https://nasstatus.faa.gov/api/airport-status-information`, XML).
    Link state: `airport=KJFK`.
  - [ ] **1c. Flight lookup.** The search box recognises flight numbers ("AA3455", "AA 3455", "AAL3455"):
    - Airline codes IATA ↔ ICAO from Wikidata (P229/P230, CC0), bundled by a `PrepareMapData.java airlines`
      mode. Callsign = ICAO code + number.
    - Route (origin and destination) for a callsign from adsbdb (`https://api.adsbdb.com/v0/callsign/{cs}`,
      community route data, no key; check terms and accuracy). Regional partners (AA3455 may fly as
      ENY3455): try the marketing callsign, and say plainly when the route is unknown.
    - Live position when airborne from adsb.lol (`https://api.adsb.lol/v2/callsign/{cs}`, no key) or
      airplanes.live (same format, non-commercial, about 1 request a second). OpenSky needs an account
      with OAuth2 client credentials, so it's the fallback. Verify current terms first. Cache per callsign
      for about 15 s on the server; the open card refreshes every 30-60 s.
    - Aircraft: registration and type from the ADS-B answer, plus owner and build year from adsbdb's
      aircraft endpoint (`/v0/aircraft/{hex}`) or the FAA registry.
    Link state: `flight=AA3455`.
  - [ ] **1d. Flight card and map.**
    - The card: airline and number; origin → destination, each with its local time now, weather and FAA
      status; time zone change ("+3 h"); great-circle distance.
    - The map: the route line on both maps, and the plane as a rotated marker with altitude, speed and
      progress.
    - Aircraft details, and a short note on what needs a paid feed (scheduled times, gates, baggage,
      inbound plane).
  - [ ] **1e. (Optional) US on-time history.** BTS On-Time Performance monthly files (TranStats, large
    zips): the share of a US flight number's arrivals that were late over the latest available months. Only
    if the download size is manageable; otherwise drop it.
- [ ] **2. Paid status** (parked: free data only). If ever wanted, AeroAPI's Personal tier fits a personal
  project; the key would stay server-side in the git-ignored config, cached, with a monthly budget.
- [ ] **3. Live map extras** (after the airport maps).
  - Other aircraft around the selected airport (an ADS-B area query).
  - The flight's track so far.
  - The flight's gate highlighted when known.

### [ ] Detailed airport maps and terrain (after Flights phase 1)

Our base maps are world-scale (Natural Earth). Airport-scale detail needs street-level map data, which only
the globe can place accurately. **Decided 2026-11-30: zooming far in on the flat map switches to the globe.**
- **Hand-over:**
  - Past a zoom threshold on the flat map (about city scale), switch to the globe, centred on the same
    point at the matching zoom (reuse the existing view sync, `flyGlobeLike`). At that zoom the globe is
    already drawn flat (Mercator), so it doesn't look like a jump to a sphere.
  - Zooming back out below the threshold returns to the flat map, if that's where the visitor came from.
  - The link (`mode`, `view`) records where the visitor ends up.
- **Vector tiles from OpenStreetMap** on the globe: OpenFreeMap serves OpenMapTiles-schema tiles free, with
  no key or sign-up. MapLibre (the globe) draws them directly. The aeroway layer has runways, taxiways,
  aprons, gates and helipads; terminal buildings are in the building layer. Fade them in past a zoom level
  (around city scale), so the world view stays as it is. Self-hosting (Protomaps or OpenFreeMap's own
  files) is the fallback if the public instance's limits become a problem.
- **Terrain:** MapLibre terrain and hillshading from open elevation tiles (AWS Terrain Tiles, Terrarium
  format, free), for the 3D look Flighty has near airports.
- **Gates and terminals as data:** OpenStreetMap `aeroway=gate` (with `ref`, the gate number) and
  `aeroway=terminal`, fetched for an airport on demand (Overpass API) and cached, so the card can list
  gates and the map can highlight "B1".
- Licences: OpenStreetMap data is ODbL (credit "© OpenStreetMap contributors"); OpenFreeMap adds its
  attribution automatically.

## Ideas noted, not yet asked for

- Name more states by period (the curated list in `PrepareMapData.java`, `HISTORICAL_STATES`, has ~20), and
  mark colonies with their ruling country (e.g. "French Algeria"), perhaps from Wikidata's "colony of".

- Refugee flows (UNHCR, yearly since 1951) as lines between countries.
- Timeline playback (▶ steps through the years).
- Compare two countries side by side.
- Group the same news story from many outlets into one row ("+12 sources").
- Satellite imagery as a base map (NASA GIBS), which needs an image-tile layer kind.
- Planned since the start (see the survey): a disasters and crises layer from GDACS, and a retention policy
  for collected news.

## Done

- [x] **Card sections tied to the map** (survey D17). A card section whose layer is switched on (e.g. Volcanic
  eruptions, News) is lightly tinted with an "On the map" tag. Cards also show **time zones**:
  - a city's zone;
  - the zone or zones a state, region or grouping spans;
  - a country's range when it spans several ("UTC−10:00 to UTC−05:00 · 6 zones").

  The time-zone line is highlighted while the Time zones switch is on. Standard time only, as on the map.

- [x] **Past states you can pick, with history** (survey D16). On a past year, hover and click pick the
  states of that year (their outlines, not today's), and the card shows:
  - the state's name for the period (e.g. Russian Empire, Soviet Union) and its borders' dates and capital;
  - a short Wikipedia introduction;
  - that year's notable wars, revolutions, coups, annexations, independence, treaties and constitutions
    (Wikidata);
  - which of today's countries hold its land.

  Search picks the state of that year too, and the link keeps it (`past=`). Known gaps: CShapes doesn't mark
  colonies, so a colony reads as its later country (Algeria in 1956). Wikidata's event coverage is uneven,
  and only events with articles in 10+ Wikipedias are kept. The globe's version wasn't checked visually.

- [x] **More hazards** (survey D15). Each also covers past years except fires:
  - **Volcanic eruptions** (triangles, key 4): Smithsonian Global Volcanism Program, every confirmed eruption
    since 1880, sized by explosivity (VEI). Bundled by `PrepareMapData.java eruptions`; non-commercial use
    with credit.
  - **Tropical storms** (lines, key 5): NOAA IBTrACS, every hurricane, typhoon and cyclone track since 1900,
    thicker for stronger winds. Bundled by `PrepareMapData.java storms`; the newest storms are fetched by
    the app (every 12 hours) from IBTrACS' "last 3 years" file.
  - **Active fires** (squares, key 6): NASA FIRMS MODIS detections from the last 7 days, grouped into 1°
    squares; fetched every 3 hours, present day only (history queued above).
  - Point layers now differ by shape (earthquakes circles, volcanoes triangles, fires squares), and the
    Update button refreshes storms and fires too. Keys run in a fixed order and continue to "-" and "=".

- [x] **Population, back to 1960** ("People & culture", key 7). World Bank indicators (SP.POP.TOTL, CC BY 4.0),
  1960–2025 for 217 countries, bundled as `src/main/resources/data/population.json` by
  `scripts/PrepareMapData.java population`; re-run it yearly (the World Bank adds a year around mid-year).
  Log-scale shading, "most populous" list with the world total, and a card section (that year, latest, 1960,
  change, share of the world). Taiwan isn't in World Bank data. More indicators (GDP per head, life
  expectancy) can be added later as a drop-down on the same layer. (2026-11-30, survey D14.)

- [x] **Time zones** (base map, key 0; Shift+0 switches it on or off). Natural Earth time zones (public
  domain). Hover shows the zone, the current *standard* time there and, over open sea, example places.
  Daylight saving isn't applied: one zone covers places with different rules. Flat map and globe. (2026-11-30, survey D13.)
- [x] **Historical borders on the timeline.** CShapes 2.0 (ETH Zürich), 1886–2019: for a past year the map
  draws the borders of 1 January that year, and hover adds "In 1950: Russia (Soviet Union)" where the
  country of the time differs from today's. Countries keep today's shapes underneath, so selection and
  data shading stay on today's countries. Licence **CC BY-NC-SA 4.0**: the site must stay non-commercial
  while it uses this data, credit it (done in the map's credit line), and share the processed file under the
  same licence. (2026-11-30, survey D13.)

See the survey's decisions D1–D12 for what's built so far: news collection and classification, admin
tools, the Equal Earth map and 3D globe, layers (news impact, earthquakes, languages, currency value and
areas), states and provinces, place search, flags, clickable country cards, number-key shortcuts.
