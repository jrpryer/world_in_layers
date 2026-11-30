/**
 * Boots the map and connects its parts:
 *   base map (basemap.js) · data layers (renderers.js, driven by /api/layers) · layer panel · timeline ·
 *   country panel · URL state (state.js).
 *
 * Every visitor's choices live in their own URL and browser tab only (requirement 3).
 */
import { registerEqualEarth } from './projection.js';
import { readTheme, onThemeChange } from './theme.js';
import { createBasemap } from './basemap.js';
import { createRenderer, legendElement, formatValue } from './renderers.js';
import { createLayerPanel } from './layer-panel.js';
import { createTimeline } from './timeline.js';
import { createCountryPanel } from './country-panel.js';
import { readState, writeState } from './state.js';
import { api } from './api.js';
import { createSearch } from './search.js';
import { createGlobe } from './globe.js';

const $ = (id) => document.getElementById(id);
const narrow = () => window.matchMedia('(max-width: 760px)').matches;

const state = readState();
let theme = readTheme();
const ctx = { theme: () => theme };

// ------------------------------------------------------------------ map

const projection = registerEqualEarth();
const basemap = createBasemap(ctx.theme);
const worldExtent = projection.getExtent();
const view = new ol.View({
  projection,
  center: [0, 0],
  zoom: 2,
  maxZoom: 7,
  enableRotation: false,
  // allow panning a little past the edge of the world, never further
  extent: ol.extent.buffer(worldExtent, ol.extent.getWidth(worldExtent) * 0.15),
  constrainOnlyCenter: true,
});
const controlDefaults = (ol.control.defaults && ol.control.defaults.defaults) || ol.control.defaults;
const interactionDefaults = (ol.interaction.defaults && ol.interaction.defaults.defaults) || ol.interaction.defaults;
const map = new ol.Map({
  target: 'map',
  layers: basemap.layers,
  view,
  // zoom buttons are our own (#zoom-in / #zoom-out), so they also work on the 3D globe
  controls: controlDefaults({ attribution: false, rotate: false, zoom: false }),
  // The map element has a tabindex (so keyboard users can reach it), and OpenLayers then only zooms with
  // the wheel while the map has keyboard focus: clicking a layer toggle silently disabled wheel zoom.
  // A wheel event only reaches the map when the pointer is over it, so zoom whenever that happens.
  interactions: interactionDefaults({ mouseWheelZoom: false, onFocusOnly: false }).extend([
    new ol.interaction.MouseWheelZoom({ condition: () => true, duration: 200 }),
  ]),
});
ctx.map = map;
ctx.basemap = basemap;
/** 1 on a desktop-sized map, down to 0.5 on a phone. */
ctx.markerScale = () => Math.min(1, Math.max(0.5, (map.getSize()?.[0] || 1100) / 1100));

map.on('change:size', () => {
  for (const e of active.values()) {
    e.renderer.restyle();
    if (e.data) {
      panel.setLegend(e.descriptor.id, legendElement(e.descriptor, e.data, ctx));
    }
  }
});

function worldPadding() {
  return narrow() ? [120, 12, 110, 12] : [24, 24, 110, 360];
}

function countryPadding() {
  return narrow() ? [130, 24, Math.round(window.innerHeight * 0.55) + 24, 24] : [80, 380, 130, 370];
}

function fitWorld() {
  map.updateSize();
  view.fit(worldExtent, { padding: worldPadding() });
  view.setMinZoom(Math.max(0, view.getZoom() - 0.5));
}

// ------------------------------------------------------------------ data layers

let descriptors = [];
let panel = null;
const active = new Map(); // layer id -> { descriptor, renderer, controller, data }

function optionValues(d) {
  const chosen = state.options[d.id] || {};
  const values = {};
  for (const option of d.options) {
    const v = chosen[option.key];
    values[option.key] = option.choices.some((c) => c.value === v) ? v : option.defaultValue;
  }
  return values;
}

