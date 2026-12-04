/**
 * "Find a country, state, city, or geographic feature": a search box with a suggestion list over the
 * gazetteer in /data/places.json (Natural Earth, prepared by scripts/PrepareMapData.java). The index
 * (~18,000 names) loads the first time the box is used, and matching runs in the browser.
 *
 * Ranking: how well the name matches (exact, starts with, a word starts with, contains), then what it is
 * (countries, then capitals and regions, big cities, states, other cities by population, then physical features).
 */
import { fold, loadPlaces, loadAirports } from './places.js';
import { longDate, parseDate } from './trips.js';

const AIRPORT_KIND = { L: 'large airport', M: 'airport', S: 'small airport' };

/**
 * Airports as search entries: found by name, or first of all by their IATA (JFK) or ICAO (KJFK) code.
 * They rank after capitals, regions and big cities, so "Dallas" is the city and "DFW" the airport.
 */
function airportPlaces(airports) {
  return airports.map((a) => ({
    name: `${a.name} (${a.iata})`, kind: AIRPORT_KIND[a.size], parent: a.city || '', airport: a.icao,
    lon: a.lon, lat: a.lat, iso: a.iso,
    folded: fold(a.name), codes: [a.iata.toLowerCase(), a.icao.toLowerCase()], order: 3.5, population: { L: 3, M: 2, S: 1 }[a.size],
  }));
}

const MAX_RESULTS = 8;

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

/**
 * @param saved () => trips kept in this browser, [{ token, label }]: listed when the box is empty and focused
 *              ("My trips"), and found by their flights' numbers
 */
export function createSearch({ input, list, onPick, saved = () => [] }) {
  let places = null;
  let results = [];
  let active = -1;

  async function load() {
    if (!places) {
      const [gazetteer, airports] = await Promise.all([loadPlaces(), loadAirports().catch(() => [])]);
      places = [...gazetteer.all, ...airportPlaces(airports)];
    }
  }

  /** My trips, as search results. */
  function trips(filter = '') {
    const f = filter.replace(/[\s-]/g, '').toUpperCase();
    return saved()
      .filter((t) => !f || t.token.toUpperCase().includes(f))
      .slice(0, MAX_RESULTS)
      .map((t) => ({ name: t.label, kind: 'My trip', parent: '', trip: t.token }));
  }

  function search(text) {
    const query = fold(text);
    if (!query) {
      return trips();
    }
    if (!places) {
      return [];
    }
    // a flight number ("AA100", "ba 117", "AAL100") comes first, as a flight to look up; with a date after it
    // ("BA286 12 Mar", "ba286 2027-03-12", "BA286 tomorrow"), that day's flight
    const dated = /^\s*([A-Za-z0-9]{2,3}\s?-?\d{1,4}[A-Za-z]{0,2})\s+(.+)$/.exec(text);
    const date = dated ? parseDate(dated[2]) : null;
    const number = (date ? dated[1] : text).replace(/[\s-]/g, '').toUpperCase();
    // an airline code (2-3 characters, at least one a letter: "AA", "B6", "AAL"), then 1-4 digits and maybe a letter
    const isNumber = /^(?=[A-Z0-9]{0,2}[A-Z])[A-Z0-9]{2,3}\d{1,4}[A-Z]{0,2}$/.test(number);
    const flight = !isNumber ? []
      : date ? [{ name: `Flight ${number} on ${longDate(date)}`, kind: 'its schedule that day', parent: '', trip: `${number}@${date}` }]
        : [{ name: `Flight ${number}`, kind: 'look up its route and position', parent: '', flight: number },
          ...trips(number).slice(0, 2)];
    if (date) {
      return flight;
    }
    const scored = [];
    for (const place of places) {
      const quality = place.codes?.includes(query) ? 0 : matchQuality(place.folded, query);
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
      if (unique.length === MAX_RESULTS - flight.length) {
        break;
      }
    }
    return [...flight, ...unique];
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

  input.addEventListener('focus', () => {
    load().catch(() => {});
    if (!input.value.trim()) {
      results = trips();
      active = -1;
      render();
    }
  });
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
