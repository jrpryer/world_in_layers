/**
 * The country focus panel: name, links, current leaders, and one section from every layer that has
 * something to say about the country (GET /api/countries/{iso}). New layers add sections here by
 * implementing DataLayer.countrySection on the server. Flags (flags.js) head the panel: the country's beside
 * its name, and the picked place's with the regions it sits in.
 */
import { flagUrl } from './flags.js';
import { longDate, today } from './trips.js';

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== undefined) {
    node.textContent = text;
  }
  return node;
}

function roleText(roles) {
  const state = roles.includes('head_of_state');
  const government = roles.includes('head_of_government');
  if (state && government) {
    return 'Head of state & government';
  }
  return state ? 'Head of state' : 'Head of government';
}

/**
 * Rows are [label, value, url?, filter?]. A linked row (e.g. a news headline) stacks the link over its value.
 * A filter row (a currency or language) is a button that shows that choice on its layer: filter is
 * { title, onClick, shown }, shown when the map already shows it.
 */
function table(rows) {
  const t = el('table');
  for (const [label, value, url, filter] of rows) {
    const tr = t.insertRow();
    if (url) {
      const cell = tr.insertCell();
      cell.colSpan = 2;
      const a = el('a', null, label);
      a.href = url;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      cell.append(a, el('div', 'row-meta', value));
    }
    else if (filter) {
      const cell = tr.insertCell();
      cell.append(pickButton(filter.title, filter.onClick, el('span', 'filter-label', label)));
      if (filter.shown) {
        const tag = el('span', 'on-map', 'Shown');
        tag.title = 'The map shows this now';
        cell.append(tag);
      }
      tr.insertCell().textContent = value;
    }
    else {
      tr.insertCell().textContent = label;
      const cell = tr.insertCell();
      if (value instanceof Node) {
        cell.append(value); // e.g. a leader's name with their party
      }
      else {
        cell.textContent = value;
      }
    }
  }
  return t;
}

/** "Donald Trump (Republican Party)", the party smaller and muted. Monarchs and others with no party: the name alone. */
function leaderName(leader) {
  if (!leader.party) {
    return leader.name;
  }
  const party = el('span', 'leader-party', `(${leader.party})`);
  party.title = 'Party (Wikidata)';
  const name = el('span', null, leader.name);
  name.append(' ', party);
  return name;
}

/** "constitutional federal republic" -> a line under the Leaders heading; the Factbook's whole text on hover. */
function governmentLine(government) {
  const line = el('p', 'leader-government', government.type.charAt(0).toUpperCase() + government.type.slice(1));
  line.title = `Form of government, from the CIA World Factbook's final edition (2026)${government.full ? `: ${government.full}` : ''}`;
  return line;
}

/** "1956-10-23" -> "23 Oct 1956"; a 1 January date reads as the year alone when that's all it means. */
function dateText(iso) {
  if (!iso) {
    return '';
  }
  const [y, m, d] = iso.split('-').map(Number);
  if (m === 1 && d === 1) {
    return String(y);
  }
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
}

/** A flag image that quietly disappears if it can't be loaded. */
function flagImage(id, name, className) {
  const img = el('img', className);
  img.src = flagUrl(id);
  img.alt = `Flag of ${name}`;
  img.loading = 'lazy';
  img.decoding = 'async';
  img.addEventListener('error', () => img.remove());
  return img;
}

/** A button that selects something on the map; its look stays that of the text and flag inside it. */
function pickButton(title, onPick, ...children) {
  const button = el('button', 'pick');
  button.type = 'button';
  button.title = title;
  button.append(...children);
  button.addEventListener('click', onPick);
  return button;
}

/**
 * A section heading; when the section's layer is switched on, a light highlight and an "On the map" tag tie
 * it to what's drawn.
 */
function sectionHead(section, title, on, onToggle = null) {
  section.classList.toggle('on', on);
  const h3 = el('h3');
  if (onToggle) {
    // the heading itself switches its layer on or off (Relations: of this country)
    const button = el('button', 'section-toggle', title);
    button.type = 'button';
    button.title = on ? `Hide ${title} on the map` : `Show ${title} on the map`;
    button.setAttribute('aria-pressed', String(on));
    button.addEventListener('click', onToggle);
    h3.append(button);
  }
  else {
    h3.textContent = title;
  }
  if (on) {
    const tag = el('span', 'on-map', 'On the map');
    tag.title = 'This layer is switched on, so the map shows the same data';
    h3.append(tag);
  }
  section.append(h3);
}

/**
 * "Time zone UTC+01:00", or for a country across several, "Time zones UTC−10:00 to UTC−05:00 · 6 zones".
 * Highlighted while the Time zones switch is on, like a layer's section. The time there sits in the card's
 * header (headerClock).
 */
function zoneLine(zone, label = zone.count > 1 ? 'Time zones' : 'Time zone') {
  const line = el('p', 'country-capital country-tz');
  line.classList.toggle('on', Boolean(zone.on));
  line.append(el('span', 'capital-label', label), document.createTextNode(zone.text));
  if (zone.on) {
    line.append(el('span', 'on-map', 'On the map'));
  }
  return line;
}

/**
 * The local time, just the clock ("09:32 AM") in cyan at the right of the card's header, to glance at and
 * move on; hovering says what it is. Only for a place in a single zone (a city, an airport, a one-zone
 * country). Standard time: daylight saving isn't applied (D13).
 */
function headerClock(zone, where) {
  const clock = el('span', 'card-clock', zone.clock);
  clock.title = `Local time in ${where} (standard time; daylight saving isn't applied)`;
  return clock;
}

/** The layer whose section is always listed last: the news, so the card reads static facts first. */
const NEWS_LAYER = 'news-impact';
/** The layer whose "Travel info" section follows the news. */
const TRAVEL_LAYER = 'travel-advisories';
/** The layer whose card rows (a country's airports) each open an airport's card. */
const AIRPORTS_LAYER = 'airports';
/** Layers whose card heading switches the layer on or off. */
const HEADING_TOGGLES = new Set(['relations']);

/**
 * Travel info's "Traffic lane": two arrows, the lane traffic keeps to in bold, at that side. Driving on the
 * right reads "↓ ↑" (oncoming traffic on the left), driving on the left "↑ ↓".
 */
function trafficLanes(side) {
  if (side !== 'left' && side !== 'right') {
    return side;
  }
  const lanes = el('span', 'traffic-lanes');
  lanes.title = `Traffic drives on the ${side}`;
  lanes.setAttribute('aria-label', lanes.title);
  const own = el('b', 'lane-own', '↑');
  const oncoming = el('span', 'lane-oncoming', '↓');
  lanes.append(...(side === 'right' ? [oncoming, own] : [own, oncoming]));
  return lanes;
}

/** "12,079 ft (3,682 m)" */
function feetAndMetres(ft) {
  return `${ft.toLocaleString()} ft (${Math.round(ft * 0.3048).toLocaleString()} m)`;
}