function servesAt(d, at) {
  if (!at) {
    return true;
  }
  if (d.time === 'PRESENT_ONLY') {
    return false;
  }
  if (d.time === 'RECENT_MONTHS') {
    return /^\d{4}-\d{2}$/.test(at);
  }
  return true;
}

async function refreshLayer(id) {
  const entry = active.get(id);
  if (!entry) {
    return;
  }
  const d = entry.descriptor;
  entry.controller?.abort();
  if (!servesAt(d, state.at)) {
    entry.renderer.setVisible(false);
    const when = timeline.labelFor(state.at);
    panel.setStatus(id, {
      text: d.time === 'PRESENT_ONLY' ? `Present day only, so hidden while viewing ${when}.` : `No data for ${when}.`,
    });
    return;
  }
  entry.renderer.setVisible(true);
  const controller = new AbortController();
  entry.controller = controller;
  entry.renderer.setStale(true);
  panel.setStatus(id, { text: 'Loading…' });
  try {
    const data = await api.layerData(id, state.at, optionValues(d), controller.signal);
    if (controller.signal.aborted || active.get(id) !== entry) {
      return;
    }
    entry.data = data;
    entry.renderer.show(data);
    entry.renderer.setStale(false);
    panel.setLegend(id, legendElement(d, data, ctx));
    panel.setSummary(id, data.summary);
    globe.render();
    const n = data.features.length;
    panel.setStatus(id, {
      text: d.kind === 'REGION_SHADING' ? `${n} countries and territories with data` : `${n.toLocaleString()} shown`,
    });
  }
  catch (err) {
    if (err.name === 'AbortError') {
      return;
    }
    entry.renderer.setStale(false);
    panel.setStatus(id, { text: `Couldn't load: ${err.message}`, error: true });
  }
}

function setLayerOn(d, on) {
  if (on === active.has(d.id)) {
    return;
  }
  if (on) {
    if (d.kind === 'REGION_SHADING') {
      // two colour scales on the same countries can't be read together, so shading layers take turns
      for (const other of [...active.values()]) {
        if (other.descriptor.kind === 'REGION_SHADING') {
          setLayerOn(other.descriptor, false);
        }
      }
    }
    active.set(d.id, { descriptor: d, renderer: createRenderer(d, ctx), controller: null, data: null });
    state.layers.add(d.id);
    panel.setChecked(d.id, true);
    refreshLayer(d.id);
  }
  else {
    const entry = active.get(d.id);
    entry.controller?.abort();
    entry.renderer.destroy();
    active.delete(d.id);
    state.layers.delete(d.id);
    panel.setChecked(d.id, false);
  }
  afterChange();
}

function setOption(d, key, value) {
  state.options[d.id] = { ...(state.options[d.id] || {}), [key]: value };
  refreshLayer(d.id);
  afterChange();
}

function setBase(id, on) {
  if (on) {
    state.base.add(id);
  }
  else {
    state.base.delete(id);
  }
  applyBase();
  writeState(state);
}

function applyBase() {
  basemap.setBordersVisible(state.base.has('borders'));
  basemap.setGraticuleVisible(state.base.has('grid'));
  basemap.setSubdivisionsVisible(state.base.has('subdivisions')).catch((err) => {
    console.warn('Subdivisions failed to load', err);
  });
  globe.render();
}

function afterChange() {
  updateTimelineAvailability();
  updateAttribution();
  writeState(state);
  refreshCountry();
  globe.render();
}

function updateAttribution() {
  const parts = ['Borders: Natural Earth', 'Equal Earth projection'];
  for (const e of active.values()) {
    parts.push(`${e.descriptor.title}: ${e.descriptor.attribution}`);
  }
  $('attribution').textContent = parts.join(' · ');
}

// ------------------------------------------------------------------ timeline

const timeline = createTimeline({ onChange: setTime });

function setTime(at) {
  state.at = at;
  for (const id of active.keys()) {
    refreshLayer(id);
  }
  updateTimelineAvailability();
  writeState(state);
  refreshCountry();
}

