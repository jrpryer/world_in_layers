/**
 * Trips in the link and in the browser (survey D37).
 *
 * A trip is one or more flights, each a number on a date, as the link has them:
 *   trip=BA286@2027-03-12,BA117@2027-03-13~dt0950~dg22
 * After a flight's number and date, "~" and a two-letter key add what the visitor typed from their booking:
 *   dt / at  departure and arrival time ("1105"), local at each airport
 *   dg / ag  departure and arrival gate
 *   dm / am  departure and arrival terminal
 *   fr / to  departure and arrival airport (when the number's usual route isn't the one flown)
 *
 * "My trips" are kept in this browser only (localStorage): there are no accounts.
 */

const FIELDS = { dt: 'departs', at: 'arrives', dg: 'departureGate', ag: 'arrivalGate', dm: 'departureTerminal', am: 'arrivalTerminal', fr: 'from', to: 'to' };
const SAVED = 'world-in-layers.trips';
const MAX_SAVED = 30;

/** "BA286@2027-03-12~dt1105,BA117@..." -> [{ number, date, departs: '1105', ... }]; null if it isn't a trip. */
export function parseTrip(token) {
  if (!token) {
    return null;
  }
  const legs = [];
  for (const part of token.split(',')) {
    const m = /^([A-Za-z0-9]{2,3}\d{1,4}[A-Za-z]{0,2})@(\d{4}-\d{2}-\d{2})((?:~[a-z]{2}[^~,]*)*)$/.exec(part.trim());
    if (!m) {
      return null;
    }
    const leg = { number: m[1].toUpperCase(), date: m[2] };
    for (const f of m[3].matchAll(/~([a-z]{2})([^~,]*)/g)) {
      if (FIELDS[f[1]] && f[2]) {
        leg[FIELDS[f[1]]] = f[2];
      }
    }
    legs.push(leg);
  }
  return legs.length ? legs : null;
}

/** The link's form of a trip's legs (the inverse of parseTrip). */
export function tripToken(legs) {
  return legs.map((leg) => {
    let s = `${leg.number}@${leg.date}`;
    for (const [key, field] of Object.entries(FIELDS)) {
      const value = (leg[field] || '').toString().trim();
      if (value) {
        s += `~${key}${value}`;
      }
    }
    return s;
  }).join(',');
}

/** Today in the visitor's own time zone, "2027-03-12". */
export function today() {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

const MONTHS = ['january', 'february', 'march', 'april', 'may', 'june', 'july', 'august', 'september', 'october', 'november', 'december'];

/**
 * A date typed after a flight number: "2027-03-12", "12 Mar", "Mar 12 2027", "12 march 2027", "today",
 * "tomorrow". Without a year, the next such date from today. Null if it isn't one.
 */
export function parseDate(text, now = new Date()) {
  const t = text.trim().toLowerCase().replace(/,/g, ' ').replace(/\s+/g, ' ');
  const iso = (y, m, d) => {
    const date = new Date(Date.UTC(y, m, d));
    return date.getUTCMonth() === m && date.getUTCDate() === d ? date.toISOString().slice(0, 10) : null;
  };
  if (t === 'today' || t === 'tomorrow') {
    const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() + (t === 'tomorrow' ? 1 : 0));
    return iso(d.getFullYear(), d.getMonth(), d.getDate());
  }
  let m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(t);
  if (m) {
    return iso(+m[1], +m[2] - 1, +m[3]);
  }
  m = /^(\d{1,2}) ([a-z]{3,9})(?: (\d{4}))?$/.exec(t) || /^([a-z]{3,9}) (\d{1,2})(?: (\d{4}))?$/.exec(t);
  if (!m) {
    return null;
  }
  const [day, monthWord] = /^\d/.test(m[1]) ? [+m[1], m[2]] : [+m[2], m[1]];
  // "mar", "march", "sept": three letters or more of a month's name
  const month = MONTHS.findIndex((name) => monthWord.length >= 3 && name.startsWith(monthWord));
  if (month < 0) {
    return null;
  }
  if (m[3]) {
    return iso(+m[3], month, day);
  }
  const start = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const thisYear = new Date(now.getFullYear(), month, day);
  return iso(thisYear < start ? now.getFullYear() + 1 : now.getFullYear(), month, day);
}

/** "Thu 12 Mar 2027" for "2027-03-12" (a date, not a moment: no time zone moves it). */
export function longDate(date, { year = true } = {}) {
  const [y, m, d] = date.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString('en-GB', {
    weekday: 'short', day: 'numeric', month: 'short', ...(year ? { year: 'numeric' } : {}), timeZone: 'UTC',
  });
}

// ------------------------------------------------------------------ My trips (this browser only)

export function savedTrips() {
  try {
    const list = JSON.parse(localStorage.getItem(SAVED) || '[]');
    return Array.isArray(list) ? list.filter((t) => t && parseTrip(t.token)) : [];
  }
  catch {
    return [];
  }
}

export function isSaved(token) {
  return savedTrips().some((t) => t.token === token);
}

/** Keeps a trip in My trips, newest first; saving the same trip again just renames it. */
export function saveTrip(token, label) {
  const list = savedTrips().filter((t) => t.token !== token);
  list.unshift({ token, label, saved: new Date().toISOString() });
  localStorage.setItem(SAVED, JSON.stringify(list.slice(0, MAX_SAVED)));
}

export function forgetTrip(token) {
  localStorage.setItem(SAVED, JSON.stringify(savedTrips().filter((t) => t.token !== token)));
}

/** When a saved trip is changed (a time typed, a flight added), My trips follows it. */
export function replaceSavedTrip(oldToken, newToken, label) {
  const list = savedTrips();
  const i = list.findIndex((t) => t.token === oldToken);
  if (i >= 0) {
    list[i] = { ...list[i], token: newToken, label };
    localStorage.setItem(SAVED, JSON.stringify(list));
  }
}

/** A trip's name for My trips: its flights and the dates they span, "BA286, BA117 · 12-13 Mar 2027". */
export function tripLabel(legs) {
  const numbers = [...new Set(legs.map((l) => l.number))].join(', ');
  const dates = legs.map((l) => l.date).sort();
  const first = longDate(dates[0]);
  const last = dates.at(-1);
  return `${numbers} · ${dates[0] === last ? first : `${first} – ${longDate(last)}`}`;
}
