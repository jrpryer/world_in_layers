/**
 * The 3D view: a globe drawn by MapLibre GL JS (open source, WebGL, with a globe projection since v5).
 *
 * It uses the same shapes as the flat map at the same detail: Natural Earth 1:50m countries and 1:10m
 * states/provinces. MapLibre cuts them into tiles on the fly, so only what's in view is drawn, at the
 * detail the zoom level needs, and the graphics card redraws every frame. That keeps turning and zooming
 * smooth with far more detail than a canvas redrawn by hand.
 *
 * The globe owns no state of its own. main.js passes getters (layers, shading, selection, places, pin,
 * base-map switches, which part of the screen is clear of panels), and render() brings the globe up to
 * date. Hover and click report hits back to main.js, which shows the same tooltips, popups and country
 * panel as on the flat map. Styling matches basemap.js and renderers.js.
 *
 * MapLibre (about 1 MB) loads the first time the globe is opened, so visitors who stay in 2D never fetch it.
 */
import { radiusFor, areaStep, AREA_ALPHAS, scale, rampColor, MARKER_SIZE, markerColor } from './renderers.js';
import { withAlpha } from './theme.js';

const SCRIPT = '/webjars/maplibre-gl/dist/maplibre-gl.js';
const STYLESHEET = '/webjars/maplibre-gl/dist/maplibre-gl.css';
const EARTH_CIRCUMFERENCE = 40075016.686; // metres at the equator
const EARTH_RADIUS = 6371008.8; // metres
const TILE_SIZE = 512;
/** Street level: close enough to read an airport's gates (the detail layers below appear from DETAIL_ZOOM). */
const MAX_ZOOM = 17;

/**
 * Real map data when zoomed in. Natural Earth's world-scale shapes (1:50m countries, 1:10m states) are right
 * for the whole world but far too coarse at state or city scale: coastlines a few kilometres out, a state
 * outline cutting across a bay. So from BASE_ZOOM (about state scale) the globe switches to OpenStreetMap
 * data: OSM's water on a land-coloured background (accurate coastlines), OSM country and state borders, main
 * roads and place names. Natural Earth's land fill and borders fade out as these fade in; its selection
 * outlines and fills fade to a faint hint (they still say what's picked). From DETAIL_ZOOM come the
 * airport-scale extras: every road, buildings, runways, taxiways, aprons and gate numbers.
 *
 * The tiles (OpenMapTiles schema) and label fonts come from OpenFreeMap through this app's own server
 * (/tiles/..., MapTiles.java), so the browser only ever talks to this site. The flat Equal Earth map can't
 * place street-level tiles, so it hands over to the globe past its own deepest zoom (see main.js).
 */
const BASE_ZOOM = 6;
const DETAIL_ZOOM = 9;
const TILES = `${window.location.origin}/tiles/planet/{z}/{x}/{y}.pbf`;
const GLYPHS = `${window.location.origin}/tiles/fonts/{fontstack}/{range}.pbf`;
// the countries and regions (DivisionTiles), also from the page's own origin: the tile index the server writes
// names the scheme it was reached by, which behind an HTTPS proxy (the Cloudflare Tunnel) is plain http, and an
// https page may not fetch http tiles (mixed content), so the globe would have no land
const DIVISION_TILES = `${window.location.origin}/tiles/divisions/{z}/{x}/{y}.pbf`;
export const DETAIL_ATTRIBUTION = 'Close-up map: © OpenStreetMap contributors, OpenFreeMap';

/** Opacity steps around BASE_ZOOM: Natural Earth out, OpenStreetMap in. */
const fade = (from, to) => ['interpolate', ['linear'], ['zoom'], BASE_ZOOM - 0.5, from, BASE_ZOOM + 0.5, to];
const WORLD_FADE = fade(1, 0); // Natural Earth's land fill and borders
const WORLD_FADE_SHADED = fade(1, 0.35); // ...but a shading layer (e.g. Population) stays readable
const OSM_FADE = fade(0, 1);
/** Selection outlines and fills (Natural Earth shapes): full at world scale, a faint hint once OSM is in. */
const HINT = (strength) => ['interpolate', ['linear'], ['zoom'], BASE_ZOOM, strength, BASE_ZOOM + 2, strength * 0.3];

/**
 * Detail by the camera's distance, not by MapLibre's zoom number. On a globe MapLibre keeps the zoom number in
 * step with a flat web map at the centre's latitude, so at one and the same height above the ground the number
 * is higher the nearer the centre is to the equator: a drag from 52°N to 35°N took it from 5.40 to 5.82 with the
 * globe's scale on screen unchanged (97.5 px a degree before and after), and roads, city names and the close-up
 * map came in without any zooming (the user's report, 2026-12-03). So every zoom in this style (a layer's min
 * and max zoom, the zoom stops of its paint) is the zoom at 45°N/S, where the close-up map was tuned, and moves
 * with the centre by MapLibre's own correction, log2(cos lat / cos 45°): +0.5 at the equator, -0.5 at 60°,
 * held at -1 (~69°) towards the poles, where the number runs away. Text sizes keep MapLibre's zoom: changing
 * them would lay every label out again, for a size difference no one would see.
 */
const ZOOM_SHIFT_MIN = -1;
const ZOOM_SHIFT_MAX = 0.5;
const ZOOM_SHIFT_STEP = 0.05; // finer than anyone can see, and only a few restylings across a continent

function zoomShiftAt(lat) {
  const shift = Math.log2(Math.cos((lat * Math.PI) / 180) / Math.SQRT1_2);
  const held = Number.isFinite(shift) ? Math.min(ZOOM_SHIFT_MAX, Math.max(ZOOM_SHIFT_MIN, shift)) : ZOOM_SHIFT_MIN;
  return Math.round(held / ZOOM_SHIFT_STEP) * ZOOM_SHIFT_STEP;
}

const isZoomInput = (e) => Array.isArray(e) && e.length === 1 && e[0] === 'zoom';
/** Reads something from the features: changing such a paint makes MapLibre cut its source's tiles again. */
const READS_FEATURES = /"(get|has|feature-state|properties|geometry-type|id)"/;

/** A paint value whose zoom stops can move: a top-level interpolate or step on the zoom that reads nothing from features. */
function movableStops(value) {
  if (!Array.isArray(value) || typeof value[0] !== 'string') {
    return false;
  }
  const onZoom = (value[0].startsWith('interpolate') && isZoomInput(value[2])) || (value[0] === 'step' && isZoomInput(value[1]));
  return onZoom && !READS_FEATURES.test(JSON.stringify(value));
}

/** The same interpolate or step with its zoom stops moved by `by` (both keep their stops from index 3: zoom, value, ...). */
function moveStops(value, by) {
  return value.map((x, i) => (i >= 3 && (i - 3) % 2 === 0 ? x + by : x));
}

function oceanColor(t) {
  return fade(t.ocean, t.land); // the sea itself is drawn by OSM's water from then on
}

/** The OpenStreetMap layers, drawn over the land fill and under the selections, data layers and everything else. */
function detailLayers(t) {
  const is = (cls) => ['==', ['get', 'class'], cls];
  const any = (...classes) => ['in', ['get', 'class'], ['literal', classes]];
  const polygon = ['==', ['geometry-type'], 'Polygon'];
  const line = ['==', ['geometry-type'], 'LineString'];
  const road = (id, classes, minzoom, color, width) => ({
    id, type: 'line', source: 'openfreemap', 'source-layer': 'transportation', minzoom,
    filter: ['all', line, any(...classes)],
    layout: { 'line-cap': 'round', 'line-join': 'round' },
    paint: { 'line-color': color, 'line-width': width, 'line-opacity': OSM_FADE },
  });
  const border = (id, level, minzoom, paint) => ({
    id, type: 'line', source: 'openfreemap', 'source-layer': 'boundary', minzoom,
    filter: ['all', ['==', ['get', 'admin_level'], level], ['!=', ['get', 'maritime'], 1]],
    layout: { 'line-join': 'round' },
    paint: { ...paint, 'line-opacity': OSM_FADE },
  });
  return [
    // water from a little before the switch, so the sea is there as the background turns land-coloured
    { id: 'detail-water', type: 'fill', source: 'openfreemap', 'source-layer': 'water', minzoom: BASE_ZOOM - 1, paint: { 'fill-color': t.ocean } },
    { id: 'detail-aeroway-area', type: 'fill', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: DETAIL_ZOOM,
      filter: ['all', polygon, any('aerodrome', 'apron')],
      paint: { 'fill-color': withAlpha(t.ink, 0.06), 'fill-outline-color': withAlpha(t.ink, 0.15) } },
    { id: 'detail-buildings', type: 'fill', source: 'openfreemap', 'source-layer': 'building', minzoom: 13,
      paint: { 'fill-color': withAlpha(t.ink, 0.16), 'fill-outline-color': withAlpha(t.ink, 0.3) } },
    // roads: the big ones first, smaller ones as you zoom in
    road('detail-roads-minor', ['minor', 'service'], 11, withAlpha(t.ink, 0.14), ['interpolate', ['linear'], ['zoom'], 11, 0.4, 16, 3]),
    road('detail-roads-secondary', ['secondary', 'tertiary'], 8.5, withAlpha(t.ink, 0.2), ['interpolate', ['linear'], ['zoom'], 8.5, 0.4, 16, 4]),
    road('detail-roads-primary', ['primary'], 7, withAlpha(t.ink, 0.26), ['interpolate', ['linear'], ['zoom'], 7, 0.5, 16, 5]),
    road('detail-roads-major', ['motorway', 'trunk'], BASE_ZOOM - 0.5, withAlpha(t.ink, 0.36), ['interpolate', ['linear'], ['zoom'], 5.5, 0.6, 16, 6]),
    { id: 'detail-runway-area', type: 'fill', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: DETAIL_ZOOM,
      filter: ['all', polygon, any('runway', 'helipad')], paint: { 'fill-color': withAlpha(t.ink, 0.45) } },
    { id: 'detail-taxiway', type: 'line', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: DETAIL_ZOOM,
      filter: ['all', line, is('taxiway')],
      paint: { 'line-color': withAlpha(t.travel, 0.75), 'line-width': ['interpolate', ['exponential', 2], ['zoom'], 10, 0.5, 14, 2, 17, 12] } },
    { id: 'detail-runway', type: 'line', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: DETAIL_ZOOM,
      filter: ['all', line, is('runway')],
      paint: { 'line-color': withAlpha(t.ink, 0.55), 'line-width': ['interpolate', ['exponential', 2], ['zoom'], 9, 1, 13, 6, 17, 60] } },
    // OSM's borders take over from Natural Earth's: states dashed, countries solid
    border('detail-border-state', 4, BASE_ZOOM - 0.5, { 'line-color': t.border, 'line-width': 0.8, 'line-dasharray': [4, 3] }),
    border('detail-border-country', 2, BASE_ZOOM - 0.5, { 'line-color': t.border, 'line-width': 1.2 }),
  ];
}