function updateTimelineAvailability() {
  const withHistory = [...active.values()].filter((e) => e.descriptor.time !== 'PRESENT_ONLY');
  if (withHistory.length === 0) {
    timeline.setEnabled(false);
    timeline.setNote('Turn on a layer with history, such as Major earthquakes, to use the timeline.');
    if (state.at) {
      timeline.setAt(null);
      setTime(null);
    }
    return;
  }
  timeline.setEnabled(true);
  timeline.setNote(state.at ? "Borders shown are today's; historical borders are planned." : '');
}

// ------------------------------------------------------------------ country focus

const countryPanel = createCountryPanel($('country-panel'), { onClose: clearCountry });
let countryController = null;
/** The state, region, city or feature the visitor picked inside the selected country, if any. */
let currentPlace = null;
/** The search pin, if any: { lonLat, label }. Drawn by the 2D map and the globe. */
let currentPin = null;

function setPin(lonLat, label) {
  currentPin = lonLat ? { lonLat, label } : null;
  basemap.setPin(lonLat, label);
  globe.render();
}

/**
 * @param place optional { name, kind, parent } shown at the top of the country panel, e.g. a state that
 *              was clicked or a city that was searched for
 */
function selectCountry(code, { fit = true, place = null } = {}) {
  if (!basemap.feature(code)) {
    return false;
  }
  state.country = code;
  currentPlace = place;
  if (!place) {
    basemap.setSelectedPlaces([]);
    setPin(null);
  }
  basemap.setSelected(code);
  if (fit) {
    if (is3d()) {
      globe.flyToCountry(code);
    }
    else {
      basemap.fitCountry(view, code, countryPadding());
    }
  }
  globe.render();
  refreshCountry();
  writeState(state);
  return true;
}

function clearCountry() {
  state.country = null;
  currentPlace = null;
  basemap.setSelected(null);
  basemap.setSelectedPlaces([]);
  setPin(null);
  countryController?.abort();
  countryPanel.close();
  writeState(state);
}

/** "Texas · state", "Highland · unitary district in Scotland", "Paris · capital city" */
function describeSubdivision(f) {
  const where = [f.get('unit'), f.get('region')].filter(Boolean)[0];
  return { name: f.get('name'), kind: f.get('type').toLowerCase() + (where ? ` in ${where}` : ''), parent: f.get('country') };
}

/** Picked in the search box: zoom there, outline or pin it, and open its country's panel. */
async function goToPlace(place) {
  hidePopup();
  if (place.kind === 'country' && place.code && basemap.feature(place.code)) {
    selectCountry(place.code);
    return;
  }
  const country = basemap.countryForIso(place.iso);
  const isSubdivision = place.rank === 1 || place.rank === 2;
  if (isSubdivision) {
    try {
      await basemap.loadSubdivisions();
    }
    catch {
      // still zoom there, just without the outline
    }
    const outlines = place.code?.startsWith('group:')
      ? basemap.subdivisionGroup(place.code.slice('group:'.length))
      : [basemap.subdivision(place.code)].filter(Boolean);
    setPin(null);
    basemap.setSelectedPlaces(outlines);
  }
  else {
    basemap.setSelectedPlaces([]);
    setPin([place.lon, place.lat], place.name);
  }
  const context = { name: place.name, kind: place.kind, parent: place.parent };
  if (country) {
    selectCountry(country.get('code'), { fit: false, place: context });
  }
  else {
    state.country = null;
    currentPlace = null;
    basemap.setSelected(null);
    countryPanel.close();
  }
  if (is3d()) {
    globe.flyToBox(place.bbox, [place.lon, place.lat]);
  }
  else {
    basemap.fitLonLat(view, place.bbox, [place.lon, place.lat], countryPadding(), isSubdivision ? 6 : 5.5);
  }
}

