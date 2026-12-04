/**
 * Per-visitor view state.
 *
 * Everything a visitor changes (layers, options, timeline position, selected country, map view) lives in
 * this object and in the page URL - nowhere else. Nothing is stored on the server or shared, so one
 * visitor can never change what another sees (requirement 3), and any view can be shared as a link.
 *
 *   ?layers=earthquakes,languages&base=borders&at=1964&country=JP&languages.language=es&view=2.5/0/0&theme=dark&mode=3d
 *   ?at=1960&past=365   (the Soviet Union as it was on 1 January 1960)
 *   ?layers=airports&airport=JFK   (an airport's card)
 *   ?flight=AA100   (a flight's card and route; the Flights tool)
 *   ?trip=BA286@2027-03-12,BA117@2027-03-13~dg22   (dated flights strung into a trip; trips.js has the format)
 *   ?mode=3d&lock=1   (the globe, kept: zooming never switches between the flat map and the globe by itself)
 *   ?compare=US@20.50/12.00,IN@...   (size comparisons: bright copies of the US and India, moved over Africa)
 *   ?colors=news-impact@2f9e44   (a layer recoloured from its legend: News impact in green)
 */
// the map opens with News impact on (the user's call, 2026-12-03; before, with none). A link's own "layers="
// still wins, an empty one included.
const DEFAULT_LAYERS = ['news-impact'];
// the latitude & longitude grid is always drawn, so it isn't part of the base-map state any more
const DEFAULT_BASE = ['borders'];

export function readState(search = window.location.search) {
  const params = new URLSearchParams(search);
  const list = (key, fallback) => (params.has(key) ? params.get(key).split(',').filter(Boolean) : fallback);

  const options = {};
  for (const [key, value] of params) {
    const dot = key.indexOf('.');
    if (dot > 0) {
      const layer = key.slice(0, dot);
      options[layer] = options[layer] || {};
      options[layer][key.slice(dot + 1)] = value;
    }
  }

  let view = null;
  const parts = (params.get('view') || '').split('/').map(Number);
  if (parts.length === 3 && parts.every(Number.isFinite)) {
    view = { zoom: parts[0], center: [parts[1], parts[2]] };
  }

  const at = params.get('at');
  const theme = params.get('theme');
  return {
    theme: theme === 'light' || theme === 'dark' ? theme : null, // null = follow the operating system
    mode: params.get('mode') === '3d' ? '3d' : null, // null = the flat (2D) map
    // the map type is locked: no automatic hand-over between the flat map and the globe when zooming
    lock: params.get('lock') === '1',
    layers: new Set(list('layers', DEFAULT_LAYERS)),
    base: new Set(list('base', DEFAULT_BASE).filter((b) => b !== 'grid')), // older links still say "grid"
    at: at && /^\d{4}(-\d{2})?$/.test(at) ? at : null,
    country: params.get('country') || null,
    // a state of the past picked on the timeline (CShapes state code), e.g. past=365 for the Soviet Union in 1960
    past: /^\d+$/.test(params.get('past') || '') ? Number(params.get('past')) : null,
    // an airport's card, by IATA or ICAO code, e.g. airport=JFK
    airport: /^[A-Za-z0-9]{3,4}$/.test(params.get('airport') || '') ? params.get('airport').toUpperCase() : null,
    // a flight's card, by its number, e.g. flight=AA100
    flight: /^[A-Za-z0-9]{3,8}$/.test(params.get('flight') || '') ? params.get('flight').toUpperCase() : null,
    // dated flights, e.g. trip=BA286@2027-03-12,BA117@2027-03-13 (checked properly by trips.js and the server)
    trip: /^[A-Za-z0-9@~,\-]{12,600}$/.test(params.get('trip') || '') ? params.get('trip') : null,
    // size-comparison copies: a country or region code and where its middle is now, e.g. compare=US@20.50/12.00,FR@...
    // ...and its colour, if the visitor changed it: compare=US@20.50/12.00@2f9e44
    compare: (params.get('compare') || '').split(',').map((entry) => {
      const [code, at, hex] = entry.split('@');
      const to = (at || '').split('/').map(Number);
      const color = /^[0-9a-f]{6}$/i.test(hex || '') ? `#${hex.toLowerCase()}` : null;
      return code && /^[A-Za-z0-9-]{2,40}$/.test(code) && to.length === 2 && to.every(Number.isFinite) ? { code, to, color } : null;
    }).filter(Boolean).slice(0, 6),
    // layers the visitor recoloured from their legend: colors=news-impact@2f9e44,currency-value@e8590c
    colors: Object.fromEntries((params.get('colors') || '').split(',').map((entry) => entry.split('@'))
      .filter(([id, hex]) => /^[a-z0-9-]{1,40}$/.test(id || '') && /^[0-9a-f]{6}$/i.test(hex || ''))
      .map(([id, hex]) => [id, `#${hex.toLowerCase()}`])),
    options,
    view,
  };
}

let pending = null;

/** Writes the state into the URL (replacing the history entry, so Back still leaves the page). */
export function writeState(state) {
  clearTimeout(pending);
  pending = setTimeout(() => {
    const params = new URLSearchParams();
    params.set('layers', [...state.layers].join(','));
    params.set('base', [...state.base].join(','));
    if (state.at) {
      params.set('at', state.at);
    }
    if (state.country) {
      params.set('country', state.country);
    }
    if (state.past) {
      params.set('past', state.past);
    }
    if (state.airport) {
      params.set('airport', state.airport);
    }
    if (state.flight) {
      params.set('flight', state.flight);
    }
    if (state.trip) {
      params.set('trip', state.trip);
    }
    if (state.compare?.length) {
      params.set('compare', state.compare
        .map((c) => `${c.code}@${c.to[0].toFixed(2)}/${c.to[1].toFixed(2)}${c.color ? `@${c.color.slice(1)}` : ''}`).join(','));
    }
    if (state.colors && Object.keys(state.colors).length) {
      params.set('colors', Object.entries(state.colors).map(([id, hex]) => `${id}@${hex.slice(1)}`).join(','));
    }
    if (state.theme) {
      params.set('theme', state.theme);
    }
    if (state.mode) {
      params.set('mode', state.mode);
    }
    if (state.lock) {
      params.set('lock', '1');
    }
    for (const [layer, values] of Object.entries(state.options)) {
      if (state.layers.has(layer)) {
        for (const [key, value] of Object.entries(values)) {
          params.set(`${layer}.${key}`, value);
        }
      }
    }
    if (state.view) {
      const [x, y] = state.view.center;
      params.set('view', `${state.view.zoom.toFixed(2)}/${Math.round(x)}/${Math.round(y)}`);
    }
    const query = params.toString().replaceAll('%2C', ',').replaceAll('%2F', '/').replaceAll('%40', '@').replaceAll('%7E', '~');
    history.replaceState(null, '', `${window.location.pathname}?${query}`);
  }, 150);
}
