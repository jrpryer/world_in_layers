/**
 * The gazetteer in /data/places.json (Natural Earth, prepared by scripts/PrepareMapData.java): ~18,000
 * countries, groupings such as Scotland, states and provinces, cities and geographic features. It loads
 * once, the first time something needs it, and is shared by the search box and the country panel (capitals,
 * clickable flags).
 */
import { getJson } from './api.js';

/** Lower-case, accents removed: "Île-de-France" and "ile de france" compare equal. */
export function fold(text) {
  return text.normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase().replace(/[-‐']/g, ' ').replace(/\s+/g, ' ').trim();
}

let loading = null;

/** @returns Promise<{ all, byWikidata, byCode, capitals }> */
export function loadPlaces() {
  if (!loading) {
    loading = getJson('/data/places.json').then((data) => {
      const all = data.places.map(([name, kind, parent, code, iso, lon, lat, bbox, rank, population, wikidata]) => ({
        name, kind, parent, code, iso, lon, lat, bbox, rank, population, wikidata, folded: fold(name),
        // capitals and big cities usually beat a same-named state or department ("Paris", "Mexico City")
        order: kind === 'capital city' ? 1 : kind === 'city' && population >= 1e6 ? 1.9 : rank,
      }));
      const byWikidata = new Map();
      const byCode = new Map();
      const capitals = new Map(); // iso -> capital cities, biggest first
      for (const place of all) {
        if (place.wikidata && !byWikidata.has(place.wikidata)) {
          byWikidata.set(place.wikidata, place);
        }
        if (place.code && !byCode.has(place.code)) {
          byCode.set(place.code, place);
        }
        if (place.kind === 'capital city' && place.iso) {
          capitals.set(place.iso, [...(capitals.get(place.iso) || []), place]);
        }
      }
      for (const list of capitals.values()) {
        list.sort((a, b) => b.population - a.population);
      }
      return { all, byWikidata, byCode, capitals };
    }).catch((err) => {
      loading = null;
      throw err;
    });
  }
  return loading;
}

let airportsLoading = null;

/**
 * Airports with scheduled flights (/data/airports.json, from OurAirports, prepared by
 * scripts/PrepareMapData.java airports), for search. Loads the first time it's needed.
 */
export function loadAirports() {
  if (!airportsLoading) {
    airportsLoading = getJson('/data/airports.json')
      .then((data) => data.airports.map(([icao, iata, name, size, lon, lat, elevationFt, iso, region, city]) => ({
        icao, iata, name, size, lon, lat, elevationFt, iso, region, city,
      })))
      .catch((err) => {
        airportsLoading = null;
        throw err;
      });
  }
  return airportsLoading;
}

/** A country's capital cities (most countries have one; a few, such as South Africa, have several). */
export async function capitalsOf(iso) {
  if (!iso) {
    return [];
  }
  const { capitals } = await loadPlaces();
  return capitals.get(iso) || [];
}