async function refreshCountry() {
  if (!state.country) {
    return;
  }
  const feature = basemap.feature(state.country);
  if (!feature) {
    return;
  }
  const info = { code: feature.get('code'), iso: feature.get('iso'), name: feature.get('name'), wikidata: feature.get('wikidata') };
  const atLabel = state.at ? timeline.labelFor(state.at) : null;
  countryController?.abort();
  if (!info.iso) {
    countryPanel.show(info, null, { atLabel, place: currentPlace });
    return;
  }
  countryPanel.showLoading(info);
  const controller = new AbortController();
  countryController = controller;
  try {
    const options = {};
    for (const d of descriptors) {
      if (d.options.length) {
        options[d.id] = optionValues(d);
      }
    }
    const detail = await api.country(info.iso, state.at, options, controller.signal);
    if (!controller.signal.aborted) {
      countryPanel.show(info, detail, { atLabel, place: currentPlace });
    }
  }
  catch (err) {
    if (err.name !== 'AbortError') {
      countryPanel.showError(info, err.message);
    }
  }
}

// ------------------------------------------------------------------ hover, click, popup

const tooltip = $('tooltip');
const popupElement = $('popup');
const popup = new ol.Overlay({ element: popupElement, positioning: 'bottom-center', offset: [0, -14], stopEvent: true });
map.addOverlay(popup);

function hitTest(pixel) {
  let hit = null;
  map.forEachFeatureAtPixel(pixel, (feature, layer) => {
    hit = { type: layer.get('hit'), feature, layer };
    return true; // layers are visited top-down, so markers win over the countries beneath them
  }, { hitTolerance: 5, layerFilter: (layer) => Boolean(layer.get('hit')) });
  return hit;
}

function line(tag, text) {
  const node = document.createElement(tag);
  node.textContent = text;
  return node;
}

function showTooltip(event, nodes) {
  placeTooltip(event.originalEvent.clientX, event.originalEvent.clientY, nodes);
}

function placeTooltip(clientX, clientY, nodes) {
  tooltip.replaceChildren(...nodes);
  tooltip.hidden = false;
  const box = tooltip.getBoundingClientRect();
  const x = Math.min(clientX + 14, window.innerWidth - box.width - 8);
  const y = clientY + 16 + box.height > window.innerHeight ? clientY - box.height - 12 : clientY + 16;
  tooltip.style.left = `${x}px`;
  tooltip.style.top = `${y}px`;
}

function hideTooltip() {
  tooltip.hidden = true;
  basemap.setHovered(null);
}

function shadingEntry() {
  return [...active.values()].find((e) => e.descriptor.kind === 'REGION_SHADING' && e.data && servesAt(e.descriptor, state.at));
}

map.on('pointermove', (event) => {
  if (event.dragging) {
    hideTooltip();
    return;
  }
  const hit = hitTest(event.pixel);
  map.getTargetElement().style.cursor = hit ? 'pointer' : '';
  if (!hit) {
    hideTooltip();
    return;
  }
  if (hit.type === 'country') {
    const f = hit.feature;
    basemap.setHovered(f.get('code'));
    const shading = shadingEntry();
    if (shading) {
      const props = basemap.shadingFor(f.get('iso'));
      // values lead, names follow
      showTooltip(event, [line('strong', props ? props.label : 'No data'), line('span', f.get('name'))]);
    }
    else {
      showTooltip(event, [line('strong', f.get('name'))]);
    }
    return;
  }
  if (hit.type === 'subdivision') {
    // e.g. "Highland" / "Unitary district · Scotland · United Kingdom"
    const f = hit.feature;
    basemap.setHoveredSubdivision(f);
    const where = [f.get('type'), f.get('unit') || f.get('region'), f.get('country')].filter(Boolean).join(' · ');
    const shading = shadingEntry();
    const props = shading ? basemap.shadingFor(f.get('iso')) : null;
    showTooltip(event, shading
      ? [line('strong', props ? props.label : 'No data'), line('span', `${f.get('name')} · ${where}`)]
      : [line('strong', f.get('name')), line('span', where)]);
    return;
  }
  basemap.setHovered(null);
  const f = hit.feature;
  const nodes = [line('strong', f.get('label') || String(f.get('value')))];
  if (f.get('time')) {
    nodes.push(line('span', new Date(f.get('time')).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })));
  }
  showTooltip(event, nodes);
});

map.getViewport().addEventListener('mouseleave', hideTooltip);

