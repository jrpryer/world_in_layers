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
import { radiusFor, areaStep, AREA_ALPHAS, scale, rampColor, MARKER_SIZE } from './renderers.js';
import { withAlpha } from './theme.js';

const SCRIPT = '/webjars/maplibre-gl/dist/maplibre-gl.js';
const STYLESHEET = '/webjars/maplibre-gl/dist/maplibre-gl.css';
const EARTH_CIRCUMFERENCE = 40075016.686; // metres at the equator
const EARTH_RADIUS = 6371008.8; // metres
const TILE_SIZE = 512;
const MAX_ZOOM = 9;
const FLY_MS = 1100;
const NOTHING = ['==', ['get', 'code'], '\u0000']; // a filter no feature matches
const HOVERED = ['case', ['boolean', ['feature-state', 'hover'], false], 1, 0]; // shown only for the hovered shape
const KIND_ORDER = ['AREAS', 'LINES', 'POINTS']; // drawn bottom to top, as on the flat map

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

/** A triangle or square marker as an image, in the points colour with a surface-coloured ring (as on the flat map). */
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
  const start = shape === 'triangle' ? -Math.PI / 2 : -Math.PI / 4; // point up; square sides level
  g.beginPath();
  for (let i = 0; i < corners; i++) {
    const a = start + (i * 2 * Math.PI) / corners;
    g.lineTo(c + r * Math.cos(a), c + r * Math.sin(a) + (shape === 'triangle' ? r * 0.2 : 0));
  }
  g.closePath();
  g.fillStyle = withAlpha(t.points, 0.78);
  g.fill();
  g.lineWidth = 1.5 * ratio;
  g.strokeStyle = t.surface;
  g.stroke();
  return { image: g.getImageData(0, 0, size, size), pixelRatio: ratio };
}