/** The place-name labels, biggest first; a click on one opens that city or town (see hitAt). */
const PLACE_LABELS = ['detail-place-city', 'detail-place-town', 'detail-place-village'];
/** Airport names, shown while the Airports layer is on; a click opens the airport's card. */
const AIRPORT_LABEL = 'detail-airport-label';
/** A place label's text, as the place layers draw it. */
const PLACE_NAME = ['coalesce', ['get', 'name:en'], ['get', 'name']];

/** Labels: place names from the switch on, then runway ends and gate numbers close in. Drawn on top. */
function detailLabels(t) {
  const halo = { 'text-color': t.ink, 'text-halo-color': t.surface, 'text-halo-width': 1.5 };
  const name = ['coalesce', ['get', 'name:en'], ['get', 'name']];
  const place = (id, classes, minzoom, size, font = 'Noto Sans Regular') => ({
    id, type: 'symbol', source: 'openfreemap', 'source-layer': 'place', minzoom,
    filter: ['in', ['get', 'class'], ['literal', classes]],
    layout: { 'text-field': name, 'text-font': [font], 'text-size': size, 'symbol-sort-key': ['coalesce', ['get', 'rank'], 99],
      'text-max-width': 8 },
    paint: { ...halo, 'text-opacity': OSM_FADE },
  });
  return [
    place(PLACE_LABELS[2], ['village', 'suburb'], 11.5, 11),
    place(PLACE_LABELS[1], ['town'], 8, 12),
    place(PLACE_LABELS[0], ['city'], BASE_ZOOM - 0.5, ['interpolate', ['linear'], ['zoom'], 6, 12, 12, 16], 'Noto Sans Bold'),
    { id: 'detail-runway-label', type: 'symbol', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: 12,
      filter: ['all', ['==', ['get', 'class'], 'runway'], ['has', 'ref']],
      layout: { 'text-field': ['get', 'ref'], 'text-font': ['Noto Sans Bold'], 'text-size': 12, 'symbol-placement': 'line', 'text-max-angle': 30 },
      paint: halo },
    { id: 'detail-gate-label', type: 'symbol', source: 'openfreemap', 'source-layer': 'aeroway', minzoom: 15,
      filter: ['all', ['==', ['get', 'class'], 'gate'], ['has', 'ref']],
      layout: { 'text-field': ['get', 'ref'], 'text-font': ['Noto Sans Regular'], 'text-size': 11 },
      paint: { ...halo, 'text-color': t.travel } },
    { id: AIRPORT_LABEL, type: 'symbol', source: 'openfreemap', 'source-layer': 'aerodrome_label', minzoom: DETAIL_ZOOM, maxzoom: 14,
      layout: { 'text-field': name, 'text-font': ['Noto Sans Regular'], 'text-size': 12, 'text-offset': [0, 1.2] },
      paint: halo },
  ];
}
const FLY_MS = 1100;
const NOTHING = ['==', ['get', 'code'], '\u0000']; // a filter no feature matches
const HOVERED = ['case', ['boolean', ['feature-state', 'hover'], false], 1, 0]; // shown only for the hovered shape
/** Borders from the tiles: heavier close in, where OpenStreetMap's roads are drawn too and would hide them. */
const BORDER_WIDTH = ['interpolate', ['linear'], ['zoom'], 2, 0.75, 6, 1.4, 10, 2];
const REGION_BORDER_WIDTH = ['interpolate', ['linear'], ['zoom'], 2, 0.6, 6, 1, 10, 1.5];
/**
 * Border colour: at world scale a gap in the land colour (--map-border); from the close-up map on, ink at
 * `alpha`, so the line stands out over roads and shading in both themes (motorways are ink at 0.36).
 */
const borderColor = (t, alpha) => ['interpolate', ['linear'], ['zoom'], BASE_ZOOM - 0.5, t.border, BASE_ZOOM + 0.5, withAlpha(t.ink, alpha)];
const COUNTRY_INK = 0.6;
const REGION_INK = 0.4;
/** The hover outline (Natural Earth shapes): full at world scale, a faint hint once OpenStreetMap's borders are in. */
const HOVER_HINT = ['interpolate', ['linear'], ['zoom'], BASE_ZOOM, HOVERED, BASE_ZOOM + 2, ['*', 0.3, HOVERED]];
const KIND_ORDER = ['AREAS', 'LINES', 'POINTS']; // drawn bottom to top, as on the flat map
/**
 * Close in, only these can be hovered or clicked: the ground there isn't "the country" any more. States stay
 * pickable at every zoom while their layer is on (hitAt only finds them then); town and airport names are
 * pickable only while it's off, so the two never compete.
 */
const PICKABLE_CLOSE_IN = ['plane', 'feature', 'town', 'airport', 'subdivision', 'compare'];

const absolute = (path) => new URL(path, window.location.href).href;

let library = null;
function loadLibrary() {
  if (!library) {
    library = new Promise((resolve, reject) => {
      const link = document.createElement('link');
      link.rel = 'stylesheet';
      link.href = STYLESHEET;
      document.head.append(link);
      const script = document.createElement('script');
      script.src = SCRIPT;
      script.onload = () => resolve(window.maplibregl);
      script.onerror = () => reject(new Error("The globe's map library didn't load"));
      document.head.append(script);
    });
  }
  return library;
}

/** Latitude/longitude lines every 30°, like the flat map, with points every 2° so they follow the curve. */
function graticule() {
  const lines = [];
  for (let lon = -150; lon <= 180; lon += 30) {
    const line = [];
    for (let lat = -84; lat <= 84; lat += 2) {
      line.push([lon, lat]);
    }
    lines.push(line);
  }
  for (let lat = -60; lat <= 60; lat += 30) {
    const line = [];
    for (let lon = -180; lon <= 180; lon += 2) {
      line.push([lon, lat]);
    }
    lines.push(line);
  }
  return { type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates: lines } };
}

/**
 * Country outlines as lines, minus the edges that exist only because a flat file has to cut the world
 * somewhere: along the 180th meridian (Russia, Fiji, Antarctica) and around the South Pole (Antarctica's
 * shape runs down to -90°). On a globe there is no edge there, so drawing them showed a ring round the pole
 * and seams across the land.
 */
function borderLines(countries) {
  const artificial = (a, b) => (Math.abs(a[0]) > 179.99 && Math.abs(b[0]) > 179.99) || (a[1] < -84.9 && b[1] < -84.9);
  const lines = [];
  const addRing = (ring) => {
    let run = [ring[0]];
    for (let i = 1; i < ring.length; i++) {
      if (artificial(ring[i - 1], ring[i])) {
        if (run.length > 1) {
          lines.push(run);
        }
        run = [ring[i]];
      }
      else {
        run.push(ring[i]);
      }
    }
    if (run.length > 1) {
      lines.push(run);
    }
  };
  for (const f of countries.features) {
    const g = f.geometry;
    const polygons = g?.type === 'Polygon' ? [g.coordinates] : g?.type === 'MultiPolygon' ? g.coordinates : [];
    polygons.forEach((polygon) => polygon.forEach(addRing));
  }
  return { type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates: lines } };
}