/** The details card for a marker, shape or line. {@code get} reads one property (2D and 3D store them differently). */
function popupNodes(get, layerId) {
  const d = active.get(layerId)?.descriptor;
  const children = [line('strong', get('label') || String(get('value')))];
  if (get('time')) {
    children.push(line('p', new Date(get('time')).toLocaleString(undefined, { dateStyle: 'long', timeStyle: 'short' })));
  }
  if (typeof get('depthKm') === 'number') {
    children.push(line('p', `Depth: ${Math.round(get('depthKm'))} km`));
  }
  if (get('url')) {
    const p = document.createElement('p');
    const a = line('a', `Details from ${d ? d.attribution : 'the source'} ↗`);
    a.href = get('url');
    a.target = '_blank';
    a.rel = 'noopener noreferrer';
    p.append(a);
    children.push(p);
  }
  const close = line('button', '×');
  close.className = 'icon-button';
  close.type = 'button';
  close.setAttribute('aria-label', 'Close');
  close.addEventListener('click', hidePopup);
  children.push(close);
  return children;
}

function showPopup(feature, coordinate, layer) {
  popupElement.replaceChildren(...popupNodes((k) => feature.get(k), layer.get('layerId')));
  popupElement.hidden = false;
  popup.setPosition(coordinate);
}

/** The same card on the globe, placed at a screen position. */
function showPopupAt(properties, layerId, clientX, clientY) {
  const card = $('popup-3d');
  card.replaceChildren(...popupNodes((k) => properties[k], layerId));
  card.style.left = `${clientX}px`;
  card.style.top = `${clientY}px`;
  card.hidden = false;
}

function hidePopup() {
  popupElement.hidden = true;
  popup.setPosition(undefined);
  $('popup-3d').hidden = true;
}

map.on('singleclick', (event) => {
  const hit = hitTest(event.pixel);
  if (hit?.type === 'feature') {
    // pin the popup to a marker's own position; for shapes and lines, to where the visitor clicked
    const geometry = hit.feature.getGeometry();
    showPopup(hit.feature, geometry.getType() === 'Point' ? geometry.getCoordinates() : event.coordinate, hit.layer);
    return;
  }
  hidePopup();
  if (hit?.type === 'country') {
    selectCountry(hit.feature.get('code'));
  }
  else if (hit?.type === 'subdivision') {
    // a state/province: open its country, outline the state, and name it in the panel
    const country = basemap.countryForIso(hit.feature.get('iso'));
    if (country) {
      selectCountry(country.get('code'), { fit: false, place: describeSubdivision(hit.feature) });
      setPin(null);
      basemap.setSelectedPlaces([hit.feature]);
    }
  }
  else {
    clearCountry();
  }
});

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    hidePopup();
    clearCountry();
  }
});

map.on('moveend', () => {
  if (is3d()) {
    return; // the hidden flat map can still settle in 3D; the globe owns the view there
  }
  state.view = { zoom: view.getZoom(), center: view.getCenter() };
  writeState(state);
});

// ------------------------------------------------------------------ update button

const updateButton = $('update-button');
const updateStatus = $('update-status');
let nextUpdateAt = null;
let collectedAt = null;

function minutesFrom(iso, now = Date.now()) {
  return Math.round((new Date(iso).getTime() - now) / 60000);
}

/** "News collected 4 min ago · next update in 11 min" */
function renderUpdateStatus(message = null, error = false) {
  const now = Date.now();
  if (nextUpdateAt && new Date(nextUpdateAt).getTime() <= now) {
    nextUpdateAt = null;
  }
  updateButton.disabled = Boolean(nextUpdateAt) || updateButton.dataset.busy === 'true';
  if (message) {
    updateStatus.textContent = message;
  }
  else {
    const parts = [];
    if (collectedAt) {
      const ago = -minutesFrom(collectedAt, now);
      parts.push(ago < 1 ? 'Data collected just now' : `Data collected ${ago} min ago`);
    }
    if (nextUpdateAt) {
      parts.push(`next update in ${Math.max(1, minutesFrom(nextUpdateAt, now))} min`);
    }
    updateStatus.textContent = parts.join(' · ');
  }
  updateStatus.classList.toggle('error', error);
  updateButton.title = nextUpdateAt
    ? 'The data was updated recently; the button unlocks when the 15-minute wait is over'
    : 'Collect the latest news, earthquakes and exchange rates now (at most once every 15 minutes for the whole site)';
}

