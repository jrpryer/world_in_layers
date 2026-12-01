/**
 * Flags for the country panel, from data/flags.json (built from Wikidata by scripts/PrepareMapData.java):
 * the country's flag, and for a place picked inside it the flags from the region down to the place, e.g.
 *
 *   Spain  >  Canary Islands (autonomous community)  >  Las Palmas (province)  >  Las Palmas de Gran Canaria
 *
 * Each level also names the place it stands for in the search index (places.js), where there is one, so
 * clicking a flag can select that region or state.
 *
 * The images come from GET /api/flags/{wikidataId}, which fetches each from Wikimedia Commons once and
 * caches it, so visitors' browsers never contact Wikimedia directly.
 */
import { getJson } from './api.js';
import { loadPlaces } from './places.js';

const EMPTY = { flags: {}, parents: {}, names: {}, groups: {} };
let list = null;

function load() {
  list = list || getJson('/data/flags.json').catch((err) => {
    console.warn('Flag list failed to load', err);
    list = null; // try again next time
    return EMPTY;
  });
  return list;
}

export const flagUrl = (wikidataId) => `/api/flags/${encodeURIComponent(wikidataId)}`;

/** Whether a Wikidata id has a flag (resolves to false while the list can't be loaded). */
export async function hasFlag(wikidataId) {
  return Boolean(wikidataId && (await load()).flags[wikidataId]);
}

/**
 * @param countryId the country's Wikidata id
 * @param place the picked place, if any: { name, kind, code, wikidata, lonLat }, plus for a state or province
 *        { subdivision: true, iso, unit, region }
 * @param subdivisionAt (lonLat) => Promise<{ name, kind, wikidata, iso, unit, region } | null>, the state or
 *        province at a point
 * @returns {{ country: string|null, chain: { id, name, kind, picked, place }[] }}
 *   chain runs from the largest region down to the picked place; regions without a flag are left out, the
 *   picked place is always included (id null if it has no flag). `place` is the search-index entry to
 *   select when the level is clicked, if there is one.
 */
export async function flagsFor(countryId, place, subdivisionAt) {
  const [data, index] = await Promise.all([load(), loadPlaces().catch(() => null)]);
  const has = (id) => Boolean(id && data.flags[id]);
  const groupOf = new Map(Object.entries(data.groups).map(([key, id]) => [id, `group:${key}`]));
  /** The search entry for a Wikidata id: a grouping such as Scotland, or a state, city or feature. */
  const placeFor = (id) => (id && index ? index.byCode.get(groupOf.get(id)) || index.byWikidata.get(id) || null : null);

  const chain = [];
  const seen = new Set();
  const push = (id, name, kind, picked = false, target = null) => {
    if (id && seen.has(id)) {
      return;
    }
    if (id) {
      seen.add(id);
    }
    chain.push({ id: has(id) ? id : null, name, kind, picked, place: target || placeFor(id) });
  };

  /**
   * The flagged regions above a state or region, largest first. Where Wikidata names none, Natural Earth's
   * own grouping of the state is used instead (`where`: { iso, unit, region }), e.g. Paris -> Île-de-France.
   */
  const regionsAbove = (id, where) => {
    const parents = (id && data.parents[id]) || [];
    for (const parent of [...parents].reverse()) {
      if (has(parent) && data.names[parent]) {
        push(parent, data.names[parent][0], data.names[parent][1]);
      }
    }
    if (parents.length || !where?.iso) {
      return;
    }
    for (const group of [where.unit, where.region]) {
      const gid = group ? data.groups[`${where.iso}|${group}`] : null;
      if (has(gid)) {
        push(gid, data.names[gid]?.[0] || group, data.names[gid]?.[1] || 'region', false,
          index?.byCode.get(`group:${where.iso}|${group}`));
      }
    }
  };

  if (place) {
    if (place.code?.startsWith('group:')) {
      // a grouping from the search box, such as Scotland or the Canary Islands
      const id = data.groups[place.code.slice('group:'.length)] || null;
      if (id) {
        regionsAbove(id);
      }
      push(id, place.name, place.kind, true, place);
    }
    else if (place.subdivision) {
      regionsAbove(place.wikidata, place);
      push(place.wikidata, place.name, place.kind, true, place);
    }
    else {
      // a city or feature: add the state or province it's in, and that state's regions
      const state = place.lonLat ? await subdivisionAt(place.lonLat).catch(() => null) : null;
      if (state) {
        regionsAbove(state.wikidata, state);
        // some cities are their own state or department (Paris, Berlin): list them once, as the picked place
        if (has(state.wikidata) && state.wikidata !== place.wikidata) {
          push(state.wikidata, state.name, state.kind, false, index?.byCode.get(state.code));
        }
      }
      push(place.wikidata, place.name, place.kind, true, place);
    }
  }
  return { country: has(countryId) ? countryId : null, chain };
}