/** Marker icons are drawn at this radius (CSS pixels) and scaled per feature with icon-size. */
const ICON_RADIUS = 16;

/**
 * A triangle, square or diamond marker as an image, in the points colour with a surface-coloured ring (as on
 * the flat map).
 */
function markerImage(shape, t) {
  const ratio = 2;
  const size = (ICON_RADIUS * 2 + 4) * ratio;
  const canvas = document.createElement('canvas');
  canvas.width = size;
  canvas.height = size;
  const g = canvas.getContext('2d');
  const c = size / 2;
  const r = ICON_RADIUS * ratio;
  const corners = shape === 'triangle' ? 3 : 4;
  const start = shape === 'square' ? -Math.PI / 4 : -Math.PI / 2; // triangle and diamond point up; square sides level
  g.beginPath();
  for (let i = 0; i < corners; i++) {
    const a = start + (i * 2 * Math.PI) / corners;
    g.lineTo(c + r * Math.cos(a), c + r * Math.sin(a) + (shape === 'triangle' ? r * 0.2 : 0));
  }
  g.closePath();
  g.fillStyle = withAlpha(markerColor(shape, t), 0.78);
  g.fill();
  g.lineWidth = 1.5 * ratio;
  g.strokeStyle = t.surface;
  g.stroke();
  return { image: g.getImageData(0, 0, size, size), pixelRatio: ratio };
}