async function loadUpdateStatus() {
  try {
    const status = await api.status();
    collectedAt = status.dataCollectedAt;
    nextUpdateAt = status.nextUpdateAt;

    renderUpdateStatus();
  }
  catch {
    // the button still works without the status line
  }
}

function reloadEverything() {
  for (const id of active.keys()) {
    refreshLayer(id);
  }
  refreshCountry();
}

updateButton.addEventListener('click', async () => {
  updateButton.dataset.busy = 'true';
  updateButton.disabled = true;
  renderUpdateStatus('Collecting the latest news, earthquakes and rates…');
  const { status, body } = await api.update().catch(() => ({ status: 0, body: null }));
  updateButton.dataset.busy = 'false';
  if (status === 200) {
    collectedAt = body.updatedAt;
    nextUpdateAt = body.nextUpdateAt;
    reloadEverything();
    renderUpdateStatus(`Updated: ${body.newStories} new ${body.newStories === 1 ? 'story' : 'stories'}`
      + (body.problems.length ? ` (couldn't reach: ${body.problems.map((p) => p.split(':')[0]).join(', ')})` : ''));
    setTimeout(() => renderUpdateStatus(), 8000);
  }
  else if (status === 429) {
    nextUpdateAt = body?.nextUpdateAt ?? null;
    reloadEverything(); // still show whatever is newest
    renderUpdateStatus(body?.detail ?? 'The data was updated recently.');
    setTimeout(() => renderUpdateStatus(), 8000);
  }
  else {
    renderUpdateStatus(body?.detail ?? "Couldn't update right now. Try again later.", true);
  }
});

setInterval(() => {
  if (updateButton.dataset.busy !== 'true') {
    renderUpdateStatus();
  }
}, 30000);
setInterval(loadUpdateStatus, 5 * 60000); // pick up scheduled collections and other visitors' updates

// ------------------------------------------------------------------ search

createSearch({ input: $('country-search'), list: $('search-results'), onPick: goToPlace });

// ------------------------------------------------------------------ theme & layout

/** Re-reads the colour tokens and repaints the map, its layers and legends. */
function refreshTheme() {
  theme = readTheme();
  basemap.applyTheme();
  for (const e of active.values()) {
    e.renderer.restyle();
    if (e.data && panel) {
      panel.setLegend(e.descriptor.id, legendElement(e.descriptor, e.data, ctx));
    }
  }
  globe.render();
}

// In Auto, the map follows the operating system when it switches between light and dark.
onThemeChange(refreshTheme);

/** Auto / Light / Dark. The choice lives in the URL (?theme=...), like every other view setting. */
function setTheme(choice) {
  state.theme = choice === 'light' || choice === 'dark' ? choice : null;
  if (state.theme) {
    document.documentElement.dataset.theme = state.theme;
  }
  else {
    delete document.documentElement.dataset.theme;
  }
  for (const b of document.querySelectorAll('[data-theme-choice]')) {
    b.setAttribute('aria-pressed', String(b.dataset.themeChoice === (state.theme || 'auto')));
  }
  refreshTheme();
  writeState(state);
}

for (const b of document.querySelectorAll('[data-theme-choice]')) {
  b.addEventListener('click', () => setTheme(b.dataset.themeChoice));
  b.setAttribute('aria-pressed', String(b.dataset.themeChoice === (state.theme || 'auto')));
}

$('layer-panel-toggle').addEventListener('click', (event) => {
  const button = event.currentTarget;
  const collapsed = $('layer-panel').classList.toggle('collapsed');
  button.setAttribute('aria-expanded', String(!collapsed));
  button.title = collapsed ? 'Expand' : 'Collapse';
  button.firstElementChild.textContent = collapsed ? '+' : '–';
});

