# Countries and regions from Overture Maps

The globe's countries, states, provinces and regions, and the flat map's states, come from
[Overture Maps](https://overturemaps.org)' *divisions* theme: OpenStreetMap's borders, clipped to OpenStreetMap's
coastline. Fills, clicks, outlines and border lines all use the same shapes at every zoom, and they line up with
the globe's OpenStreetMap close-up map. The flat map's countries stay Natural Earth's: they're the app's list of
countries, which the cards and data layers are keyed by.

Licence: ODbL. Credit "© OpenStreetMap contributors, Overture Maps" (the map's credits line does).

## Refreshing

From the repository root, in this order. Overture publishes a release about once a month; the release used is
`FetchDivisions.DEFAULT_RELEASE` (or pass `-Drelease=...`).

```bash
# 1. Fetch countries, regions and their land borders (~90 s; streams ~5 GB, keeps ~0.6 GB in tools/divisions/work)
./mvnw -q -f tools/divisions/pom.xml compile exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.FetchDivisions

# 2. The globe's tiles: tools/divisions/work/divisions.pmtiles (~330 MB, ~20 s)
./mvnw -q -f tools/divisions/pom.xml exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.BuildDivisionTiles

# 3. The flat map's states: src/main/resources/static/data/subdivisions.json (~5 MB, ~1 min; give Maven a few GB)
MAVEN_OPTS=-Xmx6g ./mvnw -q -f tools/divisions/pom.xml exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.MakeFlatShapes

# 4. The search index and region flags, from the new states (downloads Natural Earth's cities and features)
java scripts/PrepareMapData.java places
java scripts/PrepareMapData.java flags

# 5. Which states have a disputed border, and who with, for their cards: static/data/disputed-borders.json (~10 s)
./mvnw -q -f tools/divisions/pom.xml exec:java -Dexec.mainClass=io.github.jrpryer.worldinlayers.divisions.FindDisputedBorders
```

Steps 3 to 5 change files in the repository: commit them. The tile file isn't committed: the app reads it from
`divisions.tiles` (default `tools/divisions/work/divisions.pmtiles`; on the server `DIVISIONS_TILES`, see
DEPLOY.md step 7) and picks a rebuilt one up within ten seconds. Without it the globe falls back to the flat
map's Natural Earth shapes.

For a quick trial, `-DareaFiles='part-00000-*'` in step 1 fetches one of the eight area files (mostly the
Americas).

## What's in the tiles

| Layer | What | Properties |
|---|---|---|
| `countries` | Countries and dependencies, clipped to land | `code` (the app's country), `country` (Overture's ISO code), `name`, `wikidata`, `subtype`, `id` |
| `regions` | First-level regions, clipped to land | `code` (ISO 3166-2, or Overture's id), `iso` (the app's country), `name`, `kind` ("state"...), `wikidata`, `id` |
| `country_lines`, `region_lines` | Land borders only (no coastlines) | `disputed` = 1 where disputed |

`code` is what the app selects by, so a country or region picked on one map is the same one on the other.
Overture lists a few places on their own that the app keeps inside a country (French Guiana in France, Svalbard in
Norway...: `AppCountries.PART_OF`); disputed areas go to whichever country the app's own map has there. Areas
Overture names "Extent of … claim" are left out: they're claimed waters, not land (the one at Liancourt Rocks
was a 1,600 km² disc that showed as a round island in the Sea of Japan).

Tiles are built down to zoom 11 (borders within ~5 m) and enlarged beyond that. Zoom 12 is about twice the size.