export function createGlobe({
  container, getTheme, getLayers, getShading, getSelected, getSelectedPlaces, getPin, getRoute, getPlanes, getBase, getPadding, getHistory, getSelectedPast,
  markerScale, onHover, onLeave, onClick, onMove, onViewChange, airportCode,
  getComparisons = () => [], onCompareDrag, onCompareDragEnd,
}) {
  /**
   * Whether the server has the country and region tiles (Overture: OpenStreetMap's borders and coastlines at
   * every zoom, see DivisionTiles). Both carry the app's own codes, as the flat map's files do: a country's
   * `code`, a region's `code` (ISO 3166-2) and `iso` (its country). Without them the globe falls back to the flat
   * map's Natural Earth files, faded out under the close-up map.
   */
  let tiled = false;
  let divisionZooms = { minzoom: 0, maxzoom: 11 }; // the tile file's zoom range, from its index
  const COUNTRIES = () => (tiled ? { source: 'divisions', 'source-layer': 'countries' } : { source: 'countries' });
  const REGIONS = () => (tiled ? { source: 'divisions', 'source-layer': 'regions' } : { source: 'subdivisions' });
  /** The country a shading value is matched by: the tiles' app code, or Natural Earth's ISO code. */
  const ISO = () => (tiled ? ['get', 'code'] : ['get', 'iso']);
  const REGION_CODE = () => ['get', 'code'];
  /** With tiles the shapes are exact at every zoom, so outlines and fills keep their strength close in. */
  const fadeOut = (expression) => (tiled ? 1 : expression);
  const hint = (strength) => (tiled ? strength : HINT(strength));
  const hoverHint = () => (tiled ? HOVERED : HOVER_HINT);
  /** Feature-state targets for hover outlines, in whichever source the shapes come from. */
  const countryState = (id) => (tiled ? { source: 'divisions', sourceLayer: 'countries', id } : { source: 'countries', id });
  const regionState = (id) => (tiled ? { source: 'divisions', sourceLayer: 'regions', id } : { source: 'subdivisions', id });
  let maplibregl = null;
  let map = null;
  let ready = null; // resolves once the map and its base layers exist
  let loaded = false;
  let frame = 0;

  // ---- detail by distance (see zoomShiftAt): every layer's zooms as written, moved with the centre's latitude
  /** id -> { minzoom, maxzoom, paint: Map(property -> value as written) }, for layers with anything to move */
  const writtenZooms = new Map();
  let zoomShift = zoomShiftAt(15); // the globe opens centred on 15°N
  /** MapLibre's zoom number taken back to 45°: what the style's zooms (BASE_ZOOM, DETAIL_ZOOM...) are written in. */
  const distanceZoom = () => map.getZoom() - zoomShift;

  /**
   * A layer as written, ready for MapLibre: its zoom stops moved to the current latitude, and its min/max zoom
   * opened to the widest any latitude needs, so its tiles are cut once with everything it may show
   * (narrowZoomRange then sets the range that applies now).
   */
  function atLatitude(layer) {
    const written = { minzoom: layer.minzoom, maxzoom: layer.maxzoom, paint: new Map() };
    const out = { ...layer };
    if (layer.paint) {
      out.paint = { ...layer.paint };
      for (const [property, value] of Object.entries(layer.paint)) {
        if (movableStops(value)) {
          written.paint.set(property, value);
          out.paint[property] = moveStops(value, zoomShift);
        }
      }
    }
    if (written.minzoom === undefined && written.maxzoom === undefined && !written.paint.size) {
      writtenZooms.delete(layer.id);
      return layer;
    }
    writtenZooms.set(layer.id, written);
    if (written.minzoom !== undefined) {
      out.minzoom = Math.max(0, written.minzoom + ZOOM_SHIFT_MIN);
    }
    if (written.maxzoom !== undefined) {
      out.maxzoom = written.maxzoom + ZOOM_SHIFT_MAX;
    }
    return out;
  }

  /**
   * Sets a layer's min/max zoom for the current latitude on MapLibre's own layer object, which is what drawing
   * and label placement read. setLayerZoomRange would do the same but also make every tile of the layer's source
   * be cut again (all of OpenStreetMap's, for a road layer) each time the centre moved a few degrees.
   */
  function narrowZoomRange(id) {
    const written = writtenZooms.get(id);
    const layer = written && map.getLayer(id);
    if (!layer) {
      return;
    }
    if (written.minzoom !== undefined) {
      layer.minzoom = written.minzoom + zoomShift;
    }
    if (written.maxzoom !== undefined) {
      layer.maxzoom = written.maxzoom + zoomShift;
    }
  }

  /** map.addLayer, with the layer's zooms at the current latitude. */
  function addLayer(layer, before) {
    map.addLayer(atLatitude(layer), before);
    narrowZoomRange(layer.id);
  }

  /** map.setPaintProperty, with zoom stops at the current latitude. */
  function setPaint(id, property, value) {
    let written = writtenZooms.get(id);
    if (movableStops(value)) {
      if (!written) {
        written = { minzoom: undefined, maxzoom: undefined, paint: new Map() };
        writtenZooms.set(id, written);
      }
      written.paint.set(property, value);
      map.setPaintProperty(id, property, moveStops(value, zoomShift));
    }
    else {
      written?.paint.delete(property);
      map.setPaintProperty(id, property, value);
    }
  }

  /** Moves every zoom in the style to the centre's latitude, when it has moved far enough to matter. */
  function followLatitude(force = false) {
    const shift = zoomShiftAt(map.getCenter().lat);
    if (shift === zoomShift && !force) {
      return;
    }
    zoomShift = shift;
    for (const [id, written] of writtenZooms) {
      if (!map.getLayer(id)) {
        writtenZooms.delete(id); // removed (a data layer switched off): added afresh if it comes back
        continue;
      }
      narrowZoomRange(id);
      for (const [property, value] of written.paint) {
        map.setPaintProperty(id, property, moveStops(value, shift));
      }
    }
    map.triggerRepaint();
  }
  let visible = false;

  let hoveredCountry = null;
  let hoveredSubdivision = null;
  let hoveredPast = null; // the version key of the past state under the mouse
  let hoverEvent = null; // the latest mouse move, handled once per frame
  let hoverFrame = 0;
  let subdivisionsAdded = false;
  let timezonesAdded = false;
  let historyShown = null; // the past year's borders currently drawn (null: today's)
  const applied = new Map(); // layer id + what -> last value set, so unchanged filters are never re-sent
  let pinKey = '';
  const placeFilters = {}; // the place-name layers' own filters, before the picked place's name is taken out
  let paddingKey = '';
  let themeKey = '';
  let shadingKey = null;
  let shadingRampKey = '';
  const dataLayers = new Map(); // layer id -> { kind, data, factor, layerIds }

  // ---------------------------------------------------------------- setting up

  function create() {
    if (!ready) {
      // the shapes' tile index: whether the server has the tile file, and its zoom range (null: it hasn't)
      const tileIndex = fetch(absolute('/tiles/divisions.json')).then((r) => (r.ok ? r.json() : null)).catch(() => null);
      ready = Promise.all([loadLibrary(), tileIndex]).then(([lib, index]) => new Promise((resolve) => {
        maplibregl = lib;
        tiled = Boolean(index);
        if (index) {
          divisionZooms = { minzoom: index.minzoom ?? 0, maxzoom: index.maxzoom ?? divisionZooms.maxzoom };
        }
        const t = getTheme();
        map = new maplibregl.Map({
          container,
          style: atLatitudes(baseStyle(t)),
          center: [0, 15],
          zoom: 1.5,
          minZoom: 0,
          maxZoom: MAX_ZOOM,
          maxPitch: 0,
          dragRotate: false,
          pitchWithRotate: false,
          touchPitch: false,
          attributionControl: false,
          renderWorldCopies: false,
        });
        map.touchZoomRotate.disableRotation();
        map.keyboard.disableRotation();
        themeKey = JSON.stringify(t);
        wireEvents();
        map.on('load', () => {
          loaded = true;
          followLatitude(true); // narrows the layers' zoom ranges, which the style opened wide
          resolve(map);
          render();
        });
        if (!tiled) {
          fetch(absolute('/data/countries-50m.json'))
            .then((response) => response.json())
            .then((countries) => whenLoaded(() => map.getSource('borders').setData(borderLines(countries))))
            .catch((err) => console.warn('Globe borders failed to load', err));
        }
      }));
    }
    return ready;
  }

  /** The style with every layer's zooms at the current latitude (atLatitude). */
  function atLatitudes(style) {
    return { ...style, layers: style.layers.map(atLatitude) };
  }

  function baseStyle(t) {
    return {
      version: 8,
      projection: { type: 'globe' },
      sky: { 'atmosphere-blend': 0 },
      glyphs: GLYPHS, // fonts for the labels (places, runways, gates), through this site's /tiles/fonts
      sources: {
        // OpenStreetMap, through this site's /tiles: fetched only once zoomed in far enough for a layer that uses it
        openfreemap: { type: 'vector', tiles: [TILES], minzoom: 0, maxzoom: 14 },
        // promoteId: hover outlines use per-feature state, which (unlike changing a filter) doesn't make
        // MapLibre cut the whole file into tiles again on every mouse move
        // tolerance 0: simplifying Antarctica (its outline runs round the South Pole along 89.999°S) made the
        // shape cross itself in the polar tiles, and wedges of the continent went missing. Unsimplified is ~2.5x
        // the triangles (~130k for the whole globe) and ~85 ms more to cut into tiles: nothing for a GPU.
        ...(tiled
          // countries and regions from this server's tiles (DivisionTiles); hover outlines by feature state on `id`
          ? { divisions: { type: 'vector', tiles: [DIVISION_TILES], ...divisionZooms, promoteId: { countries: 'id', regions: 'id' } } }
          : { countries: { type: 'geojson', data: absolute('/data/countries-50m.json'), tolerance: 0, promoteId: 'code' } }),
        borders: { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3 },
        history: { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3 },
        // the past year's states as shapes, to hover, click and outline them (promoteId: hover by feature state)
        'history-areas': { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3, promoteId: 'key' },
        graticule: { type: 'geojson', data: graticule() },
        // a flight's great-circle route (Flights tool); its airports and plane are HTML markers
        route: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
        // planes near the open airport (Flights tool, live map extras)
        planes: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
        // the picked place's name (syncPin)
        pin: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
        // size-comparison copies (compare.js; syncComparisons)
        compare: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
        'compare-labels': { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
      },
      layers: [
        { id: 'ocean', type: 'background', paint: { 'background-color': oceanColor(t) } },
        { id: 'graticule', type: 'line', source: 'graticule', paint: { 'line-color': t.graticule, 'line-width': 1 } },
        { id: 'country-fill', type: 'fill', ...COUNTRIES(), paint: { 'fill-color': t.land, 'fill-opacity': fadeOut(WORLD_FADE) } },
        // with the tiles, OpenStreetMap's own border lines aren't drawn: the tiles' lines are the same borders
        ...detailLayers(t).filter((l) => !(tiled && l.id.startsWith('detail-border-'))),
        ...(tiled
          ? [
            { id: 'country-border', type: 'line', source: 'divisions', 'source-layer': 'country_lines', filter: ['!', ['has', 'disputed']],
              layout: { 'line-join': 'round' }, paint: { 'line-color': borderColor(t, COUNTRY_INK), 'line-width': BORDER_WIDTH } },
            { id: 'country-border-disputed', type: 'line', source: 'divisions', 'source-layer': 'country_lines', filter: ['has', 'disputed'],
              paint: { 'line-color': borderColor(t, COUNTRY_INK), 'line-width': BORDER_WIDTH, 'line-dasharray': [3, 2] } },
          ]
          : [{ id: 'country-border', type: 'line', source: 'borders', paint: { 'line-color': t.border, 'line-width': 0.75, 'line-opacity': WORLD_FADE } }]),
        // with the timeline in the past, that year's borders replace today's lines
        { id: 'history-border', type: 'line', source: 'history', layout: { visibility: 'none' }, paint: { 'line-color': t.border, 'line-width': 0.9 } },
        // time-zone layers go in here when first switched on (see ensureTimezones)
        { id: 'timezones-anchor', type: 'background', layout: { visibility: 'none' } },
        // subdivision layers go in here when they're first needed (see ensureSubdivisions)
        { id: 'subdivisions-anchor', type: 'background', layout: { visibility: 'none' } },
        { id: 'country-hover', type: 'line', ...COUNTRIES(), paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': hoverHint() } },
        // the selected country's outline in the hover style, while a place inside it is picked
        { id: 'country-context', type: 'line', ...COUNTRIES(), filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': hint(1) } },
        // a surface-coloured halo under the outline keeps it visible on both light and dark fills
        { id: 'country-selected-halo', type: 'line', ...COUNTRIES(), filter: NOTHING, paint: { 'line-color': t.surface, 'line-width': 5, 'line-opacity': hint(1) } },
        { id: 'country-selected', type: 'line', ...COUNTRIES(), filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 2.5, 'line-opacity': hint(1) } },
        { id: 'history-fill', type: 'fill', source: 'history-areas', layout: { visibility: 'none' }, paint: { 'fill-color': 'rgba(0, 0, 0, 0)' } },
        { id: 'history-hover', type: 'line', source: 'history-areas', paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': HOVER_HINT } },
        { id: 'history-selected-halo', type: 'line', source: 'history-areas', filter: NOTHING, paint: { 'line-color': t.surface, 'line-width': 5 } },
        { id: 'history-selected', type: 'line', source: 'history-areas', filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 2.5 } },
        // data layers are inserted under these, so areas < lines < points whatever order they're switched on
        { id: 'anchor-AREAS', type: 'background', layout: { visibility: 'none' } },
        { id: 'anchor-LINES', type: 'background', layout: { visibility: 'none' } },
        { id: 'anchor-POINTS', type: 'background', layout: { visibility: 'none' } },
        // size comparisons: bright copies above the data layers, dragged about (wireEvents)
        { id: 'compare-fill', type: 'fill', source: 'compare', paint: { 'fill-color': ['get', 'color'], 'fill-opacity': 0.55 } },
        { id: 'compare-line', type: 'line', source: 'compare', paint: { 'line-color': ['get', 'color'], 'line-width': 1.5 } },
        { id: 'route-halo', type: 'line', source: 'route', filter: ['!=', ['get', 'walk'], true], paint: { 'line-color': t.surface, 'line-width': 5 } },
        { id: 'route-flown', type: 'line', source: 'route', filter: ['==', ['get', 'flown'], true], paint: { 'line-color': t.travel, 'line-width': 2.5 } },
        { id: 'route-ahead', type: 'line', source: 'route', filter: ['==', ['get', 'flown'], false], paint: { 'line-color': t.travel, 'line-width': 2.5, 'line-dasharray': [2, 2] } },
        // a trip's walk between two gates, dotted (seen at airport scale)
        { id: 'route-walk', type: 'line', source: 'route', filter: ['==', ['get', 'walk'], true], layout: { 'line-cap': 'round' }, paint: { 'line-color': t.travel, 'line-width': 3.5, 'line-dasharray': [0.1, 2] } },
        ...detailLabels(t),
        { id: 'compare-label', type: 'symbol', source: 'compare-labels',
          layout: { 'text-field': ['get', 'label'], 'text-font': ['Noto Sans Bold'], 'text-size': 12, 'text-allow-overlap': true },
          paint: { 'text-color': t.ink, 'text-halo-color': t.surface, 'text-halo-width': 1.75 } },
        // the picked place's name: the cities' style, at every zoom, and placed before the map's own labels
        { id: 'pin-label', type: 'symbol', source: 'pin',
          layout: { 'text-field': ['get', 'label'], 'text-font': ['Noto Sans Bold'], 'text-max-width': 8, 'text-allow-overlap': true,
            'text-size': ['interpolate', ['linear'], ['zoom'], 3, 12, 12, 16] },
          paint: { 'text-color': t.ink, 'text-halo-color': t.surface, 'text-halo-width': 1.5 } },
        { id: 'planes', type: 'symbol', source: 'planes',
          layout: { 'icon-image': ['case', ['get', 'onGround'], 'plane-ground', 'plane'], 'icon-rotate': ['coalesce', ['get', 'track'], 0],
            'icon-rotation-alignment': 'map', 'icon-allow-overlap': true, 'icon-size': 0.5 } },
      ],
    };
  }

  function ensureSubdivisions() {
    if (subdivisionsAdded) {
      return;
    }
    subdivisionsAdded = true;
    const t = getTheme();
    if (!tiled) {
      map.addSource('subdivisions', { type: 'geojson', data: absolute('/data/subdivisions.json'), tolerance: 0.3, promoteId: 'code' });
    }
    const before = 'subdivisions-anchor';
    // an invisible fill so states can be hovered and clicked anywhere inside, not just on their outline
    addLayer({ id: 'subdivision-fill', type: 'fill', ...REGIONS(), paint: { 'fill-color': 'rgba(0, 0, 0, 0)' } }, before);
    addLayer({
      id: 'subdivision-line', type: 'line', ...(tiled ? { source: 'divisions', 'source-layer': 'region_lines' } : REGIONS()),
      paint: {
        'line-color': tiled ? borderColor(t, REGION_INK) : t.border, 'line-width': tiled ? REGION_BORDER_WIDTH : 0.6,
        'line-dasharray': tiled ? [4, 3] : [5, 5], 'line-opacity': fadeOut(WORLD_FADE),
      },
    }, before);
    // a chosen state or region (several pieces for a group like Scotland): one translucent area
    addLayer({ id: 'place-fill', type: 'fill', ...REGIONS(), filter: NOTHING, paint: { 'fill-color': withAlpha(t.select, 0.28), 'fill-opacity': hint(1) } }, before);
    addLayer({ id: 'place-line', type: 'line', ...REGIONS(), filter: NOTHING, paint: { 'line-color': withAlpha(t.select, 0.5), 'line-width': 0.6, 'line-opacity': hint(1) } }, before);
    addLayer({
      id: 'subdivision-hover', type: 'line', ...REGIONS(),
      paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': hoverHint() },
    }, 'country-selected-halo');
  }

  function whenLoaded(callback) {
    if (loaded) {
      callback();
    }
    else {
      map.once('load', callback);
    }
  }

  /** Time zones: every other zone faintly tinted so the bands read, with dashed edges (as on the flat map). */
  function ensureTimezones() {
    if (timezonesAdded) {
      return;
    }
    timezonesAdded = true;
    const t = getTheme();
    map.addSource('timezones', { type: 'geojson', data: absolute('/data/timezones.json'), tolerance: 0.3 });
    addLayer({
      id: 'zone-fill', type: 'fill', source: 'timezones',
      paint: { 'fill-color': t.select, 'fill-opacity': ['case', ['!=', ['%', ['floor', ['get', 'zone']], 2], 0], 0.07, 0] },
    }, 'timezones-anchor');
    addLayer({
      id: 'zone-line', type: 'line', source: 'timezones',
      paint: { 'line-color': withAlpha(t.select, 0.35), 'line-width': 0.8, 'line-dasharray': [4, 4] },
    }, 'timezones-anchor');
  }

  // ---------------------------------------------------------------- keeping up with main.js

  function render() {
    if (visible && loaded && !frame) {
      frame = requestAnimationFrame(sync);
    }
  }

  /** Calls `set` only when the value differs from the last one sent for this key. */
  function once(key, value, set) {
    const text = JSON.stringify(value);
    if (applied.get(key) !== text) {
      applied.set(key, text);
      set();
    }
  }

  function setVisibility(id, on) {
    if (map.getLayer(id)) {
      once(`${id}|visibility`, on, () => map.setLayoutProperty(id, 'visibility', on ? 'visible' : 'none'));
    }
  }

  /** Filters only change with the selection: changing one makes MapLibre re-cut that source's tiles. */
  function setFilter(id, filter) {
    if (map.getLayer(id)) {
      once(`${id}|filter`, filter, () => map.setFilter(id, filter));
    }
  }

  function sync() {
    frame = 0;
    if (!loaded) {
      return;
    }
    const t = getTheme();
    const key = JSON.stringify(t);
    if (key !== themeKey) {
      themeKey = key;
      applyTheme(t);
    }
    syncPadding(!map.isMoving());

    const base = getBase();
    setVisibility('graticule', base.grid);
    // OpenStreetMap's airport names belong to the Airports layer: shown only while it's switched on
    setVisibility('detail-airport-label', getLayers().some((l) => l.descriptor.id === 'airports'));
    const history = getHistory?.() || null;
    if (history !== historyShown) {
      historyShown = history;
      map.getSource('history').setData(history ? borderLines({ features: history }) : { type: 'FeatureCollection', features: [] });
      map.getSource('history-areas').setData({ type: 'FeatureCollection', features: history || [] });
      hoveredPast = null;
    }
    setVisibility('country-border', base.borders && !history);
    setVisibility('country-border-disputed', base.borders && !history);
    setVisibility('history-border', base.borders && Boolean(history));
    setVisibility('history-fill', Boolean(history));
    const pastKey = history ? getSelectedPast?.() : null;
    setFilter('history-selected', pastKey ? ['==', ['get', 'key'], pastKey] : NOTHING);
    setFilter('history-selected-halo', pastKey ? ['==', ['get', 'key'], pastKey] : NOTHING);
    if (base.timezones) {
      ensureTimezones();
    }
    if (timezonesAdded) {
      setVisibility('zone-fill', base.timezones);
      setVisibility('zone-line', base.timezones);
    }
    const places = getSelectedPlaces();
    if (base.subdivisions || places.length) {
      ensureSubdivisions();
    }
    if (subdivisionsAdded) {
      setVisibility('subdivision-fill', base.subdivisions);
      setVisibility('subdivision-line', base.subdivisions);
      const chosen = places.length ? ['in', REGION_CODE(), ['literal', places]] : NOTHING;
      setFilter('place-fill', chosen);
      setFilter('place-line', chosen);
    }

    syncShading(t);

    const selected = getSelected();
    const byCode = (code) => (code ? ['==', ['get', 'code'], code] : NOTHING);
    // with a place chosen inside the country, the country's own outline steps back to the hover style
    setFilter('country-selected', places.length ? NOTHING : byCode(selected));
    setFilter('country-selected-halo', places.length ? NOTHING : byCode(selected));
    setFilter('country-context', places.length ? byCode(selected) : NOTHING);

    syncPin();
    syncComparisons();
    syncRoute();
    syncPlanes(t);
    syncDataLayers(t);
  }

  /** Longitudes made continuous (179 then 181, not 179 then -179), so MapLibre draws a crossing the short way. */
  function unwrap(path) {
    const out = [];
    for (const [lon, lat] of path || []) {
      const prev = out.at(-1);
      let l = lon;
      while (prev && l - prev[0] > 180) {
        l -= 360;
      }
      while (prev && prev[0] - l > 180) {
        l += 360;
      }
      out.push([l, lat]);
    }
    return out;
  }

  /** A plane icon pointing north (icon-rotate turns it to the heading): gold in the air, grey on the ground. */
  function planeImage(color, t) {
    const size = 64;
    const canvas = document.createElement('canvas');
    canvas.width = size;
    canvas.height = size;
    const g = canvas.getContext('2d');
    g.translate(size / 2, size / 2);
    g.rotate(-Math.PI / 2); // the ✈ glyph points east
    g.font = '44px system-ui, "Segoe UI Symbol", sans-serif';
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    g.lineWidth = 6;
    g.strokeStyle = t.surface;
    g.strokeText('✈', 0, 0);
    g.fillStyle = color;
    g.fillText('✈', 0, 0);
    return g.getImageData(0, 0, size, size);
  }

  function ensurePlaneImages(t) {
    for (const [id, color] of [['plane', t.travel], ['plane-ground', withAlpha(t.ink, 0.55)]]) {
      const image = planeImage(color, t);
      if (map.hasImage(id)) {
        map.updateImage(id, image);
      }
      else {
        map.addImage(id, image, { pixelRatio: 2 });
      }
    }
  }

  let planesKey = '';
  function syncPlanes(t) {
    const list = getPlanes?.() || [];
    const key = JSON.stringify(list.map((p) => [p.callsign, p.position.lon, p.position.lat, p.position.track]));
    if (key === planesKey) {
      return;
    }
    planesKey = key;
    ensurePlaneImages(t);
    map.getSource('planes').setData({
      type: 'FeatureCollection',
      features: list.map((p) => ({
        type: 'Feature',
        properties: { callsign: p.callsign || '', track: p.position.track ?? 0, onGround: Boolean(p.position.onGround) },
        geometry: { type: 'Point', coordinates: [p.position.lon, p.position.lat] },
      })),
    });
  }

  let routeKey = '';
  let routeMarkers = [];

  /** The flight from main.js (getRoute): the line as GeoJSON, its airports and plane as HTML markers like the pin. */
  function syncRoute() {
    const flight = getRoute?.() || null;
    const key = flight ? JSON.stringify(flight) : '';
    if (key === routeKey) {
      return;
    }
    routeKey = key;
    routeMarkers.forEach((m) => m.remove());
    routeMarkers = [];
    const features = [];
    if (flight) {
      const flown = unwrap(flight.flown);
      // the part ahead starts where the part flown ends, in the same run of longitudes
      const ahead = unwrap([...(flown.length ? [flown.at(-1)] : []), ...(flight.ahead || [])]);
      // a trip's other legs: flown ones solid, the rest dashed
      const lines = [[flown, true], [ahead, false], ...(flight.done || []).map((p) => [unwrap(p), true]),
        ...(flight.others || []).map((p) => [unwrap(p), false])];
      for (const [coords, isFlown] of lines) {
        if (coords.length > 1) {
          features.push({ type: 'Feature', properties: { flown: isFlown }, geometry: { type: 'LineString', coordinates: coords } });
        }
      }
      for (const path of flight.walks || []) {
        if (path.length > 1) {
          features.push({ type: 'Feature', properties: { walk: true }, geometry: { type: 'LineString', coordinates: path } });
        }
      }
      for (const end of flight.ends) {
        const element = document.createElement('div');
        element.className = 'globe-pin route-end';
        const label = document.createElement('span');
        label.textContent = end.label;
        element.append(document.createElement('i'), label);
        routeMarkers.push(new maplibregl.Marker({ element, anchor: 'center' }).setLngLat(end.lonLat).addTo(map));
      }
      if (flight.plane) {
        const element = document.createElement('div');
        element.className = 'route-plane';
        element.textContent = '✈';
        element.style.transform = `rotate(${(flight.plane.track ?? 90) - 90}deg)`;
        const holder = document.createElement('div');
        holder.append(element);
        routeMarkers.push(new maplibregl.Marker({ element: holder, anchor: 'center' }).setLngLat(flight.plane.lonLat).addTo(map));
      }
    }
    map.getSource('route').setData({ type: 'FeatureCollection', features });
  }

  /** Country shading: one colour per ISO code, as a single match expression. */
  function syncShading(t) {
    const shading = getShading();
    const ramp = shading?.ramp || t.ramp; // the layer's own colours, if the visitor picked one
    const key = shading ? shading.values : null;
    if (key === shadingKey && ramp.join() === shadingRampKey) {
      return;
    }
    shadingKey = key;
    shadingRampKey = ramp.join();
    const colors = new Map();
    if (shading) {
      for (const [iso, props] of shading.values) {
        if (iso && typeof props.value === 'number') {
          colors.set(String(iso), rampColor(props.value, shading.legend, ramp));
        }
      }
    }
    const pairs = [...colors].flat();
    setPaint('country-fill', 'fill-color', pairs.length ? ['match', ISO(), ...pairs, t.land] : t.land);
    setPaint('country-fill', 'fill-opacity', pairs.length ? WORLD_FADE_SHADED : fadeOut(WORLD_FADE));
  }

  function syncPadding(animate) {
    const padding = getPadding();
    const key = JSON.stringify(padding);
    if (key === paddingKey) {
      return;
    }
    paddingKey = key;
    if (animate) {
      map.easeTo({ padding, duration: 300 });
    }
    else {
      map.setPadding(padding);
    }
  }

  let comparisonsKey = '';

  /** The size-comparison copies from main.js: already moved, with continuous longitudes (the globe draws those as they are). */
  function syncComparisons() {
    const items = getComparisons();
    const key = JSON.stringify(items.map((c) => [c.id, c.color, c.label, c.labelAt]));
    if (key === comparisonsKey) {
      return;
    }
    comparisonsKey = key;
    map.getSource('compare').setData({
      type: 'FeatureCollection',
      features: items.map((c) => ({ type: 'Feature', properties: { id: c.id, color: c.color }, geometry: { type: 'MultiPolygon', coordinates: c.polygons } })),
    });
    map.getSource('compare-labels').setData({
      type: 'FeatureCollection',
      features: items.map((c) => ({ type: 'Feature', properties: { label: c.label }, geometry: { type: 'Point', coordinates: c.labelAt } })),
    });
  }

  /**
   * The picked place's name, drawn as one of the map's own place names (no extra pin: the user's call,
   * 2026-12-01) and kept at every zoom while it's picked. The map's label of the same name is hidden meanwhile,
   * so the name never appears twice.
   */
  function syncPin() {
    const pin = getPin();
    const key = pin ? `${pin.lonLat}|${pin.label}` : '';
    if (key === pinKey) {
      return;
    }
    pinKey = key;
    map.getSource('pin').setData({
      type: 'FeatureCollection',
      features: pin ? [{ type: 'Feature', properties: { label: pin.label }, geometry: { type: 'Point', coordinates: pin.lonLat } }] : [],
    });
    for (const id of PLACE_LABELS) {
      if (map.getLayer(id)) {
        placeFilters[id] = placeFilters[id] || map.getFilter(id);
        setFilter(id, pin ? ['all', placeFilters[id], ['!=', PLACE_NAME, pin.label]] : placeFilters[id]);
      }
    }
  }

  /** The marker size, fill density or line width each feature needs, worked out as the flat map does. */
  function annotate(kind, data, factor) {
    const legend = data.legend || { min: 0, max: 1 };
    const features = [];
    for (const f of data.features) {
      if (!f.geometry) {
        continue;
      }
      const extra = {};
      if (kind === 'POINTS') {
        extra._r = Math.max(3, radiusFor(f.properties.value, legend, factor) * (MARKER_SIZE[f.properties.marker] || 1));
        extra._sort = -extra._r; // big markers underneath, small ones on top
      }
      else if (kind === 'AREAS') {
        const step = areaStep(f.properties.value, legend);
        extra._a = AREA_ALPHAS[step];
        extra._sort = step; // denser (higher-value) shapes on top of fainter ones
      }
      else if (kind === 'LINES') {
        extra._w = 1 + scale(f.properties.value, legend) * 4;
      }
      features.push({ type: 'Feature', geometry: f.geometry, properties: { ...f.properties, ...extra } });
    }
    return { type: 'FeatureCollection', features };
  }

  /** Adds (or, after a theme change, redraws) the marker images a point layer uses. */
  /** A layer's marker image (triangle, square, diamond) in its colours: one per layer, as layers can be recoloured. */
  function setMarkerImage(id, shape, t) {
    const { image, pixelRatio } = markerImage(shape, t);
    const name = `marker-${shape}-${id}`;
    if (map.hasImage(name)) {
      map.updateImage(name, image);
    }
    else {
      map.addImage(name, image, { pixelRatio });
    }
    return name;
  }

  /** Paints a data layer in its colours (the theme's, or the layer's own the visitor picked). */
  function recolorDataLayer(id, entry, t) {
    const paint = (layerId, property, value) => map.getLayer(layerId) && setPaint(layerId, property, value);
    const source = `data:${id}`;
    if (entry.kind === 'AREAS') {
      paint(`${source}:fill`, 'fill-color', t.areas);
      paint(`${source}:line`, 'line-color', withAlpha(t.areas, 0.9));
    }
    else if (entry.kind === 'LINES') {
      paint(`${source}:line`, 'line-color', withAlpha(t.lines, 0.85));
    }
    else if (entry.marker !== 'circle') {
      setMarkerImage(id, entry.marker, t); // drawn images: redrawn in the new colours
    }
    else {
      paint(`${source}:points`, 'circle-color', t.points);
      paint(`${source}:points`, 'circle-stroke-color', t.surface);
    }
  }

  function addDataLayer(id, kind, t, marker = 'circle') {
    const source = `data:${id}`;
    const before = `anchor-${kind}`;
    const ids = [];
    if (kind === 'AREAS') {
      addLayer({
        id: `${source}:fill`, type: 'fill', source, layout: { 'fill-sort-key': ['get', '_sort'] },
        paint: { 'fill-color': t.areas, 'fill-opacity': ['get', '_a'] },
      }, before);
      addLayer({ id: `${source}:line`, type: 'line', source, paint: { 'line-color': withAlpha(t.areas, 0.9), 'line-width': 1.25 } }, before);
      ids.push(`${source}:fill`, `${source}:line`);
    }
    else if (kind === 'LINES') {
      addLayer({ id: `${source}:line`, type: 'line', source, paint: { 'line-color': withAlpha(t.lines, 0.85), 'line-width': ['get', '_w'] } }, before);
      ids.push(`${source}:line`);
    }
    else if (kind === 'POINTS' && marker !== 'circle') {
      // triangles and squares: images scaled to each feature's size (MapLibre's circles can't take other shapes)
      const image = setMarkerImage(id, marker, t);
      addLayer({
        id: `${source}:points`, type: 'symbol', source,
        layout: {
          'icon-image': image,
          'icon-size': ['/', ['get', '_r'], ICON_RADIUS],
          'icon-allow-overlap': true,
          'icon-ignore-placement': true,
          'symbol-sort-key': ['get', '_sort'],
        },
      }, before);
      ids.push(`${source}:points`);
    }
    else if (kind === 'POINTS') {
      addLayer({
        id: `${source}:points`, type: 'circle', source, layout: { 'circle-sort-key': ['get', '_sort'] },
        paint: {
          'circle-radius': ['get', '_r'],
          'circle-color': t.points,
          'circle-opacity': 0.78,
          'circle-stroke-color': t.surface, // a ring separates overlapping markers
          'circle-stroke-width': 1.5,
        },
      }, before);
      ids.push(`${source}:points`);
    }
    return ids;
  }

  function syncDataLayers(t) {
    const wanted = new Map(getLayers().filter((l) => KIND_ORDER.includes(l.descriptor.kind)).map((l) => [l.descriptor.id, l]));
    for (const [id, entry] of dataLayers) {
      if (!wanted.has(id)) {
        entry.layerIds.forEach((layerId) => map.removeLayer(layerId));
        map.removeSource(`data:${id}`);
        if (map.hasImage(`marker-${entry.marker}-${id}`)) {
          map.removeImage(`marker-${entry.marker}-${id}`);
        }
        dataLayers.delete(id);
      }
    }
    const factor = markerScale();
    for (const [id, { descriptor, data, palette }] of wanted) {
      const colors = palette || t;
      const colorKey = [colors.points, colors.lines, colors.areas, colors.travel, colors.surface].join();
      let entry = dataLayers.get(id);
      if (!entry) {
        map.addSource(`data:${id}`, { type: 'geojson', data: annotate(descriptor.kind, data, factor) });
        const marker = MARKER_SIZE[data.features[0]?.properties?.marker] ? data.features[0].properties.marker : 'circle';
        entry = { kind: descriptor.kind, data, factor, marker, colorKey, layerIds: addDataLayer(id, descriptor.kind, colors, marker) };
        dataLayers.set(id, entry);
      }
      else if (entry.data !== data || entry.factor !== factor) {
        map.getSource(`data:${id}`).setData(annotate(descriptor.kind, data, factor));
        entry.data = data;
        entry.factor = factor;
      }
      if (entry.colorKey !== colorKey) {
        // recoloured from its legend, reset, or the theme changed
        entry.colorKey = colorKey;
        recolorDataLayer(id, entry, colors);
      }
    }
  }

  function applyTheme(t) {
    const paint = (id, property, value) => map.getLayer(id) && setPaint(id, property, value);
    paint('ocean', 'background-color', oceanColor(t));
    paint('graticule', 'line-color', t.graticule);
    paint('country-border', 'line-color', tiled ? borderColor(t, COUNTRY_INK) : t.border);
    paint('country-border-disputed', 'line-color', borderColor(t, COUNTRY_INK));
    paint('history-border', 'line-color', t.border);
    paint('history-hover', 'line-color', t.select);
    paint('history-selected-halo', 'line-color', t.surface);
    paint('history-selected', 'line-color', t.select);
    paint('zone-fill', 'fill-color', t.select);
    paint('zone-line', 'line-color', withAlpha(t.select, 0.35));
    paint('country-hover', 'line-color', t.select);
    paint('country-context', 'line-color', t.select);
    paint('country-selected-halo', 'line-color', t.surface);
    paint('country-selected', 'line-color', t.select);
    paint('subdivision-line', 'line-color', tiled ? borderColor(t, REGION_INK) : t.border);
    paint('place-fill', 'fill-color', withAlpha(t.select, 0.28));
    paint('place-line', 'line-color', withAlpha(t.select, 0.5));
    paint('subdivision-hover', 'line-color', t.select);
    // the close-up layers take the new colours by being rebuilt
    for (const layer of [...detailLayers(t), ...detailLabels(t)]) {
      for (const [property, value] of Object.entries(layer.paint || {})) {
        paint(layer.id, property, value);
      }
    }
    if (map.hasImage('plane')) {
      ensurePlaneImages(t);
    }
    paint('compare-label', 'text-color', t.ink);
    paint('compare-label', 'text-halo-color', t.surface);
    paint('pin-label', 'text-color', t.ink);
    paint('pin-label', 'text-halo-color', t.surface);
    paint('route-halo', 'line-color', t.surface);
    paint('route-flown', 'line-color', t.travel);
    paint('route-ahead', 'line-color', t.travel);
    paint('route-walk', 'line-color', t.travel);
    for (const entry of dataLayers.values()) {
      entry.colorKey = null; // recoloured by syncDataLayers, each in its own palette from main.js
    }
    shadingKey = undefined; // recolour the shading with the new ramp
  }

  // ---------------------------------------------------------------- hover and click

  function layerIdsOf(kind) {
    return [...dataLayers.entries()].filter(([, e]) => e.kind === kind).flatMap(([, e]) => e.layerIds);
  }

  function dataLayerIdOf(feature) {
    return feature.layer.id.split(':')[1];
  }

  /** What's under a screen point, in the flat map's order: markers, lines, areas, states, countries. */
  function hitAt(point) {
    const near = [[point.x - 5, point.y - 5], [point.x + 5, point.y + 5]];
    // a size-comparison copy is drawn on top of everything it covers: it comes first (and is dragged, not picked)
    const copy = map.getLayer('compare-fill') ? map.queryRenderedFeatures(point, { layers: ['compare-fill'] })[0] : null;
    if (copy) {
      return { type: 'compare', properties: { id: copy.properties.id }, lonLat: map.unproject(point).toArray() };
    }
    // planes near the open airport come first: hover shows the callsign, a click opens that flight
    const plane = map.getLayer('planes')
      ? map.queryRenderedFeatures([[point.x - 9, point.y - 9], [point.x + 9, point.y + 9]], { layers: ['planes'] })[0]
      : null;
    if (plane) {
      return { type: 'plane', properties: plane.properties, lonLat: plane.geometry.coordinates };
    }
    const points = layerIdsOf('POINTS');
    if (points.length) {
      const found = map.queryRenderedFeatures(near, { layers: points });
      if (found.length) {
        const distance = (f) => {
          const p = map.project(f.geometry.coordinates);
          return Math.hypot(p.x - point.x, p.y - point.y);
        };
        const f = found.reduce((a, b) => (distance(b) < distance(a) ? b : a));
        return { type: 'feature', layerId: dataLayerIdOf(f), properties: f.properties, lonLat: f.geometry.coordinates };
      }
    }
    const label = labelAt(point);
    if (label) {
      return label;
    }
    const lonLat = map.unproject(point).toArray();
    for (const [ids, box] of [[layerIdsOf('LINES'), near], [layerIdsOf('AREAS').filter((id) => id.endsWith(':fill')), point]]) {
      if (ids.length) {
        const found = map.queryRenderedFeatures(box, { layers: ids });
        if (found.length) {
          return { type: 'feature', layerId: dataLayerIdOf(found[0]), properties: found[0].properties, lonLat };
        }
      }
    }
    if (subdivisionsAdded && getBase().subdivisions) {
      const found = map.queryRenderedFeatures(point, { layers: ['subdivision-fill'] })[0];
      if (found) {
        const p = found.properties;
        if (!tiled) {
          return { type: 'subdivision', properties: p, hoverId: p.code, lonLat };
        }
        // in the flat map's terms ("type" there is the tiles' "kind": state, province...)
        const type = p.kind ? p.kind.charAt(0).toUpperCase() + p.kind.slice(1) : 'Region';
        const properties = { code: p.code, name: p.name, type, iso: p.iso, wikidata: p.wikidata };
        return { type: 'subdivision', properties, hoverId: found.id, lonLat };
      }
    }
    if (historyShown) {
      // on a past year, the states of that year are what's picked, not today's countries
      const past = map.queryRenderedFeatures(point, { layers: ['history-fill'] });
      if (past.length) {
        return { type: 'past', properties: past[0].properties, lonLat };
      }
    }
    const country = countryAt(point, lonLat);
    if (country) {
      return country;
    }
    // open sea, if the point is on the globe at all (not in the space around it)
    const back = map.project(lonLat);
    return Math.hypot(back.x - point.x, back.y - point.y) < 1 ? { type: 'sea', properties: {}, lonLat } : null;
  }

  /**
   * The country under a screen point, as the app knows it ({ code, iso, name }); null where there's none, or
   * where the tiles have land the app's list of countries doesn't (a disputed area it leaves out).
   */
  function countryAt(point, lonLat) {
    const found = map.queryRenderedFeatures(point, { layers: ['country-fill'] })[0];
    if (!found) {
      return null;
    }
    const p = found.properties;
    if (!tiled) {
      return { type: 'country', properties: p, hoverId: p.code, lonLat };
    }
    return p.code ? { type: 'country', properties: { code: p.code, iso: p.code, name: p.name }, hoverId: found.id, lonLat } : null;
  }

  /**
   * A city, town or airport name under the point, once the close-up map has taken over (BASE_ZOOM) and while
   * states and provinces are off (with them on, a click picks the state, as everywhere else). Airports count
   * only when the app has a card for them (OurAirports' scheduled-service list, not every airstrip OSM names).
   */
  function labelAt(point) {
    if (distanceZoom() < BASE_ZOOM || getBase().subdivisions) {
      return null;
    }
    const box = [[point.x - 3, point.y - 3], [point.x + 3, point.y + 3]];
    const layers = [AIRPORT_LABEL, ...PLACE_LABELS].filter((id) => map.getLayer(id));
    for (const f of map.queryRenderedFeatures(box, { layers })) {
      const p = f.properties;
      const name = p['name:en'] || p.name;
      if (!name) {
        continue;
      }
      if (f.layer.id === AIRPORT_LABEL) {
        const code = airportCode?.(p.icao, p.iata);
        if (code) {
          return { type: 'airport', properties: { name, code, iata: p.iata, icao: p.icao }, lonLat: f.geometry.coordinates };
        }
        continue;
      }
      // the country it's in, from the shapes the globe draws (a town needs its country for the card)
      const country = countryAt(map.project(f.geometry.coordinates), f.geometry.coordinates);
      return {
        type: 'town',
        properties: { name, localName: p.name, kind: p.class, code: country?.properties.code, iso: country?.properties.iso },
        lonLat: f.geometry.coordinates,
      };
    }
    return null;
  }

  /** Moves the hover outline: per-feature state, so nothing has to be re-cut or re-filtered. */
  function setHovered(country, subdivision, past = null) {
    if (past !== hoveredPast) {
      if (hoveredPast) {
        map.setFeatureState({ source: 'history-areas', id: hoveredPast }, { hover: false });
      }
      if (past && past !== getSelectedPast?.()) {
        map.setFeatureState({ source: 'history-areas', id: past }, { hover: true });
      }
      hoveredPast = past;
    }
    const outlineCountry = country && !subdivision ? country : null;
    if (outlineCountry !== hoveredCountry) {
      if (hoveredCountry) {
        map.setFeatureState(countryState(hoveredCountry), { hover: false });
      }
      if (outlineCountry) {
        map.setFeatureState(countryState(outlineCountry), { hover: true });
      }
      hoveredCountry = outlineCountry;
    }
    if (subdivision !== hoveredSubdivision && subdivisionsAdded) {
      if (hoveredSubdivision) {
        map.setFeatureState(regionState(hoveredSubdivision), { hover: false });
      }
      if (subdivision) {
        map.setFeatureState(regionState(subdivision), { hover: true });
      }
      hoveredSubdivision = subdivision;
    }
  }

  function hover() {
    hoverFrame = 0;
    const event = hoverEvent;
    if (!event || !loaded) {
      return;
    }
    let hit = hitAt(event.point);
    if (distanceZoom() >= DETAIL_ZOOM && !PICKABLE_CLOSE_IN.includes(hit?.type)) {
      hit = null; // close in, the ground isn't the country: no outline or tooltip (clicks ignore it too)
    }
    map.getCanvas().style.cursor = hit?.type === 'compare' ? 'grab' : hit && hit.type !== 'sea' ? 'pointer' : '';
    // the selected country already has its outline: no hover outline over it
    const country = hit?.type === 'country' && hit.properties.code !== getSelected() ? hit.hoverId : null;
    setHovered(country, hit?.type === 'subdivision' ? hit.hoverId : null, hit?.type === 'past' ? hit.properties.key : null);
    if (hit) {
      onHover(hit, event.originalEvent.clientX, event.originalEvent.clientY);
    }
    else {
      onLeave();
    }
  }

  function wireEvents() {
    map.on('mousemove', (event) => {
      if (event.originalEvent.buttons) {
        return; // dragging
      }
      // a mouse can report moves faster than the screen redraws: look up what's underneath once per frame
      hoverEvent = event;
      hoverFrame = hoverFrame || requestAnimationFrame(hover);
    });
    map.on('mouseout', () => {
      hoverEvent = null;
      setHovered(null, null);
      onLeave();
    });
    map.on('dragstart', () => {
      setHovered(null, null);
      onLeave();
    });
    // a click waits a moment, so a double-click (zoom in) doesn't also select the country under it
    let clickTimer = 0;
    map.on('click', (event) => {
      clearTimeout(clickTimer);
      const hit = hitAt(event.point);
      if (distanceZoom() >= DETAIL_ZOOM && !PICKABLE_CLOSE_IN.includes(hit?.type)) {
        return; // close in, a click on the ground isn't a request for the whole country (or to close the card)
      }
      const { clientX, clientY } = event.originalEvent;
      clickTimer = setTimeout(() => onClick(hit, clientX, clientY), 250);
    });
    map.on('dblclick', () => clearTimeout(clickTimer));

    // dragging a size-comparison copy: held, the map doesn't pan; each move goes to main.js as a change of
    // longitude and latitude (compare.js moves the copy over the sphere)
    let dragging = null;
    const startDrag = (event) => {
      const copy = event.features?.[0];
      if (!copy) {
        return;
      }
      event.preventDefault(); // no panning while a copy is held
      dragging = { id: copy.properties.id, last: event.lngLat.toArray() };
      map.getCanvas().style.cursor = 'grabbing';
      onLeave();
    };
    const drag = (event) => {
      if (!dragging) {
        return;
      }
      const now = event.lngLat.toArray();
      let dLon = now[0] - dragging.last[0];
      dLon -= 360 * Math.round(dLon / 360); // across the 180° meridian, the short way
      onCompareDrag?.(dragging.id, [dLon, now[1] - dragging.last[1]]);
      dragging.last = now;
    };
    const endDrag = () => {
      if (dragging) {
        dragging = null;
        map.getCanvas().style.cursor = '';
        onCompareDragEnd?.();
      }
    };
    map.on('mousedown', 'compare-fill', startDrag);
    map.on('touchstart', 'compare-fill', (event) => {
      if (event.points.length === 1) {
        startDrag(event);
      }
    });
    map.on('mousemove', drag);
    map.on('touchmove', drag);
    map.on('mouseup', endDrag);
    map.on('touchend', endDrag);
    map.on('touchcancel', endDrag);
    map.on('move', () => {
      if (loaded) {
        followLatitude();
      }
      onMove?.();
    });
    map.on('resize', render); // e.g. a phone turned sideways: the clear part of the screen changes
    map.on('moveend', () => onViewChange?.(viewNow()));
  }

  // ---------------------------------------------------------------- the view

  /** Metres of ground one pixel covers at the middle of the view, measured rather than assumed. */
  function metresPerPixel() {
    const p = map.project(map.getCenter());
    return map.unproject([p.x - 1, p.y]).distanceTo(map.unproject([p.x + 1, p.y])) / 2;
  }

  /** The zoom level at which one pixel covers `mpp` metres at latitude `lat`, calibrated against the current view. */
  function zoomFor(lat, mpp) {
    const centre = map.getCenter();
    const nominal = (z, latitude) => (EARTH_CIRCUMFERENCE * Math.cos((latitude * Math.PI) / 180)) / (TILE_SIZE * 2 ** z);
    const k = metresPerPixel() / nominal(map.getZoom(), centre.lat) || 1;
    const z = Math.log2((k * EARTH_CIRCUMFERENCE * Math.cos((lat * Math.PI) / 180)) / (TILE_SIZE * mpp));
    return Math.min(MAX_ZOOM, Math.max(0, z));
  }

  function viewNow() {
    return map && loaded ? { center: map.getCenter().toArray(), metresPerPixel: metresPerPixel() } : null;
  }

  return {
    render,

    /** Whether countries and regions come from the server's Overture tiles (for the credits line). */
    usesDivisionTiles: () => tiled,

    /** Shows or hides the globe; the first time, loads MapLibre and builds the map. */
    async setVisible(value) {
      visible = value;
      container.hidden = !value;
      if (value) {
        await create();
        map.resize();
        render();
      }
    },

    /** Where the globe is looking and its ground scale (null until it has loaded). */
    view: viewNow,

    /**
     * Looks at a place at a ground scale (metres per pixel), without animating. The flat map's whole-world
     * view would make a small globe, so the globe is never smaller than most of the clear part of the screen.
     */
    async lookAt(lonLat, mpp) {
      await create();
      syncPadding(false);
      const { top, right, bottom, left } = getPadding();
      const clear = Math.min(container.clientWidth - left - right, container.clientHeight - top - bottom);
      const wholeGlobe = EARTH_RADIUS / (0.45 * Math.max(200, clear)); // metres per pixel for that radius
      // the flat map may not have a size yet (e.g. a 3D link opening in a background tab): show the whole globe
      const valid = lonLat.every(Number.isFinite) && Number.isFinite(mpp);
      const center = valid ? lonLat : [0, 15];
      map.jumpTo({ center, zoom: zoomFor(center[1], valid ? Math.min(mpp, wholeGlobe) : wholeGlobe) });
    },

    /** Flies to a place at a ground scale (metres per pixel). */
    async flyTo(lonLat, mpp) {
      await create();
      if (!lonLat.every(Number.isFinite) || !Number.isFinite(mpp)) {
        return;
      }
      syncPadding(false);
      map.flyTo({ center: lonLat, zoom: zoomFor(lonLat[1], mpp), duration: FLY_MS, essential: true });
    },

    zoomBy(factor) {
      map?.easeTo({ zoom: map.getZoom() + Math.log2(factor), duration: 250 });
    },

    /** Screen position of a place, or null when it's on the far side of the globe or the globe isn't showing. */
    project(lonLat) {
      if (!map || !loaded || !visible) {
        return null;
      }
      const p = map.project(lonLat);
      const back = map.unproject(p);
      const dLon = Math.abs(((back.lng - lonLat[0] + 540) % 360) - 180);
      if (dLon > 0.01 || Math.abs(back.lat - lonLat[1]) > 0.01) {
        return null;
      }
      const box = container.getBoundingClientRect();
      return [box.left + p.x, box.top + p.y];
    },
  };
}