/** "06:51 UTC · 25 min ago" for an ISO time. */
function reportedAt(iso) {
  const at = new Date(iso);
  if (Number.isNaN(at.getTime())) {
    return '';
  }
  const minutes = Math.round((Date.now() - at.getTime()) / 60000);
  const utc = at.toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'UTC' });
  const ago = minutes < 1 ? 'just now' : minutes < 120 ? `${minutes} min ago` : `${Math.round(minutes / 60)} h ago`;
  return `${utc} UTC · ${ago}`;
}

/**
 * Sections in reading order: the layers switched on (in the layer panel's order), then the others, and the
 * news last.
 */
function ordered(sections, activeLayers) {
  const rank = (s) => {
    if (s.layerId === NEWS_LAYER) {
      return 1e6;
    }
    if (s.layerId === TRAVEL_LAYER) {
      return 1e6 + 1; // "Travel info" comes after the news
    }
    const i = activeLayers.indexOf(s.layerId);
    return i >= 0 ? i : 1000;
  };
  return [...sections].sort((a, b) => rank(a) - rank(b));
}

// ------------------------------------------------------------------ trips (dated flights)

/** AeroDataBox's status words, said plainly; null where there's nothing to say. */
const STATUS_WORDS = {
  Expected: 'Scheduled', CheckIn: 'Check-in open', Boarding: 'Boarding', GateClosed: 'Gate closed', Departed: 'Departed',
  EnRoute: 'In the air', Delayed: 'Delayed', Approaching: 'Landing soon', Arrived: 'Landed', Canceled: 'Cancelled',
  Diverted: 'Diverted', CanceledUncertain: 'May be cancelled',
};

/** "BA 286" from a leg (or flight card) and its airline's code. */
function flightName(leg) {
  const iata = leg.airline?.iata;
  return iata && leg.number.startsWith(iata) ? `${iata} ${leg.number.slice(iata.length)}` : leg.number;
}

function textButton(text, onClick) {
  const button = el('button', 'text-button', text);
  button.type = 'button';
  button.addEventListener('click', onClick);
  return button;
}

/** "2 h 05 min" */
function durationText(minutes) {
  const h = Math.floor(Math.abs(minutes) / 60);
  const m = Math.abs(minutes) % 60;
  return h ? `${h} h ${String(m).padStart(2, '0')} min` : `${m} min`;
}

/** "11:05", or "11:05 Fri 13 Mar" when it's not on the leg's own date. */
function clockText(moment, legDate) {
  const [date, time] = moment.local.split('T');
  return date === legDate ? time : `${time} ${longDate(date, { year: false })}`;
}

/** The lines about one end's times: scheduled (or typed), expected when it differs, and actual once it happened. */
function timeLines(stop, legDate, departing) {
  const lines = [];
  if (stop.scheduled) {
    const line = el('span', 'flight-time', `${departing ? 'Departs' : 'Arrives'} ${clockText(stop.scheduled, legDate)}`);
    if (stop.scheduled.source === 'booking') {
      line.append(el('span', 'trip-typed', ' (your booking)'));
    }
    lines.push(line);
  }
  if (stop.expected && (!stop.scheduled || stop.expected.utc !== stop.scheduled.utc)) {
    const late = stop.scheduled ? Math.round((Date.parse(stop.expected.utc) - Date.parse(stop.scheduled.utc)) / 60000) : 0;
    const change = !stop.scheduled || late === 0 ? '' : late > 0 ? ` (${durationText(late)} late)` : ` (${durationText(-late)} early)`;
    lines.push(el('span', late >= 15 ? 'flight-delay' : 'flight-time', `Expected ${clockText(stop.expected, legDate)}${change}`));
  }
  if (stop.actual) {
    lines.push(el('span', 'flight-time', `${departing ? 'Took off' : 'Landed'} ${clockText(stop.actual, legDate)}`));
  }
  // AeroDataBox's forecast from how the flight usually runs: a guess, so shown apart and muted
  else if (stop.predicted && !stop.expected && stop.scheduled) {
    const late = Math.round((Date.parse(stop.predicted.utc) - Date.parse(stop.scheduled.utc)) / 60000);
    const verb = departing ? 'leaves' : 'lands';
    const text = Math.abs(late) < 5 ? `Usually ${verb} on time`
      : `Usually ${verb} about ${clockText(stop.predicted, legDate)} (${durationText(Math.abs(late))} ${late > 0 ? 'late' : 'early'})`;
    const line = el('span', 'flight-time trip-forecast', text);
    line.title = "AeroDataBox's forecast from how this flight has run before";
    lines.push(line);
  }
  return lines;
}

/** "Terminal 5 · Gate B42 · Check-in 501-520" or "Terminal 3 · Gate 12 · Belt 7". */
function placesLine(stop) {
  const bits = [
    stop.terminal && `Terminal ${stop.terminal}`,
    stop.gate && `Gate ${stop.gate}`,
    stop.checkInDesk && `Check-in ${stop.checkInDesk}`,
    stop.baggageBelt && `Belt ${stop.baggageBelt}`,
  ].filter(Boolean);
  return bits.length ? el('span', 'trip-gates', bits.join(' · ')) : null;
}

/** The airborne plane's altitude, speed, heading and progress, as rows for table(). */
function liveRows(p, live, distanceKm) {
  return [
    ['Altitude', p.altitudeFt !== null ? `${p.altitudeFt.toLocaleString()} ft (${Math.round(p.altitudeFt * 0.3048).toLocaleString()} m)` : null],
    ['Speed', p.speedKt ? `${Math.round(p.speedKt)} kt (${Math.round(p.speedKt * 1.852).toLocaleString()} km/h) over the ground` : null],
    ['Heading', typeof p.track === 'number' ? `${Math.round(p.track)}°` : null],
    ['Climbing', p.verticalRateFpm && Math.abs(p.verticalRateFpm) > 300 ? `${p.verticalRateFpm > 0 ? 'Climbing' : 'Descending'} ${Math.abs(p.verticalRateFpm).toLocaleString()} ft/min` : null],
    ['Progress', typeof live.progress === 'number' && distanceKm
      ? `${Math.round(live.progress * 100)}% · ${Math.round(live.flownKm).toLocaleString()} km flown, ${Math.round(distanceKm - live.flownKm).toLocaleString()} km to go`
      : null],
  ].filter(([, v]) => v);
}

/** "12 min ago", "3 h ago" */
function agoText(iso) {
  const minutes = Math.max(0, Math.round((Date.now() - Date.parse(iso)) / 60000));
  return minutes < 60 ? `${minutes} min ago` : minutes < 48 * 60 ? `${Math.round(minutes / 60)} h ago` : `${Math.round(minutes / 1440)} days ago`;
}