export function createGlobe({
  container, getTheme, getLayers, getShading, getSelected, getSelectedPlaces, getPin, getBase, getPadding, getHistory, getSelectedPast,
  markerScale, onHover, onLeave, onClick, onMove, onViewChange,
}) {
  let maplibregl = null;
  let map = null;
  let ready = null; // resolves once the map and its base layers exist
  let loaded = false;
  let frame = 0;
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
  let pinMarker = null;
  let pinKey = '';
  let paddingKey = '';
  let themeKey = '';
  let shadingKey = null;
  const dataLayers = new Map(); // layer id -> { kind, data, factor, layerIds }

  // ---------------------------------------------------------------- setting up

  function create() {
    if (!ready) {
      ready = loadLibrary().then((lib) => new Promise((resolve) => {
        maplibregl = lib;
        const t = getTheme();
        map = new maplibregl.Map({
          container,
          style: baseStyle(t),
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
          resolve(map);
          render();
        });
        fetch(absolute('/data/countries-50m.json'))
          .then((response) => response.json())
          .then((countries) => whenLoaded(() => map.getSource('borders').setData(borderLines(countries))))
          .catch((err) => console.warn('Globe borders failed to load', err));
      }));
    }
    return ready;
  }

  function baseStyle(t) {
    return {
      version: 8,
      projection: { type: 'globe' },
      sky: { 'atmosphere-blend': 0 },
      sources: {
        // promoteId: hover outlines use per-feature state, which (unlike changing a filter) doesn't make
        // MapLibre cut the whole file into tiles again on every mouse move
        countries: { type: 'geojson', data: absolute('/data/countries-50m.json'), tolerance: 0.3, promoteId: 'code' },
        borders: { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3 },
        history: { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3 },
        // the past year's states as shapes, to hover, click and outline them (promoteId: hover by feature state)
        'history-areas': { type: 'geojson', data: { type: 'FeatureCollection', features: [] }, tolerance: 0.3, promoteId: 'key' },
        graticule: { type: 'geojson', data: graticule() },
      },
      layers: [
        { id: 'ocean', type: 'background', paint: { 'background-color': t.ocean } },
        { id: 'graticule', type: 'line', source: 'graticule', paint: { 'line-color': t.graticule, 'line-width': 1 } },
        { id: 'country-fill', type: 'fill', source: 'countries', paint: { 'fill-color': t.land } },
        { id: 'country-border', type: 'line', source: 'borders', paint: { 'line-color': t.border, 'line-width': 0.75 } },
        // with the timeline in the past, that year's borders replace today's lines
        { id: 'history-border', type: 'line', source: 'history', layout: { visibility: 'none' }, paint: { 'line-color': t.border, 'line-width': 0.9 } },
        // time-zone layers go in here when first switched on (see ensureTimezones)
        { id: 'timezones-anchor', type: 'background', layout: { visibility: 'none' } },
        // subdivision layers go in here when they're first needed (see ensureSubdivisions)
        { id: 'subdivisions-anchor', type: 'background', layout: { visibility: 'none' } },
        { id: 'country-hover', type: 'line', source: 'countries', paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': HOVERED } },
        // the selected country's outline in the hover style, while a place inside it is picked
        { id: 'country-context', type: 'line', source: 'countries', filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 1.5 } },
        // a surface-coloured halo under the outline keeps it visible on both light and dark fills
        { id: 'country-selected-halo', type: 'line', source: 'countries', filter: NOTHING, paint: { 'line-color': t.surface, 'line-width': 5 } },
        { id: 'country-selected', type: 'line', source: 'countries', filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 2.5 } },
        { id: 'history-fill', type: 'fill', source: 'history-areas', layout: { visibility: 'none' }, paint: { 'fill-color': 'rgba(0, 0, 0, 0)' } },
        { id: 'history-hover', type: 'line', source: 'history-areas', paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': HOVERED } },
        { id: 'history-selected-halo', type: 'line', source: 'history-areas', filter: NOTHING, paint: { 'line-color': t.surface, 'line-width': 5 } },
        { id: 'history-selected', type: 'line', source: 'history-areas', filter: NOTHING, paint: { 'line-color': t.select, 'line-width': 2.5 } },
        // data layers are inserted under these, so areas < lines < points whatever order they're switched on
        { id: 'anchor-AREAS', type: 'background', layout: { visibility: 'none' } },
        { id: 'anchor-LINES', type: 'background', layout: { visibility: 'none' } },
        { id: 'anchor-POINTS', type: 'background', layout: { visibility: 'none' } },
      ],
    };
  }

  function ensureSubdivisions() {
    if (subdivisionsAdded) {
      return;
    }
    subdivisionsAdded = true;
    const t = getTheme();
    map.addSource('subdivisions', { type: 'geojson', data: absolute('/data/subdivisions.json'), tolerance: 0.3, promoteId: 'code' });
    const before = 'subdivisions-anchor';
    // an invisible fill so states can be hovered and clicked anywhere inside, not just on their outline
    map.addLayer({ id: 'subdivision-fill', type: 'fill', source: 'subdivisions', paint: { 'fill-color': 'rgba(0, 0, 0, 0)' } }, before);
    map.addLayer({
      id: 'subdivision-line', type: 'line', source: 'subdivisions',
      paint: { 'line-color': t.border, 'line-width': 0.6, 'line-dasharray': [5, 5] },
    }, before);
    // a chosen state or region (several pieces for a group like Scotland): one translucent area
    map.addLayer({ id: 'place-fill', type: 'fill', source: 'subdivisions', filter: NOTHING, paint: { 'fill-color': withAlpha(t.select, 0.28) } }, before);
    map.addLayer({ id: 'place-line', type: 'line', source: 'subdivisions', filter: NOTHING, paint: { 'line-color': withAlpha(t.select, 0.5), 'line-width': 0.6 } }, before);
    map.addLayer({
      id: 'subdivision-hover', type: 'line', source: 'subdivisions',
      paint: { 'line-color': t.select, 'line-width': 1.5, 'line-opacity': HOVERED },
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
    map.addLayer({
      id: 'zone-fill', type: 'fill', source: 'timezones',
      paint: { 'fill-color': t.select, 'fill-opacity': ['case', ['!=', ['%', ['floor', ['get', 'zone']], 2], 0], 0.07, 0] },
    }, 'timezones-anchor');
    map.addLayer({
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
    const history = getHistory?.() || null;
    if (history !== historyShown) {
      historyShown = history;
      map.getSource('history').setData(history ? borderLines({ features: history }) : { type: 'FeatureCollection', features: [] });
      map.getSource('history-areas').setData({ type: 'FeatureCollection', features: history || [] });
      hoveredPast = null;
    }
    setVisibility('country-border', base.borders && !history);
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
      const chosen = places.length ? ['in', ['get', 'code'], ['literal', places]] : NOTHING;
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
    syncDataLayers(t);
  }

  /** Country shading: one colour per ISO code, as a single match expression. */
  function syncShading(t) {
    const shading = getShading();
    const key = shading ? shading.values : null;
    if (key === shadingKey) {
      return;
    }
    shadingKey = key;
    const pairs = [];
    if (shading) {
      for (const [iso, props] of shading.values) {
        if (iso && typeof props.value === 'number') {
          pairs.push(String(iso), rampColor(props.value, shading.legend, t.ramp));
        }
      }
    }
    map.setPaintProperty('country-fill', 'fill-color', pairs.length ? ['match', ['get', 'iso'], ...pairs, t.land] : t.land);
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

  function syncPin() {
    const pin = getPin();
    const key = pin ? `${pin.lonLat}|${pin.label}` : '';
    if (key === pinKey) {
      return;
    }
    pinKey = key;
    pinMarker?.remove();
    pinMarker = null;
    if (pin) {
      const element = document.createElement('div');
      element.className = 'globe-pin';
      const dot = document.createElement('i');
      const label = document.createElement('span');
      label.textContent = pin.label;
      element.append(dot, label);
      pinMarker = new maplibregl.Marker({ element, anchor: 'center' }).setLngLat(pin.lonLat).addTo(map);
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
  function ensureMarkerImages(t) {
    for (const shape of ['triangle', 'square']) {
      const { image, pixelRatio } = markerImage(shape, t);
      if (map.hasImage(`marker-${shape}`)) {
        map.updateImage(`marker-${shape}`, image);
      }
      else {
        map.addImage(`marker-${shape}`, image, { pixelRatio });
      }
    }
  }

  function addDataLayer(id, kind, t, marker = 'circle') {
    const source = `data:${id}`;
    const before = `anchor-${kind}`;
    const ids = [];
    if (kind === 'AREAS') {
      map.addLayer({
        id: `${source}:fill`, type: 'fill', source, layout: { 'fill-sort-key': ['get', '_sort'] },
        paint: { 'fill-color': t.areas, 'fill-opacity': ['get', '_a'] },
      }, before);
      map.addLayer({ id: `${source}:line`, type: 'line', source, paint: { 'line-color': withAlpha(t.areas, 0.9), 'line-width': 1.25 } }, before);
      ids.push(`${source}:fill`, `${source}:line`);
    }
    else if (kind === 'LINES') {
      map.addLayer({ id: `${source}:line`, type: 'line', source, paint: { 'line-color': withAlpha(t.lines, 0.85), 'line-width': ['get', '_w'] } }, before);
      ids.push(`${source}:line`);
    }
    else if (kind === 'POINTS' && marker !== 'circle') {
      // triangles and squares: images scaled to each feature's size (MapLibre's circles can't take other shapes)
      ensureMarkerImages(t);
      map.addLayer({
        id: `${source}:points`, type: 'symbol', source,
        layout: {
          'icon-image': `marker-${marker}`,
          'icon-size': ['/', ['get', '_r'], ICON_RADIUS],
          'icon-allow-overlap': true,
          'icon-ignore-placement': true,
          'symbol-sort-key': ['get', '_sort'],
        },
      }, before);
      ids.push(`${source}:points`);
    }
    else if (kind === 'POINTS') {
      map.addLayer({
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
        dataLayers.delete(id);
      }
    }
    const factor = markerScale();
    for (const [id, { descriptor, data }] of wanted) {
      let entry = dataLayers.get(id);
      if (!entry) {
        map.addSource(`data:${id}`, { type: 'geojson', data: annotate(descriptor.kind, data, factor) });
        const marker = MARKER_SIZE[data.features[0]?.properties?.marker] ? data.features[0].properties.marker : 'circle';
        entry = { kind: descriptor.kind, data, factor, marker, layerIds: addDataLayer(id, descriptor.kind, t, marker) };
        dataLayers.set(id, entry);
      }
      else if (entry.data !== data || entry.factor !== factor) {
        map.getSource(`data:${id}`).setData(annotate(descriptor.kind, data, factor));
        entry.data = data;
        entry.factor = factor;
      }
    }
  }

  function applyTheme(t) {
    const paint = (id, property, value) => map.getLayer(id) && map.setPaintProperty(id, property, value);
    paint('ocean', 'background-color', t.ocean);
    paint('graticule', 'line-color', t.graticule);
    paint('country-border', 'line-color', t.border);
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
    paint('subdivision-line', 'line-color', t.border);
    paint('place-fill', 'fill-color', withAlpha(t.select, 0.28));
    paint('place-line', 'line-color', withAlpha(t.select, 0.5));
    paint('subdivision-hover', 'line-color', t.select);
    for (const [id, entry] of dataLayers) {
      const source = `data:${id}`;
      if (entry.kind === 'AREAS') {
        paint(`${source}:fill`, 'fill-color', t.areas);
        paint(`${source}:line`, 'line-color', withAlpha(t.areas, 0.9));
      }
      else if (entry.kind === 'LINES') {
        paint(`${source}:line`, 'line-color', withAlpha(t.lines, 0.85));
      }
      else if (entry.marker !== 'circle') {
        ensureMarkerImages(t); // drawn images: redraw them in the new colours
      }
      else {
        paint(`${source}:points`, 'circle-color', t.points);
        paint(`${source}:points`, 'circle-stroke-color', t.surface);
      }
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
      const found = map.queryRenderedFeatures(point, { layers: ['subdivision-fill'] });
      if (found.length) {
        return { type: 'subdivision', properties: found[0].properties, lonLat };
      }
    }
    if (historyShown) {
      // on a past year, the states of that year are what's picked, not today's countries
      const past = map.queryRenderedFeatures(point, { layers: ['history-fill'] });
      if (past.length) {
        return { type: 'past', properties: past[0].properties, lonLat };
      }
    }
    const found = map.queryRenderedFeatures(point, { layers: ['country-fill'] });
    if (found.length) {
      return { type: 'country', properties: found[0].properties, lonLat };
    }
    // open sea, if the point is on the globe at all (not in the space around it)
    const back = map.project(lonLat);
    return Math.hypot(back.x - point.x, back.y - point.y) < 1 ? { type: 'sea', properties: {}, lonLat } : null;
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
    const selected = getSelected();
    const outlineCountry = country && country !== selected && !subdivision ? country : null;
    if (outlineCountry !== hoveredCountry) {
      if (hoveredCountry) {
        map.setFeatureState({ source: 'countries', id: hoveredCountry }, { hover: false });
      }
      if (outlineCountry) {
        map.setFeatureState({ source: 'countries', id: outlineCountry }, { hover: true });
      }
      hoveredCountry = outlineCountry;
    }
    if (subdivision !== hoveredSubdivision && subdivisionsAdded) {
      if (hoveredSubdivision) {
        map.setFeatureState({ source: 'subdivisions', id: hoveredSubdivision }, { hover: false });
      }
      if (subdivision) {
        map.setFeatureState({ source: 'subdivisions', id: subdivision }, { hover: true });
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
    const hit = hitAt(event.point);
    map.getCanvas().style.cursor = hit && hit.type !== 'sea' ? 'pointer' : '';
    setHovered(hit?.type === 'country' ? hit.properties.code : null, hit?.type === 'subdivision' ? hit.properties.code : null,
      hit?.type === 'past' ? hit.properties.key : null);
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
    map.on('click', (event) => {
      onClick(hitAt(event.point), event.originalEvent.clientX, event.originalEvent.clientY);
    });
    map.on('move', () => onMove?.());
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
