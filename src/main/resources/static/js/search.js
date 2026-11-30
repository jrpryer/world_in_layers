/**
 * "Find a country, state, city, or geographic feature": a search box with a suggestion list over the
 * gazetteer in /data/places.json (Natural Earth, prepared by scripts/PrepareMapData.java). The index
 * (~18,000 names) loads the first time the box is used, and matching runs in the browser.
 *
 * Ranking: how well the name matches (exact, starts with, a word starts with, contains), then what it is
 * (countries, then capitals and regions, big cities, states, other cities by population, then physical features).
 */
import { getJson } from './api.js';

const MAX_RESULTS = 8;

/** Lower-case, accents removed: "Île-de-France" and "ile de france" compare equal. */
export function fold(text) {
  return text.normalize('NFD').replace(/\p{M}+/gu, '').toLowerCase().replace(/[-‐']/g, ' ').replace(/\s+/g, ' ').trim();
}

function matchQuality(name, query) {
  if (name === query) {
    return 0;
  }
  if (name.startsWith(query)) {
    return 1;
  }
  if (name.includes(` ${query}`)) {
    return 2;
  }
  return name.includes(query) ? 3 : -1;
}

export function createSearch({ input, list, onPick }) {
  let places = null;
  let loading = null;
  let results = [];
  let active = -1;

  function load() {
    if (!loading) {
      loading = getJson('/data/places.json').then((data) => {
        places = data.places.map(([name, kind, parent, code, iso, lon, lat, bbox, rank, population]) => ({
          name, kind, parent, code, iso, lon, lat, bbox, rank, population, folded: fold(name),
          // capitals and big cities usually beat a same-named state or department ("Paris", "Mexico City")
          order: kind === 'capital city' ? 1 : kind === 'city' && population >= 1e6 ? 1.9 : rank,
        }));
      }).catch((err) => {
        loading = null;
        throw err;
      });
    }
    return loading;
  }

  function search(text) {
    const query = fold(text);
    if (!query || !places) {
      return [];
    }
    const scored = [];
    for (const place of places) {
      const quality = matchQuality(place.folded, query);
      if (quality >= 0) {
        scored.push({ place, quality });
      }
    }
    scored.sort((a, b) => a.quality - b.quality
      || a.place.order - b.place.order
      || b.place.population - a.place.population
      || a.place.name.length - b.place.name.length);
    // the same name and kind in the same place appears once (e.g. a lake listed under two names)
    const seen = new Set();
    const unique = [];
    for (const { place } of scored) {
      const key = `${place.name}|${place.kind}|${place.parent}`;
      if (!seen.has(key)) {
        seen.add(key);
        unique.push(place);
      }
      if (unique.length === MAX_RESULTS) {
        break;
      }
    }
    return unique;
  }

  function render() {
    list.replaceChildren();
    results.forEach((place, i) => {
      const li = document.createElement('li');
      li.id = `search-result-${i}`;
      li.setAttribute('role', 'option');
      li.setAttribute('aria-selected', String(i === active));
      const name = document.createElement('strong');
      name.textContent = place.name;
      const detail = document.createElement('span');
      detail.textContent = place.parent ? `${place.kind} · ${place.parent}` : place.kind;
      li.append(name, detail);
      // mousedown, not click: picks before the input loses focus and closes the list
      li.addEventListener('mousedown', (event) => {
        event.preventDefault();
        pick(place);
      });
      list.append(li);
    });
    list.hidden = results.length === 0;
    input.setAttribute('aria-expanded', String(!list.hidden));
    input.setAttribute('aria-activedescendant', active >= 0 ? `search-result-${active}` : '');
  }

  function close() {
    results = [];
    active = -1;
    render();
  }

  function pick(place) {
    input.value = '';
    close();
    input.blur();
    onPick(place);
  }

  async function update() {
    try {
      await load();
    }
    catch {
      list.replaceChildren(Object.assign(document.createElement('li'), { textContent: "Couldn't load the place list." }));
      list.hidden = false;
      return;
    }
    results = search(input.value);
    active = results.length ? 0 : -1;
    render();
  }

  input.addEventListener('focus', () => load().catch(() => {}));
  input.addEventListener('input', update);
  input.addEventListener('blur', () => setTimeout(close, 100));
  input.addEventListener('keydown', (event) => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      if (results.length) {
        active = (active + (event.key === 'ArrowDown' ? 1 : -1) + results.length) % results.length;
        render();
      }
    }
    else if (event.key === 'Enter') {
      event.preventDefault();
      if (results[active]) {
        pick(results[active]);
      }
    }
    else if (event.key === 'Escape') {
      event.stopPropagation();
      close();
    }
  });

  return { load };
}
