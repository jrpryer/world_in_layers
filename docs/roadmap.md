# Roadmap: features we want in the finished app

A working checklist, built up across sessions. Tick items as they land, and keep each item's notes
current so the next session can start from here without re-deriving anything. Design decisions behind
finished work are in `docs/tooling-survey.md` (the "Decisions" section, D1 onwards).

Each item says which layer kind it uses (see D5: country shading, shapes, lines, points) and its
timeline support (present only, last 12 months, or back to 1900).

## In progress

Nothing in progress. The run order the user chose on 2026-11-30 (card filters → Flights → Travel → Country
relations) was finished by hand on 2026-12-01.

## Queued

- [x] **Travel layer** ("Travel" group; done 2026-12-01, survey D20, except the visa and health pieces noted below).
  Split into pieces that can each land on their own:
  - [x] **Travel advisories, from one country about another** (done: `travel/Advisories` +
    `TravelAdvisoriesLayer`, "Advice from" US/UK/Canada/Germany; US 213, UK 218 of 226 (8 names unmatched),
    Canada 230, Germany 200 destinations; Australia's Smartraveller has no open feed, left out). Advisories belong to the country that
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
  - [x] **Country card: a "Travel info" section, after News** (done: plugs and voltage, driving side,
    emergency numbers, calling code from Wikidata (`PrepareMapData.java travelfacts`); each government's
    advice about the country, linked; an issuing country's own advice summed up, clickable to show it on the
    map. Not done yet: visas by passport, CDC health notices). The selected country's own advisories:
    the countries it warns against, grouped by level ("Do not travel: Iran, North Korea, ..."), each linking
    to the full advice (or the US/UK fallback, labelled). Also, for visitors going there:
    - entry and visa requirements by passport (candidate: the open Passport Index dataset on GitHub; check
      licence and freshness);
    - plugs and voltage, driving side, emergency numbers;
    - health notices (CDC travel notices RSS);
    - local time and time zones (already in the card), currency and languages (already, and clickable once
      the scheduled filter item lands).
  - [x] **Airports as a Travel sub-layer.** Built as Flights tool slices 1a and 1b (below): airport points
    from OurAirports, an airport card, and at high zoom the airport's layout ("Detailed airport maps").
  - The layer is present-day only; advisories refresh daily on the server and are cached.

- [x] **Country relations in the card** (done 2026-12-01, survey D21): a "Relations" card section and a
  "Relations" shading layer (Politics group, "Relations of" any country; the card's "Its ties" row shows them on
  the map). From Wikidata: 31 curated groups (military alliances, economic blocs, political groups) and the
  ongoing wars, armed conflicts and trade wars since 2000 (16 at build time). Limits: Wikidata's memberships
  are uneven (Ukraine shows no Council of Europe or OSCE), and it doesn't record which side a conflict's
  participants are on, so the map says only "same conflict". Trade agreements (USMCA, CPTPP) aren't in yet.
  Originally: For the selected country, its notable relations with other
  nations: trade agreements, pacts and alliances, trade wars, declared wars. Possible sources: Wikidata
  (memberships, treaties, alliances; "participant in" for wars), GDELT event pairs from the news already
  collected (cooperation vs conflict tone). Shown as a card section, and optionally as lines between
  countries on the map.
- [ ] **Wildfire history.** Fires are present-day only for now (last 7 days). Past years need NASA FIRMS'
  archive (free account and key) or GWIS burned-area statistics per country (2002 on).

## Tools

Tools are things you *do* on the map rather than layers you switch on. They open from the search box or a
Tools button and use the same map, cards and link state.

### [x] Flights tool (the first tool), modelled on the Flighty iOS app (free phases done 2026-12-01, survey D19)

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
  - [x] **1a. Airports layer** (done 2026-12-01: `AirportsLayer` + `travel/Airports`, 4,008 airports, 724 KB;
    diamonds, "Show" large/medium/all; the country card lists its airports, biggest first by class then
    runway length, as passenger numbers aren't in the free data). Planned as: A `PrepareMapData.java airports` mode turns OurAirports' CSVs
    (`https://davidmegginson.github.io/ourairports-data/airports.csv` and `runways.csv`, public domain) into
    a bundled file: large and medium airports that have an IATA code (name, IATA/ICAO codes, type,
    position, elevation, country, city, longest runway). Served by a POINTS layer "Airports" in a new
    Travel group (present only, its own `marker` shape), with a tooltip like "JFK · John F. Kennedy
    International".
  - [x] **1b. Airport card** (done 2026-12-01: `/api/airports/{code}`, `AviationWeather`, `FaaStatus`;
    `?airport=JFK`; click a diamond, search by code or name, or pick one from a country card's Airports
    section; airports are gold on the map). Planned as: Clicking an airport, or searching "JFK", "KJFK" or its name, opens a card with:
    - name, codes, city and country (flags as in the country card), elevation, runways, local time;
    - live parts from a cached server endpoint `/api/airports/{code}`: METAR and TAF weather from the
      aviationweather.gov Data API (`/api/data/metar?ids=KJFK&format=json`, `/api/data/taf?...`; NOAA, no
      key), put into plain words (wind, visibility, cloud base, VFR/IFR);
    - for US airports, delays and ground stops from the FAA NAS Status feed
      (`https://nasstatus.faa.gov/api/airport-status-information`, XML).
    Link state: `airport=KJFK`.
  - [x] **1c. Flight lookup** (done 2026-12-01: `travel/Flights` + `/api/flights/{number}`; adsbdb takes
    "AA100" directly and returns the ICAO callsign, so no airline table was needed). Planned as: The search box recognises flight numbers ("AA3455", "AA 3455", "AAL3455"):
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
  - [x] **1d. Flight card and map** (done 2026-12-01: `?flight=BA172`, search box, gold great-circle route on
    both maps, solid where flown, the plane turned to its heading, refreshed every 30 s). Planned as:
    - The card: airline and number; origin → destination, each with its local time now, weather and FAA
      status; time zone change ("+3 h"); great-circle distance.
    - The map: the route line on both maps, and the plane as a rotated marker with altitude, speed and
      progress.
    - Aircraft details, and a short note on what needs a paid feed (scheduled times, gates, baggage,
      inbound plane).
  - [ ] **1e. (Optional, deferred) US on-time history.** Deferred 2026-12-01: each month is a ~70 MB
    download to boil down; worth it only if the US share of use justifies it. BTS On-Time Performance monthly files (TranStats, large
    zips): the share of a US flight number's arrivals that were late over the latest available months. Only
    if the download size is manageable; otherwise drop it.
- [ ] **2. Paid status** (parked: free data only). If ever wanted, AeroAPI's Personal tier fits a personal
  project; the key would stay server-side in the git-ignored config, cached, with a monthly budget.
- [x] **3. Live map extras** (done 2026-12-01: with an airport's card open, the planes within 25 nm are drawn
  on both maps, gold in the air and grey on the ground, refreshed every 30 s (`/api/airports/{code}/traffic`,
  adsb.lol). On the globe's close-up they sit at their stands. Hover shows the callsign; a click opens that
  flight. If the route isn't known, the card still shows the plane. The open flight's path is drawn from the
  positions heard since its card opened. Gates can't be highlighted: free data doesn't say which gate a
  flight uses.) Planned as:
  - Other aircraft around the selected airport (an ADS-B area query).
  - The flight's track so far.
  - The flight's gate highlighted when known.
- [x] **4. Dated flights and trips** (done 2026-12-04, decision D37: `trip=LX317@2026-12-20,LX38@2026-12-20`
  opens a trip card with each leg's airports, local times, flight time, clock change and live details around the
  day; the times and gates come from AeroDataBox's free plan when the site has a key (cached, 380 units a month)
  or are typed from the booking. Connections are timed and flagged when tight, missed or between airports;
  the walk between gates comes from OpenStreetMap's walkways via Overpass and is drawn dotted on the globe's
  close-up. "My trips" are kept in the browser; the search box takes "LX38 20 Dec"; the flight card has a date
  picker.) Planned as:
  - **A flight on a given day.** Pick the date a flight number flies, so the card finds that day's flight
    (routes and times can differ by day, and one number can have several legs). Today's adsbdb route is the
    one "usually flown", with no dates.
  - **Trips: connecting flights strung together.** For example, BA286 on 12 March, then BA117 the next day.
    The card shows the trip as a whole, the route as one line, and each leg's local times. Trips can be days
    ahead and are kept in the link like everything else (`trip=BA286@2027-03-12,BA117@2027-03-13`), or in the
    browser for a "my trips" list. There are no accounts.
  - **Connections:** the time between landing and the next boarding, with a warning when it's tight. Also
    the walking time between gates, worked out from OpenStreetMap's gate positions and footways in the
    globe's close-up tiles (aeroway=gate, footway), when both gates are known.
  - **Data:** scheduled times, dates and gates aren't in free data (see the table above). Two ways:
    - **Free:** the visitor types the times and gates from their booking. The app supplies the airports,
      weather, time zones, live positions on the day, connection times and gate-to-gate walks.
    - **Paid (phase 2):** a schedule source fills them in. AeroAPI's Personal tier, AeroDataBox and
      aviationstack's free 100 requests a month are the candidates; check what each gives for future dates.
      Free-data-only still stands, so this needs the user's OK first. (OK given 2026-12-04: AeroDataBox's
      free Basic plan, built with the free way as the fallback.)

### [x] Detailed airport maps and terrain (done 2026-12-01)

Built: the globe now zooms to street level (MapLibre zoom 17). From zoom 9 it draws OpenStreetMap detail
from OpenFreeMap: water, roads, buildings (from 13), aprons, runways with their names, gold taxiways, and gate
numbers from zoom 15 (e.g. JFK's B24-B35). Terrain is hillshading from the AWS Terrain Tiles; there's no
3D tilt, as the globe keeps pitch off. Natural Earth's coarse coastlines fade out as the detail fades in.
Zooming the flat map past its deepest level (zoom 7) hands over to the globe at the same spot (on the open
airport, if any), and zooming back out returns to the flat map. A double-click zoom no longer also selects
the country. Planned as:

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

- [x] **Plainer card wording** (survey D40, 2026-12-10, the user's request): the Relations heading switches the
  Relations layer on or off, in place of the "Its ties with other countries" row; Travel info's traffic side is a
  "Traffic lane" row drawn as arrows (↓ ↑ for driving on the right, ↑ ↓ on the left).

- [x] **On phones, search and Layers slide away together** (survey D39, 2026-12-10, the user's request): folding
  Layers slides it and the search bar off to the left, behind a small "›" tab at the top-left that brings both
  back.

- [x] **Form of government and leaders' parties** (survey D38, 2026-12-10, the user's request): the card's
  Leaders section opens with the country's form of government from the CIA World Factbook's final edition
  ("Constitutional federal republic"), and each leader's party follows their name ("Donald Trump (Republican
  Party)"), from Wikidata.

- [x] **No zoom-in when typing on iPhones** (survey D38, 2026-12-10, the user's report): on touch screens the
  search box and trip fields use 16px text, so iOS no longer zooms the page in when they get focus.

- [x] **News impact's list follows the selected country** (survey D36, 2026-12-04, the user's request): a
  "From" filter under Show narrows the list to the selected country (World with nothing selected, and the
  visitor can choose World). The card keeps its 10 newest and offers "See the other N stories in the News impact
  list", which opens that list on the country.

- [x] **Real GDELT headlines; the card follows Show; a month of stories** (survey D35, 2026-12-04, the user's
  requests): GDELT stories use the page's own title (and publication time) from GDELT's Knowledge Graph file,
  not one rebuilt from the address. The card's News lists the 10 newest stories with the layer's Show filter.
  Stories are kept for 31 days (`news.keep-days`); older ones are deleted, their daily counts kept, so past
  months still shade the map.

- [x] **No disc at Liancourt Rocks** (2026-12-04, the user's report): the globe drew a round "island" in the Sea
  of Japan, Overture's "Extent of Japanese claim at Liancourt Rocks" (1,600 km² of claimed sea). The tile
  builder leaves out areas named "Extent of … claim"; the server needs the rebuilt `divisions.pmtiles`.

- [x] **News impact on by default** (2026-12-03, the user's call): a visit without `layers=` in its link opens
  with News impact on; a link's own `layers=` (an empty one too) still decides.

- [x] **The globe's detail follows the camera's height** (survey D34, 2026-12-03, the user's report): dragging
  the globe towards the equator no longer brings in roads, names and the close-up map without zooming. MapLibre
  raises its zoom number there at the same height; the style's zooms now move with the latitude to match.

- [x] **News impact's story list; a card that folds on phones** (survey D33, 2026-12-03, the user's requests): the
  layer names the country with the most coverage in one line, then lists every story the Show filter counts,
  newest first, loading more as it scrolls; a line selects its country and opens the card at its news. Each
  layer's description sits behind an [i]. On a phone the card folds to its title row and stays folded until
  unfolded, and the card and the Layers panel are never both open.

- [x] **Disputed borders on state cards** (survey D32, 2026-12-03, the user's request): a picked state, province
  or region with a disputed border says so on its card, and who with (e.g. Ladakh: Aksai Chin, Xinjiang and
  Xizang, China). Also fixed: the globe had no land behind the HTTPS site (its shapes tiles were asked for over
  http).

- [x] **Map and tools polish** (survey D26–D31, 2026-12-01, the user's requests):
  - City, town and airport names on the globe are clickable. Countries and regions come from Overture Maps
    (OpenStreetMap's borders and coastlines) at every zoom.
  - The 2D/3D hand-over keeps the scale, with a lock to stop it. The flat map zooms further out.
  - Every source is in an [i] box by the title. Right-click (or a long press) deselects.
  - **Size comparisons:** drag copies of countries or states over the map.
  - **Your own colours:** recolour layers and copies, with default colours for six shading layers.
  - Relations follows the selected country. Keys 9 and 0 cover all of Travel and all of Hazards.

- [x] **Timeline: Now on the track, months that open out** (survey D23, 2026-12-01, the user's request).
  - The separate Now button is gone; the "Now" at the end of the track is the button.
  - The recent months fold into a narrow band labelled with the year ("2026") while the timeline is on a
    year. Past the last year (on a month or Now), the band opens to a tick and initial per month while the
    years close up, and it folds again when the timeline goes back to a year.
  - On a phone, the open months fill the whole track, with a "‹ 2025" stub at the left: sliding onto it
    (or ‹ from January) folds them back to the years.

- [x] **Layer order, number keys and local time** (survey D22, 2026-12-01, the user's request).
  - **Order:** the panel lists News first (under the base map) and Hazards last.
  - **Number keys** run down the list: 1 states, 2 time zones, 3 News impact, 4 Currency areas, 5 Currency
    value, 6 Languages, 7 Population, 8 Relations, 9 Airports, 0 Travel advisories, then − Active fires and
    = Major earthquakes. Country borders has no key; Tropical storms and Volcanic eruptions have none left.
  - **Local time:** the time at a picked city, an airport or a one-zone country is on its own large bold
    line under the time zones; the zone lines show only the UTC offsets. The flight card's local times are
    bold too.

- [x] **Map defaults** (2026-12-01, the user's request): the latitude & longitude grid is always drawn and has
  no switch (older links' `base=...grid` is ignored), and the map opens with no data layers on (it used to
  open with Major earthquakes).

- [x] **Card rows that filter the map** (survey D18, 2026-12-01). In a card, a currency or language row is a
  button: China's "Chinese Yuan (CNY)" switches Currency areas on with CNY chosen; South Korea's "Korean"
  switches Languages on with Korean (and Population off). The selection stays, the panel's drop-down
  follows, and the row gets a "Shown" tag. Generic: any row whose id is a choice of its layer's option.
  Works in past cards' "today's" sections too (France 1970 → French Franc). The currency data starts the
  French franc in 1960, so France before then has no currency rows.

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