// ------------------------------------------------------------------ 2D / 3D

const shadingValues = new WeakMap(); // layer response -> Map(iso -> properties), built once per response

const globe = createGlobe({
  canvas: $('globe'),
  getTheme: ctx.theme,
  getLayers: () => [...active.values()]
    .filter((e) => e.data && e.descriptor.kind !== 'REGION_SHADING' && servesAt(e.descriptor, state.at))
    .map((e) => ({ descriptor: e.descriptor, data: e.data })),
  getShading: () => {
    const e = shadingEntry();
    if (!e) {
      return null;
    }
    if (!shadingValues.has(e.data)) {
      shadingValues.set(e.data, new Map(e.data.features.map((f) => [f.properties.region, f.properties])));
    }
    return { values: shadingValues.get(e.data), legend: e.data.legend || { min: 0, max: 1 } };
  },
  getSelected: () => state.country,
  getPin: () => currentPin,
  getBase: () => ({ borders: state.base.has('borders'), grid: state.base.has('grid') }),
  // on phones the country sheet covers the lower half, so centre the globe in the strip above it
  getFocus: () => {
    const sheet = $('country-panel');
    if (!narrow() || sheet.hidden) {
      return null;
    }
    const top = $('layer-panel').getBoundingClientRect().bottom;
    return [window.innerWidth / 2, (top + sheet.getBoundingClientRect().top) / 2];
  },
  markerScale: () => Math.min(1, Math.max(0.5, window.innerWidth / 1100)),
  onHover: globeHover,
  onLeave: () => { tooltip.hidden = true; },
  onClick: globeClick,
  // keep the link's view= in step with the globe, written in flat-map terms so it works in both modes
  onViewChange: (globeView) => {
    if (is3d()) {
      const { center, resolution } = flatViewFor(globeView);
      state.view = { center, zoom: Math.max(view.getMinZoom(), view.getZoomForResolution(resolution)) };
      writeState(state);
    }
  },
});
// the country sheet opening, filling in or closing moves the globe's focus on phones
new ResizeObserver(() => globe.render()).observe($('country-panel'));

/**
 * The middle of the part of the flat map not covered by the side panels, in pixels. The globe is matched to
 * this point rather than the window's centre, which (with the layer panel on the left) sits well to the west.
 */
function visibleCenterPixel() {
  const [w, h] = map.getSize() ?? [window.innerWidth, window.innerHeight];
  const [top, right, bottom, left] = worldPadding();
  return { dx: (left + w - right) / 2 - w / 2, dy: (top + h - bottom) / 2 - h / 2 };
}

/** The flat-map view (projected centre and resolution) that shows what the globe shows. */
function flatViewFor({ center, metresPerPixel }) {
  const [x, y] = ol.proj.fromLonLat(center, projection);
  const { dx, dy } = visibleCenterPixel();
  return { center: [x - dx * metresPerPixel, y + dy * metresPerPixel], resolution: metresPerPixel };
}

/** Where the globe should look to show what the flat map shows: the place in the middle of the visible map. */
function globeViewForFlat() {
  const [x, y] = view.getCenter();
  const resolution = view.getResolution();
  const { dx, dy } = visibleCenterPixel();
  return { lonLat: ol.proj.toLonLat([x + dx * resolution, y - dy * resolution], projection), metresPerPixel: resolution };
}

/** The same tooltips as the flat map: values lead, names follow. */
function globeHover(hit, clientX, clientY) {
  const p = hit.properties;
  if (hit.type === 'country') {
    const shading = shadingEntry();
    const value = shading ? basemap.shadingFor(p.iso) : null;
    placeTooltip(clientX, clientY, shading
      ? [line('strong', value ? value.label : 'No data'), line('span', p.name)]
      : [line('strong', p.name)]);
    return;
  }
  const nodes = [line('strong', p.label || String(p.value))];
  if (p.time) {
    nodes.push(line('span', new Date(p.time).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })));
  }
  placeTooltip(clientX, clientY, nodes);
}