/** One flight of a trip: its two ends side by side, then its facts, live position, notes and an edit form. */
function legSection(leg, { single, requests, onChange, pickAirport, refreshSeconds }) {
  const section = el('section', 'country-section trip-leg');
  const head = el('h3', null, single ? longDate(leg.date) : `${flightName(leg)} · ${longDate(leg.date, { year: false })}`);
  const status = STATUS_WORDS[leg.status];
  if (status) {
    const bad = ['Delayed', 'Canceled', 'Diverted', 'CanceledUncertain'].includes(leg.status);
    head.append(el('span', `trip-status${bad ? ' bad' : ''}`, status));
  }
  section.append(head);
  if (!single && leg.airline?.name) {
    section.append(el('p', 'trip-airline', leg.airline.name));
  }
  const route = el('div', 'flight-route');
  for (const [stop, role, departing] of [[leg.from, 'From', true], [leg.to, 'To', false]]) {
    const box = el('div', 'flight-end');
    box.append(el('span', 'capital-label', role));
    if (!stop) {
      box.append(el('span', 'country-note', 'Unknown'));
      route.append(box);
      continue;
    }
    const code = el('strong', 'flight-code', stop.place.iata || stop.place.icao);
    box.append(stop.airport && pickAirport ? pickButton(`Show ${stop.place.name}`, () => pickAirport(stop.airport.icao), code) : code);
    box.append(el('span', 'flight-airport', [stop.place.name, stop.place.city].filter(Boolean).join(' · ')));
    box.append(...timeLines(stop, leg.date, departing));
    const where = placesLine(stop);
    if (where) {
      box.append(where);
    }
    if (stop.weather) {
      const w = stop.weather;
      box.append(el('span', 'flight-weather', [w.category, w.temperature?.split(',')[0], w.conditions].filter(Boolean).join(' · ')));
    }
    stop.status?.notices?.forEach((n) => box.append(el('span', 'flight-delay', n)));
    route.append(box);
  }
  section.append(route);

  const facts = [
    ['Flight time', typeof leg.minutes === 'number' ? durationText(leg.minutes) : null],
    ['Distance', leg.distanceKm ? `${Math.round(leg.distanceKm).toLocaleString()} km (${Math.round(leg.distanceKm / 1.609).toLocaleString()} mi)` : null],
    ['Time zones', typeof leg.zoneChange === 'number'
      ? (leg.zoneChange === 0 ? 'No change' : `${leg.zoneChange > 0 ? '+' : '−'}${durationText(leg.zoneChange).replace(' 00 min', '')} at arrival`) : null],
    ['Aircraft', [leg.aircraft, leg.registration].filter(Boolean).join(' · ') || null],
  ].filter(([, v]) => v);
  if (facts.length) {
    section.append(table(facts));
  }
  const p = leg.live?.position;
  if (p && !p.onGround) {
    section.append(el('p', 'trip-live', 'In the air now'), table(liveRows(p, leg.live, leg.distanceKm)),
      el('p', 'source', `Position heard ${Math.round(p.seenSeconds)} s ago · updates every ${refreshSeconds} s`));
  }
  else if (p?.onGround) {
    section.append(el('p', 'trip-live', 'The plane is broadcasting from the ground.'));
  }
  leg.notes.forEach((n) => section.append(el('p', 'country-note', n)));
  if (leg.scheduleAsOf) {
    section.append(el('p', 'source', `Schedule checked ${agoText(leg.scheduleAsOf)}`));
  }

  // what the visitor can type from their booking: times and airports only where there's no schedule
  const request = requests[leg.request];
  const edit = el('form', 'trip-edit');
  edit.hidden = true;
  const fields = [];
  const field = (label, key, { type = 'text', pattern, size = 6, value } = {}) => {
    const wrap = el('label', 'trip-field', label);
    const input = el('input');
    input.type = type;
    input.size = size;
    if (pattern) {
      input.pattern = pattern;
    }
    input.value = value ?? request[key] ?? '';
    wrap.append(input);
    fields.push([key, input, type]);
    return wrap;
  };
  const time = (hhmm) => (hhmm ? `${hhmm.slice(0, -2).padStart(2, '0')}:${hhmm.slice(-2)}` : '');
  if (leg.source !== 'schedule') {
    edit.append(field('From', 'from', { pattern: '[A-Za-z0-9]{3,4}', size: 4 }), field('To', 'to', { pattern: '[A-Za-z0-9]{3,4}', size: 4 }),
      field('Departs', 'departs', { type: 'time', value: time(request.departs) }), field('Arrives', 'arrives', { type: 'time', value: time(request.arrives) }));
  }
  edit.append(field('Dep. terminal', 'departureTerminal', { pattern: '[A-Za-z0-9\\-]{1,8}', size: 3 }),
    field('Dep. gate', 'departureGate', { pattern: '[A-Za-z0-9\\-]{1,8}', size: 4 }),
    field('Arr. terminal', 'arrivalTerminal', { pattern: '[A-Za-z0-9\\-]{1,8}', size: 3 }),
    field('Arr. gate', 'arrivalGate', { pattern: '[A-Za-z0-9\\-]{1,8}', size: 4 }));
  const save = el('button', 'text-button', 'Save');
  save.type = 'submit';
  edit.append(save, textButton('Cancel', () => {
    edit.hidden = true;
  }));
  edit.addEventListener('submit', (event) => {
    event.preventDefault();
    const changed = { ...request };
    for (const [key, input, type] of fields) {
      const v = input.value.trim();
      changed[key] = type === 'time' ? v.replace(':', '') : key === 'from' || key === 'to' ? v.toUpperCase() : v;
    }
    edit.hidden = true;
    onChange(requests.map((r, i) => (i === leg.request ? changed : r)));
  });
  const actions = el('p', 'trip-actions');
  actions.append(textButton(leg.source === 'schedule' ? 'Type gates' : 'Type times & gates', () => {
    edit.hidden = !edit.hidden;
    edit.querySelector('input')?.focus();
  }));
  actions.append(textButton(requests.length > 1 ? 'Remove this flight' : 'Remove', () => onChange(requests.filter((_, i) => i !== leg.request))));
  section.append(actions, edit);
  return section;
}

/** Between two legs: the time to connect, how comfortable that is, and the walk between gates (filled in later). */
function connectionBox(c, index) {
  const level = c.level.replace(/\s+/g, '-');
  const box = el('div', `trip-connection level-${level}`);
  const where = c.airport ? ` at ${c.airport}` : '';
  box.append(el('strong', null, typeof c.minutes === 'number' && c.minutes >= 0 ? `${durationText(c.minutes)} to connect${where}` : `Connection${where}`));
  box.append(el('span', 'trip-advice', c.advice));
  const walk = el('span', 'trip-walk');
  walk.dataset.walk = String(index);
  if (c.level !== 'change airports') {
    walk.textContent = c.arrivalGate && c.departureGate
      ? `Walk from gate ${c.arrivalGate} to gate ${c.departureGate}: working it out…`
      : 'With both gates (arrival and next departure), the walk between them is worked out too.';
  }
  box.append(walk);
  return box;
}

/** "Add a flight": a number and a date, joined to the trip (the next day's connection, say). */
function addFlightForm(requests, onChange) {
  const form = el('form', 'trip-add');
  form.append(el('span', 'capital-label', 'Add a flight'));
  const number = el('input');
  number.placeholder = 'BA117';
  number.size = 7;
  number.required = true;
  number.setAttribute('aria-label', 'Flight number');
  const date = el('input');
  date.type = 'date';
  date.required = true;
  date.value = requests.at(-1)?.date || today();
  date.setAttribute('aria-label', 'Date it departs');
  const add = el('button', 'text-button', 'Add');
  add.type = 'submit';
  const problem = el('span', 'country-note');
  form.append(number, date, add, problem);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const n = number.value.replace(/[\s-]/g, '').toUpperCase();
    if (!/^[A-Z0-9]{2,3}\d{1,4}[A-Z]{0,2}$/.test(n)) {
      problem.textContent = 'A flight number is like BA117.';
      return;
    }
    if (requests.length >= 8) {
      problem.textContent = 'A trip has at most 8 flights.';
      return;
    }
    onChange([...requests, { number: n, date: date.value }]);
  });
  return form;
}

export function createCountryPanel(root, {
  onClose, onPickCountry, onPickPlace, filterFor = () => null, onFilter, onPickAirport, onSources = () => {},
  onExpand = () => {}, onShowList = () => {}, onToggleLayer = null,
}) {
  let shownCode = null;
  /**
   * The sources of the card being drawn. They're listed in the credits box by the title (main.js), not on the
   * card itself (the user's call, 2026-12-01); notes about timing ("reported 10 min ago") stay on the card.
   */
  let cited = [];
  const cite = (...sources) => sources.filter(Boolean).forEach((s) => cited.includes(s) || cited.push(s));
  const begin = () => {
    cited = [];
  };
  const done = () => onSources([...cited]);

  /**
   * A section's rows for table(): a row whose id is one of its layer's choices (a currency code in
   * Currencies, a language code in Languages) becomes a filter for the map. No per-layer code: any layer
   * whose rows carry ids that are also its option's choices gets the same.
   */
  function rowsOf(section) {
    return section.rows.map((r) => {
      if (section.layerId === AIRPORTS_LAYER && r.id && onPickAirport) {
        // an airport row opens that airport's card
        return [r.label, r.value, null, { title: `Show ${r.label}`, onClick: () => onPickAirport(r.id), shown: false }];
      }
      if (section.layerId === TRAVEL_LAYER && r.id === 'traffic') {
        return [r.label, trafficLanes(r.value)];
      }
      const filter = r.url ? null : filterFor(section.layerId, r.id);
      return [r.label, r.value, r.url, filter && {
        title: `Show ${r.label} on the map (${filter.descriptor.title})`,
        onClick: () => onFilter(filter, r.id),
        shown: filter.shown,
      }];
    });
  }

  /**
   * The picked place and the regions it sits in, largest first, each with its flag; a level that is a place
   * on the map can be clicked to select it:
   *   [flag] Canary Islands · autonomous community of Spain
   *   [flag] 📍 Las Palmas · province
   */
  function placeChain(chain) {
    const list = el('ul', 'place-chain');
    for (const level of chain) {
      const item = el('li', level.picked ? 'picked' : null);
      const flag = level.id ? flagImage(level.id, level.name, 'flag') : el('span', 'flag flag-none');
      const text = el('span');
      if (level.picked) {
        text.append(document.createTextNode('📍 '));
      }
      text.append(el('strong', null, level.name), document.createTextNode(level.kind ? ` · ${level.kind}` : ''));
      if (level.place && !level.picked) {
        item.append(pickButton(`Show ${level.name}`, () => onPickPlace(level.place), flag, text));
      }
      else {
        item.append(flag, text);
      }
      list.append(item);
    }
    return list;
  }

  /**
   * A picked state's disputed border, e.g. "Disputed border. Part of Ladakh's border is disputed, with Aksai Chin,
   * Xinjiang and Xizang (China)." Its left edge is dashed, like the border on the globe.
   * @param dispute { with: [{ code, name, country }] } (no code: a whole country), from data/disputed-borders.json
   */
  function disputeNote(placeName, dispute) {
    const list = new Intl.ListFormat('en', { type: 'conjunction' });
    const byCountry = new Map(); // country -> its regions named (none: the country itself)
    for (const other of dispute.with) {
      if (!byCountry.has(other.country)) {
        byCountry.set(other.country, []);
      }
      if (other.code) {
        byCountry.get(other.country).push(other.name);
      }
    }
    const parties = [...byCountry].map(([country, regions]) => (regions.length ? `${list.format(regions)} (${country})` : country));
    const whose = placeName.endsWith('s') ? `${placeName}'` : `${placeName}'s`;
    const note = el('p', 'country-note dispute-note');
    note.append(el('strong', null, 'Disputed border. '), document.createTextNode(
      `Part of ${whose} border is disputed${parties.length ? `, with ${list.format(parties)}` : ''}.`
      + ' On the globe, disputed borders are dashed.'));
    note.title = 'OpenStreetMap (via Overture Maps) marks these border lines as disputed: the countries either side '
      + "don't agree where it runs, or whether it's a border at all.";
    return note;
  }

  /** "Capital: [flag] Paris", each capital clickable to select it. */
  function capitalLine(capitals) {
    const line = el('p', 'country-capital');
    line.append(el('span', 'capital-label', capitals.length > 1 ? 'Capitals' : 'Capital'));
    for (const { place, flag } of capitals) {
      const name = el('strong', null, place.name);
      const parts = flag ? [flagImage(flag, place.name, 'flag'), name] : [name];
      line.append(pickButton(`Show ${place.name}`, () => onPickPlace(place), ...parts));
    }
    return line;
  }

  /** @param compare { title, onClick } for the "Compare size" button (main.js), or null */
  function head(info, flags, picked, clock = null, compare = null) {
    const wrap = el('div');
    const top = el('div', 'country-head');
    if (flags?.country) {
      const flag = flagImage(flags.country, info.name || info.code, 'flag flag-country');
      // with a place picked inside the country, the country's flag goes back to the whole country
      top.append(picked ? pickButton(`Show all of ${info.name || info.code}`, onPickCountry, flag) : flag);
    }
    top.append(el('h2', null, info.name || info.code));
    top.append(...headButtons('Close country details', 'Close (or right-click the map; long-press on a touch screen)'));
    const meta = el('p', 'country-meta');
    if (info.iso) {
      meta.append(el('span', 'badge', info.iso));
    }
    if (info.wikidata) {
      const link = el('a', null, 'Wikipedia ↗');
      // Wikidata redirects to the English Wikipedia article for this country
      link.href = `https://www.wikidata.org/wiki/Special:GoToLinkedPage/enwiki/${encodeURIComponent(info.wikidata)}`;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      meta.append(link);
    }
    if (compare) {
      // a bright copy of the country (or the picked state) to drag over the map: its true size anywhere
      const button = el('button', 'compare-button', '⇄ Compare size');
      button.type = 'button';
      button.title = compare.title;
      button.addEventListener('click', compare.onClick);
      meta.append(button);
    }
    if (clock) {
      meta.append(clock);
    }
    wrap.append(top, meta);
    return wrap;
  }

  /**
   * On a phone the card folds down to its title row, to see more of the map while clicking around. It stays
   * folded as the selection changes, until it's unfolded (with its button, or by tapping the title).
   * It and the Layers panel are never both open on a phone (main.js): opening Layers folds the card for the
   * time being ('auto': it comes back when Layers closes), and unfolding the card closes Layers (onExpand).
   */
  let minimised = false; // false, 'user' (folded by the visitor: it stays) or 'auto' (making way for Layers)
  function labelFold(button) {
    button.textContent = minimised ? '+' : '–';
    button.title = minimised ? 'Expand' : 'Minimise';
    button.setAttribute('aria-label', minimised ? 'Expand the card' : 'Minimise the card');
    button.setAttribute('aria-expanded', String(!minimised));
  }
  function setMinimised(how) {
    minimised = how;
    root.classList.toggle('minimised', Boolean(how));
    root.querySelectorAll('.card-minimise').forEach(labelFold);
  }
  function expand() {
    setMinimised(false);
    onExpand();
  }
  root.addEventListener('click', (event) => {
    if (minimised && event.target.closest('.country-head h2')) {
      expand();
    }
  });

  /** The card's minimise (phones only, map.css) and close buttons, at the end of its title row. */
  function headButtons(closeLabel, closeTitle = null) {
    const fold = el('button', 'icon-button card-minimise');
    fold.type = 'button';
    labelFold(fold);
    fold.addEventListener('click', () => (minimised ? expand() : setMinimised('user')));
    const close = el('button', 'icon-button', '×');
    close.type = 'button';
    close.setAttribute('aria-label', closeLabel);
    if (closeTitle) {
      close.title = closeTitle;
    }
    close.addEventListener('click', onClose);
    return [fold, close];
  }

  /** Shows the panel for a new card: every card starts its list of sources afresh. */
  function open() {
    root.hidden = false;
    root.classList.toggle('minimised', Boolean(minimised));
    begin();
  }

  return {
    get code() {
      return shownCode;
    },

    showLoading(info) {
      open();
      if (shownCode === info.code) {
        root.style.opacity = '0.6'; // keep the current content while it refreshes
        return;
      }
      shownCode = info.code;
      root.style.opacity = '1';
      root.replaceChildren(head(info), el('p', 'country-note', 'Loading…'));
      done();
    },

    /**
     * @param flags { country, chain } from flags.js; today's flags, so left out when viewing the past
     * @param capitals [{ place, flag }] the country's capital cities, from the search index
     * @param activeLayers ids of the layers switched on, in panel order: their sections come first
     * @param newsFocus the picked place's name when the news is narrowed to stories that mention it
     */
    /**
     * @param timeZone { text, count, on } the zones the country spans; placeTimeZone the same for the picked place
     * @param scrollTo a layer id: the card opens scrolled to that layer's section
     */
    show(info, detail, {
      atLabel, place = null, flags = null, capitals = [], activeLayers = [], newsFocus = null, historicalBorders = false,
      timeZone = null, placeTimeZone = null, compare = null, disputed = null, scrollTo = null,
    }) {
      open();
      shownCode = info.code;
      root.style.opacity = '1';
      const presentFlags = atLabel ? null : flags;
      const countryName = info.name || detail?.name || info.code;
      if (presentFlags?.country || presentFlags?.chain?.some((level) => level.id)) {
        cite('Flags: Wikimedia Commons, via Wikidata');
      }
      if (timeZone || placeTimeZone) {
        cite('Time zones: Natural Earth (public domain)');
      }
      // the time at the picked place, or in the country when it has one zone
      const clockZone = placeTimeZone?.clock ? placeTimeZone : timeZone?.clock ? timeZone : null;
      const clock = clockZone && !atLabel ? headerClock(clockZone, placeTimeZone?.clock ? place.name : countryName) : null;
      const parts = [head({ ...info, name: countryName }, presentFlags, Boolean(place), clock, compare)];

      if (capitals.length && !atLabel) {
        parts.push(capitalLine(capitals)); // today's capital, so left out when viewing the past
      }
      if (timeZone && !place) {
        parts.push(zoneLine(timeZone));
      }
      if (presentFlags?.chain.length) {
        // what was clicked or searched for inside this country, with the regions it sits in
        parts.push(placeChain(presentFlags.chain));
      }
      else if (place) {
        // e.g. "📍 Texas · state"
        const where = el('p', 'country-place');
        const name = el('strong', null, place.name);
        where.append(document.createTextNode('📍 '), name, document.createTextNode(` · ${place.kind}`));
        parts.push(where);
      }
      if (place && disputed && !atLabel) {
        // today's borders, so left out when viewing the past
        parts.push(disputeNote(place.name, disputed));
        cite('Disputed borders: © OpenStreetMap contributors, Overture Maps (ODbL)');
      }
      if (place && placeTimeZone) {
        parts.push(zoneLine(placeTimeZone, `${placeTimeZone.count > 1 ? 'Time zones' : 'Time zone'} in ${place.name}`));
      }
      if (place && timeZone && timeZone.count > 1) {
        parts.push(zoneLine(timeZone, `Time zones in ${countryName}`)); // the country's spread, for comparison
      }

      if (atLabel) {
        parts.push(el('p', 'country-note',
          `Viewing ${atLabel}. Present-day details such as leaders, flags and languages are hidden. `
          + (historicalBorders
            ? `The map shows the borders of 1 January ${atLabel}; this card is about today's ${info.name || detail?.name || 'country'}.`
            : "Borders shown are today's.")));
      }
      if (!info.iso) {
        parts.push(el('p', 'country-note', 'This area has no ISO country code, so no layer data is linked to it.'));
      }
      if (detail?.leaders?.length || detail?.government) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Leaders'));
        if (detail.government) {
          section.append(governmentLine(detail.government));
          cite('Government type: CIA World Factbook, final edition 2026 (public domain)');
        }
        if (detail.leaders?.length) {
          section.append(table(detail.leaders.map((l) => [roleText(l.roles), leaderName(l)])));
          cite('Leaders and parties: Wikidata (CC0)');
        }
        parts.push(section);
      }
      for (const s of ordered(detail?.sections || [], activeLayers)) {
        const section = el('section', 'country-section');
        section.dataset.layer = s.layerId;
        if (s.layerId === NEWS_LAYER) {
          section.classList.add('country-news');
        }
        sectionHead(section, s.title, activeLayers.includes(s.layerId),
          HEADING_TOGGLES.has(s.layerId) && onToggleLayer ? () => onToggleLayer(s.layerId) : null);
        section.append(table(rowsOf(s)));
        if (s.layerId === NEWS_LAYER && newsFocus) {
          // narrowed to the picked place: one click widens it back to the whole country
          const widen = el('button', 'text-button news-widen', `Show all news for ${countryName}`);
          widen.type = 'button';
          widen.addEventListener('click', onPickCountry);
          section.append(widen);
        }
        else if (s.more > 0) {
          // the card keeps to the newest few: the rest are in the layer's own list, narrowed to this country
          const n = s.more.toLocaleString('en');
          const rest = el('button', 'text-button news-widen',
            s.more === 1 ? 'See the other story in the News impact list' : `See the other ${n} stories in the News impact list`);
          rest.type = 'button';
          rest.addEventListener('click', () => onShowList(s.layerId));
          section.append(rest);
        }
        cite(s.source && `${s.title}: ${s.source}`);
        parts.push(section);
      }
      root.replaceChildren(...parts);
      // e.g. a story picked from News impact's list: straight to the country's other news
      const target = scrollTo && root.querySelector(`[data-layer="${scrollTo}"]`);
      root.scrollTop = target ? target.offsetTop - 8 : 0;
      done();
    },

    /**
     * The card for a state as it was in a past year (the timeline shows its borders), e.g. the Soviet Union in
     * 1956: what it was, that year's notable events involving it, and which of today's countries hold its land.
     *
     * @param past { key, title, from, to, capital, year, summary: { extract, url, description } | null,
     *        summaryIsToday: name of today's country when the summary is about it rather than the past state }
     * @param events [{ qid, name, kind, start, end, ongoing }] notable events of that year
     * @param area [{ code, name, share }] today's countries on its land, biggest first
     * @param today { info, detail } today's country when it is essentially the same country (France in 1956)
     * @param onPickToday (code) => select one of today's countries
     */
    showPast(past, { events = [], area = [], today = null, place = null, onPickToday, activeLayers = [], timeZone = null }) {
      open();
      shownCode = `past:${past.key}`;
      root.style.opacity = '1';
      const parts = [];

      const top = el('div', 'country-head');
      top.append(el('h2', null, past.title));
      top.append(...headButtons('Close details'));
      const meta = el('p', 'country-meta');
      meta.append(el('span', 'badge', `${past.year}`));
      if (past.summary?.url) {
        const link = el('a', null, 'Wikipedia ↗');
        link.href = past.summary.url;
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        meta.append(link);
      }
      parts.push(top, meta);

      if (place) {
        const where = el('p', 'country-place');
        where.append(document.createTextNode('📍 '), el('strong', null, place.name), document.createTextNode(` · ${place.kind}`));
        parts.push(where);
      }

      const facts = el('p', 'country-capital');
      facts.append(el('span', 'capital-label', 'Borders'), document.createTextNode(`${dateText(past.from)} – ${dateText(past.to)}`));
      if (past.capital) {
        facts.append(el('span', 'capital-label', 'Capital'), document.createTextNode(past.capital));
      }
      parts.push(facts);
      if (timeZone) {
        parts.push(zoneLine(timeZone));
      }

      if (past.summary?.extract) {
        // the first few sentences: the Wikipedia link above has the rest
        const sentences = past.summary.extract.match(/[^.!?]+[.!?]+(\s|$)/g) || [past.summary.extract];
        let text = '';
        for (const sentence of sentences) {
          if (text && text.length + sentence.length > 420) {
            break;
          }
          text += sentence;
        }
        const blurb = el('p', 'past-blurb', text.trim());
        parts.push(blurb);
        if (past.summaryIsToday) {
          parts.push(el('p', 'source', `About today's ${past.summaryIsToday}; Wikipedia has no separate article for this period.`));
        }
      }

      const happened = el('section', 'country-section');
      happened.append(el('h3', null, `Notable events in ${past.year}`));
      if (events.length) {
        happened.append(table(events.map((e) => [
          e.name,
          `${e.kind} · ${e.ongoing ? `ongoing since ${dateText(e.start)}` : dateText(e.start)}${e.end && !e.ongoing && e.end !== e.start ? ` – ${dateText(e.end)}` : ''}`,
          `https://www.wikidata.org/wiki/Special:GoToLinkedPage/enwiki/${encodeURIComponent(e.qid)}`,
        ])));
      }
      else {
        happened.append(el('p', 'country-note', `No notable wars, revolutions, coups, annexations, independence or new constitutions recorded for ${past.year}.`));
      }
      cite('Notable events: Wikidata (CC0), events with articles in 10 or more Wikipedias');
      parts.push(happened);

      if (area.length) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Today this land is'));
        const list = el('ul', 'place-chain');
        for (const part of area) {
          const item = el('li');
          const text = el('span');
          text.append(el('strong', null, part.name), document.createTextNode(` · ${Math.round(part.share * 100)}% of it`));
          item.append(pickButton(`Show today's ${part.name}`, () => onPickToday(part.code), text));
          list.append(item);
        }
        section.append(list);
        parts.push(section);
      }

      if (today?.detail?.sections?.length) {
        // the same country as today's: its data for that year (population, currency...)
        for (const s of today.detail.sections) {
          const section = el('section', 'country-section');
          sectionHead(section, `${s.title} (today's ${today.info.name})`, activeLayers.includes(s.layerId));
          section.append(table(rowsOf(s)));
          cite(s.source && `${s.title}: ${s.source}`);
          parts.push(section);
        }
      }
      cite('Borders of the year: CShapes 2.0 (ETH Zürich, CC BY-NC-SA 4.0)', 'Introduction: Wikipedia (CC BY-SA)');
      root.replaceChildren(...parts);
      root.scrollTop = 0;
      done();
    },

    /**
     * An airport's card (GET /api/airports/{code}): codes, country and city, local time, elevation, the FAA's
     * delays for US airports, the weather now and forecast, and the runways.
     *
     * @param card { airport, weather, status } from the server
     * @param country { code, name, wikidata } of the country it's in, or null
     */
    showAirport(card, { timeZone = null, country = null, onPickCountry: pickCountry } = {}) {
      open();
      const a = card.airport;
      shownCode = `airport:${a.icao}`;
      root.style.opacity = '1';
      const parts = [];

      const top = el('div', 'country-head');
      top.append(el('h2', null, `✈ ${a.name}`));
      top.append(...headButtons('Close details'));
      const meta = el('p', 'country-meta');
      meta.append(el('span', 'badge', a.iata));
      const icao = el('span', 'badge', a.icao);
      icao.title = 'ICAO code, used by pilots and air traffic control';
      meta.append(icao);
      for (const [text, url] of [['Wikipedia ↗', a.wikipedia], ['OurAirports ↗', `https://ourairports.com/airports/${a.icao}/`]]) {
        if (url) {
          const link = el('a', null, text);
          link.href = url;
          link.target = '_blank';
          link.rel = 'noopener noreferrer';
          meta.append(link);
        }
      }
      parts.push(top, meta);

      const where = el('p', 'country-capital');
      if (country) {
        const name = el('strong', null, country.name);
        const children = country.wikidata ? [flagImage(country.wikidata, country.name, 'flag'), name] : [name];
        where.append(pickButton(`Show ${country.name}`, () => pickCountry(country.code), ...children));
      }
      if (a.city) {
        where.append(document.createTextNode(a.city));
      }
      if (timeZone?.clock) {
        // the header row is full (codes and links): the clock goes at the end of this one
        where.append(headerClock(timeZone, a.city || a.name));
      }
      parts.push(where);
      if (timeZone) {
        parts.push(zoneLine(timeZone));
      }
      const facts = el('p', 'country-capital');
      facts.append(el('span', 'capital-label', 'Size'), document.createTextNode({ LARGE: 'Large airport', MEDIUM: 'Medium airport', SMALL: 'Small airport' }[a.size] || ''));
      if (a.elevationFt !== null && a.elevationFt !== undefined) {
        facts.append(el('span', 'capital-label', 'Elevation'), document.createTextNode(feetAndMetres(a.elevationFt)));
      }
      parts.push(facts);

      if (card.status) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Delays and closures'));
        if (!card.status.available) {
          section.append(el('p', 'country-note', "The FAA's status feed couldn't be reached just now."));
        }
        else if (card.status.notices.length) {
          const list = el('ul', 'airport-notices');
          card.status.notices.forEach((n) => list.append(el('li', null, n)));
          section.append(list);
        }
        else {
          section.append(el('p', 'country-note', 'No delays, ground stops or closures reported.'));
        }
        if (card.status.updated) {
          section.append(el('p', 'source', `Updated ${card.status.updated}`));
        }
        cite('US delays: FAA National Airspace System status');
        parts.push(section);
      }

      const weather = el('section', 'country-section');
      weather.append(el('h3', null, 'Weather now'));
      const w = card.weather;
      if (w) {
        const rows = [
          ['Flying conditions', w.summary ? `${w.summary} (${w.category})` : w.category],
          ['Weather', w.conditions],
          ['Wind', w.wind],
          ['Visibility', w.visibility],
          ['Cloud', w.clouds],
          ['Temperature', w.temperature],
          ['Pressure', w.pressure],
        ].filter(([, v]) => v);
        weather.append(table(rows));
        const raw = el('details', 'airport-raw');
        raw.append(el('summary', null, w.forecast ? 'Report and forecast as issued (METAR, TAF)' : 'Report as issued (METAR)'));
        raw.append(el('pre', null, [w.raw, w.forecast].filter(Boolean).join('\n\n')));
        weather.append(raw);
        weather.append(el('p', 'source', `Reported ${reportedAt(w.observed)}`));
        cite('Weather: NOAA Aviation Weather Center');
      }
      else {
        weather.append(el('p', 'country-note', 'No current weather report from this airport.'));
      }
      parts.push(weather);

      // filled in (and kept current every 30 s) by setAirportTraffic
      const traffic = el('section', 'country-section on');
      traffic.append(el('h3', null, 'Traffic nearby'), el('p', 'country-note airport-traffic', 'Listening for planes nearby…'));
      cite('Traffic: adsb.lol volunteer ADS-B receivers (ODbL)');
      parts.push(traffic);

      if (a.runways?.length) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, a.runways.length === 1 ? 'Runway' : `Runways (${a.runways.length})`));
        section.append(table(a.runways.map((r) => [r.ends, [r.lengthFt ? feetAndMetres(r.lengthFt) : null, r.surface].filter(Boolean).join(' · ')])));
        parts.push(section);
      }
      parts.push(el('p', 'source', 'Times are standard time; daylight saving isn’t applied.'));
      cite('Airport: OurAirports (public domain)');
      root.replaceChildren(...parts);
      root.scrollTop = 0;
      done();
    },

    /**
     * A flight's card (GET /api/flights/{number}; the Flights tool): airline, the two airports with their
     * local times, weather and delays, distance and time-zone change, and while airborne the plane's
     * altitude, speed and progress and the aircraft itself. Ends with what free data can't give.
     *
     * @param zones { from, to } standard UTC offsets of the two airports (hours), or null
     * @param localTime (offset) => "09:32 standard time"
     */
    showFlight(card, { zones = {}, localTime = () => null, onPickAirport: pickAirport, refreshSeconds = 30, onDate = null } = {}) {
      open();
      shownCode = `flight:${card.number}`;
      root.style.opacity = '1';
      const parts = [];
      const top = el('div', 'country-head');
      top.append(el('h2', null, `✈ ${card.airline?.iata ? `${card.airline.iata} ${card.number.slice(card.airline.iata.length)}` : card.number}`));
      top.append(...headButtons('Close details'));
      const meta = el('p', 'country-meta');
      if (card.airline?.name) {
        meta.append(el('span', null, card.airline.name));
      }
      const callsign = el('span', 'badge', card.callsign);
      callsign.title = 'Callsign the plane broadcasts';
      meta.append(callsign);
      parts.push(top, meta);

      // the two airports side by side
      const route = el('div', 'flight-route');
      for (const [end, zone, role] of [[card.origin, zones.from, 'From'], [card.destination, zones.to, 'To']]) {
        const box = el('div', 'flight-end');
        box.append(el('span', 'capital-label', role));
        if (end?.place) {
          const code = el('strong', 'flight-code', end.place.iata || end.place.icao);
          box.append(end.airport && pickAirport ? pickButton(`Show ${end.place.name}`, () => pickAirport(end.airport.icao), code) : code);
          box.append(el('span', 'flight-airport', [end.place.name, end.place.city].filter(Boolean).join(' · ')));
          const time = localTime(zone);
          if (time) {
            box.append(el('span', 'flight-time', time));
          }
          if (end.weather) {
            const w = end.weather;
            box.append(el('span', 'flight-weather', [w.category, w.temperature?.split(',')[0], w.conditions].filter(Boolean).join(' · ')));
          }
          if (end.status?.notices?.length) {
            end.status.notices.forEach((n) => box.append(el('span', 'flight-delay', n)));
          }
        }
        else {
          box.append(el('span', 'country-note', 'Unknown'));
        }
        route.append(box);
      }
      parts.push(route);

      const facts = el('p', 'country-capital');
      if (card.distanceKm) {
        facts.append(el('span', 'capital-label', 'Distance'),
          document.createTextNode(`${Math.round(card.distanceKm).toLocaleString()} km (${Math.round(card.distanceKm / 1.609).toLocaleString()} mi)`));
      }
      if (typeof zones.from === 'number' && typeof zones.to === 'number') {
        const diff = zones.to - zones.from;
        const hours = (h) => `${Math.abs(h) % 1 ? Math.abs(h).toFixed(1) : Math.abs(h)} h`;
        facts.append(el('span', 'capital-label', 'Time zones'),
          document.createTextNode(diff === 0 ? 'No change' : `${diff > 0 ? '+' : '−'}${hours(diff)} at arrival`));
      }
      parts.push(facts);

      if (onDate) {
        // a dated flight: that day's schedule, gates and connections (a trip of one)
        const dated = el('form', 'trip-add');
        dated.append(el('span', 'capital-label', 'Flying on a date?'));
        const date = el('input');
        date.type = 'date';
        date.required = true;
        date.value = today();
        date.setAttribute('aria-label', 'Date it departs');
        const go = el('button', 'text-button', 'Show that day');
        go.type = 'submit';
        dated.append(date, go);
        dated.addEventListener('submit', (event) => {
          event.preventDefault();
          onDate(card.number, date.value);
        });
        parts.push(dated);
      }

      const live = el('section', 'country-section');
      const p = card.live?.position;
      if (p && !p.onGround) {
        live.classList.add('on');
        live.append(el('h3', null, 'In the air now'));
        const rows = [
          ['Altitude', p.altitudeFt !== null ? `${p.altitudeFt.toLocaleString()} ft (${Math.round(p.altitudeFt * 0.3048).toLocaleString()} m)` : null],
          ['Speed', p.speedKt ? `${Math.round(p.speedKt)} kt (${Math.round(p.speedKt * 1.852).toLocaleString()} km/h) over the ground` : null],
          ['Heading', typeof p.track === 'number' ? `${Math.round(p.track)}°` : null],
          ['Climbing', p.verticalRateFpm && Math.abs(p.verticalRateFpm) > 300 ? `${p.verticalRateFpm > 0 ? 'Climbing' : 'Descending'} ${Math.abs(p.verticalRateFpm).toLocaleString()} ft/min` : null],
          ['Progress', typeof card.live.progress === 'number'
            ? `${Math.round(card.live.progress * 100)}% · ${Math.round(card.live.flownKm).toLocaleString()} km flown, ${Math.round(card.distanceKm - card.live.flownKm).toLocaleString()} km to go`
            : null],
        ].filter(([, v]) => v);
        live.append(table(rows));
        live.append(el('p', 'source', `Position heard ${Math.round(p.seenSeconds)} s ago · updates every ${refreshSeconds} s`));
      }
      else if (p?.onGround) {
        live.append(el('h3', null, 'On the ground'));
        live.append(el('p', 'country-note', 'The plane is broadcasting from the ground (before take-off or after landing).'));
      }
      else {
        live.append(el('h3', null, 'Not in the air right now'));
        live.append(el('p', 'country-note', `No live position for ${card.callsign}. It shows here once the plane is airborne and within range of a volunteer receiver.`));
      }
      parts.push(live);

      const craft = card.aircraft;
      if (craft || p?.registration) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Aircraft'));
        section.append(table([
          ['Type', craft ? [craft.manufacturer, craft.type].filter(Boolean).join(' ') : p.type],
          ['Registration', craft?.registration || p?.registration],
          ['Operator', craft?.owner ? `${craft.owner}${craft.ownerCountry ? ` (${craft.ownerCountry})` : ''}` : null],
        ].filter(([, v]) => v)));
        parts.push(section);
      }

      const missing = el('p', 'country-note flight-missing');
      missing.textContent = 'Not in free data: scheduled and actual times, gates, terminals, baggage belts and the inbound plane. '
        + 'The route is the one usually flown under this number (community data), so a one-off change may not show.';
      parts.push(missing);
      parts.push(el('p', 'source', 'Local times are standard time.'));
      cite('Routes and aircraft: adsbdb', 'Live positions: adsb.lol (ODbL)', 'Weather: NOAA Aviation Weather Center',
        'US delays: FAA National Airspace System status');
      root.replaceChildren(...parts);
      done();
    },

    /**
     * A trip's card (GET /api/trips; dated flights): each leg's airports, scheduled and expected times,
     * terminals, gates and belts, status, and around the day its weather, delays and live position; between
     * legs the connection time with a warning when it's short, and the walk between gates (setTripWalk).
     *
     * @param token    the trip as the link has it
     * @param requests the link's legs (trips.js parseTrip), which the forms change
     * @param onChange (requests) => the trip changed (a flight added or removed, times or gates typed); [] closes it
     * @param saved    whether it's in My trips; onSave / onForget keep it there or let it go
     */
    showTrip(card, { token, requests, saved = false, onPickAirport: pickAirport, onChange, onSave, onForget, refreshSeconds = 60 } = {}) {
      open();
      shownCode = `trip:${token}`;
      root.style.opacity = '1';
      const parts = [];
      const single = card.legs.length === 1;
      const top = el('div', 'country-head');
      top.append(el('h2', null, single ? `✈ ${flightName(card.legs[0])}` : `Trip · ${card.legs.length} flights`));
      top.append(...headButtons('Close details'));
      const meta = el('p', 'country-meta');
      const dates = card.legs.map((l) => l.date).sort();
      meta.append(el('span', null, dates[0] === dates.at(-1) ? longDate(dates[0]) : `${longDate(dates[0])} – ${longDate(dates.at(-1))}`));
      if (single && card.legs[0].airline?.name) {
        meta.append(el('span', null, card.legs[0].airline.name));
      }
      parts.push(top, meta);
      if (card.scheduleNote) {
        parts.push(el('p', 'country-note trip-schedule-note', card.scheduleNote));
      }
      if (card.budgetWarning) {
        parts.push(el('p', 'country-note trip-budget-warning', card.budgetWarning));
      }
      card.legs.forEach((leg, i) => {
        if (i > 0) {
          parts.push(connectionBox(card.connections[i - 1], i - 1));
        }
        parts.push(legSection(leg, { single, requests, onChange, pickAirport, refreshSeconds }));
      });
      parts.push(addFlightForm(requests, onChange));
      const keep = el('p', 'trip-keep');
      if (saved) {
        keep.append(el('span', null, 'In My trips ✓ '), textButton('Remove from My trips', onForget));
      }
      else {
        keep.append(textButton('Save to My trips', onSave));
      }
      keep.append(el('span', 'source', ' Kept in this browser only. The link holds the whole trip too.'));
      parts.push(keep);
      if (card.legs.some((l) => l.source === 'schedule')) {
        cite('Flight schedules: AeroDataBox');
      }
      cite('Routes and aircraft: adsbdb', 'Live positions: adsb.lol (ODbL)', 'Weather: NOAA Aviation Weather Center',
        'US delays: FAA National Airspace System status', 'Airport time zones: mwgg/Airports (MIT)');
      if (card.connections.some((c) => c.arrivalGate && c.departureGate)) {
        cite('Gate walks: © OpenStreetMap contributors (ODbL), via the Overpass API');
      }
      root.replaceChildren(...parts);
      done();
    },

    /** Fills in a connection's walk between gates once it's worked out: { from, to, walk, problem } or a message. */
    setTripWalk(index, answer) {
      const line = root.querySelector(`[data-walk="${index}"]`);
      if (!line) {
        return;
      }
      if (typeof answer === 'string') {
        line.textContent = answer;
        return;
      }
      const w = answer.walk;
      line.textContent = w
        ? `Walk from gate ${answer.from} to gate ${answer.to}: about ${w.minutes} min (${w.meters.toLocaleString()} m) along OpenStreetMap's walkways, `
          + 'not counting security, passport control or trains.' + (w.note ? ` ${w.note}` : '')
        : answer.problem;
    },

    /** Whether the visitor is typing into the card (a refresh would lose it). */
    isEditing() {
      const a = document.activeElement;
      return Boolean(root.querySelector('.trip-edit:not([hidden])')) || (root.contains(a) && /^(INPUT|SELECT|TEXTAREA)$/.test(a?.tagName));
    },

    /** Updates the airport card's "Traffic nearby" line in place, without redrawing (or scrolling) the card. */
    setAirportTraffic(text) {
      const line = root.querySelector('.airport-traffic');
      if (line) {
        line.textContent = text;
      }
    },

    showError(info, message) {
      open();
      shownCode = info.code;
      root.style.opacity = '1';
      root.replaceChildren(head(info), el('p', 'country-note', `Couldn't load details: ${message}`));
      done();
    },

    close() {
      root.hidden = true;
      onSources([]);
      shownCode = null;
    },

    /** Phones: the Layers panel opened, so the card folds out of its way (unless the visitor folded it already). */
    makeWayForLayers() {
      if (!minimised) {
        setMinimised('auto');
      }
    },

    /** Phones: the Layers panel closed, so a card that folded only to make way for it comes back. */
    layersClosed() {
      if (minimised === 'auto') {
        setMinimised(false);
      }
    },
  };
}