function globeClick(hit, clientX, clientY) {
  hidePopup();
  tooltip.hidden = true;
  if (hit?.type === 'feature') {
    showPopupAt(hit.properties, hit.layerId, clientX, clientY);
  }
  else if (hit?.type === 'country') {
    selectCountry(hit.properties.code);
  }
  else {
    clearCountry();
  }
}

function is3d() {
  return state.mode === '3d';
}

/** Switches between the flat map and the globe, keeping the same place in view at the same ground scale. */
function setMode(mode) {
  const to3d = mode === '3d';
  if (!to3d && is3d()) {
    const { center, resolution } = flatViewFor(globe.view());
    view.setResolution(resolution);
    view.setCenter(center);
  }
  state.mode = to3d ? '3d' : null;
  $('map').style.visibility = to3d ? 'hidden' : '';
  globe.setVisible(to3d); // sizes the globe first, so lookAt can match the flat map's scale
  if (to3d) {
    const { lonLat, metresPerPixel } = globeViewForFlat();
    globe.lookAt(lonLat, metresPerPixel);
  }
  for (const b of document.querySelectorAll('[data-view]')) {
    b.setAttribute('aria-pressed', String(b.dataset.view === (to3d ? '3d' : '2d')));
  }
  tooltip.hidden = true;
  hidePopup();
  writeState(state);
}

for (const b of document.querySelectorAll('[data-view]')) {
  b.addEventListener('click', () => setMode(b.dataset.view));
}
$('zoom-in').addEventListener('click', () => (is3d() ? globe.zoomBy(1.6) : view.animate({ zoom: view.getZoom() + 1, duration: 250 })));
$('zoom-out').addEventListener('click', () => (is3d() ? globe.zoomBy(1 / 1.6) : view.animate({ zoom: view.getZoom() - 1, duration: 250 })));

// ------------------------------------------------------------------ start

async function start() {
  if (narrow()) {
    $('layer-panel').classList.add('collapsed');
    $('layer-panel-toggle').firstElementChild.textContent = '+';
    $('layer-panel-toggle').setAttribute('aria-expanded', 'false');
  }
  timeline.setAt(state.at);
  state.at = timeline.current();
  applyBase();
  const linkHasView = state.view !== null; // decided now: the map and globe fill state.view in as they settle
  if (state.view) {
    view.setCenter(state.view.center);
    view.setZoom(state.view.zoom);
    map.updateSize();
    view.setMinZoom(Math.max(0, view.getZoom() - 3));
  }
  else {
    fitWorld();
  }

  const [shapes, layers] = await Promise.allSettled([basemap.load(), api.layers()]);
  $('loading').hidden = true;
  if (shapes.status === 'rejected') {
    $('loading').hidden = false;
    $('loading').textContent = `The map couldn't load country shapes: ${shapes.reason.message}`;
  }
  globe.setCountries(basemap.worldGeoJson()?.features ?? []);
  if (state.mode === '3d') {
    setMode('3d');
  }

  descriptors = layers.status === 'fulfilled' ? layers.value : [];
  panel = createLayerPanel($('layer-list'), {
    descriptors, state,
    onToggle: setLayerOn,
    onOption: setOption,
    onBase: setBase,
  });
  if (layers.status === 'rejected') {
    $('layer-list').append(line('p', `Couldn't load the layer list: ${layers.reason.message}`));
  }

  const wanted = [...state.layers];
  state.layers.clear();
  for (const id of wanted) {
    const d = descriptors.find((x) => x.id === id);
    if (d) {
      setLayerOn(d, true);
    }
  }
  updateTimelineAvailability();
  updateAttribution();
  loadUpdateStatus();

  if (state.country && !selectCountry(state.country, { fit: !linkHasView })) {
    // small countries exist only in the detailed shapes, which arrive a moment later
    const code = state.country;
    state.country = null;
    basemap.detailReady.then(() => selectCountry(code, { fit: !linkHasView }));
  }
  writeState(state);
}

start();

// exposed for debugging in the browser console only
window.worldInLayers = { map, state, active, ctx, formatValue };
