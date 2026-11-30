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
const map = new ol.Map({
  target: 'map',
  layers: basemap.layers,
  view,
  controls: controlDefaults({ attribution: false, rotate: false }),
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
  basemap.setBordersVisible(state.base.has('borders'));
  basemap.setGraticuleVisible(state.base.has('grid'));
  writeState(state);
}

function afterChange() {
  updateTimelineAvailability();
  updateAttribution();
  writeState(state);
  refreshCountry();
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

function selectCountry(code, { fit = true } = {}) {
  if (!basemap.feature(code)) {
    return false;
  }
  state.country = code;
  basemap.setSelected(code);
  if (fit) {
    basemap.fitCountry(view, code, countryPadding());
  }
  refreshCountry();
  writeState(state);
  return true;
}

function clearCountry() {
  state.country = null;
  basemap.setSelected(null);
  countryController?.abort();
  countryPanel.close();
  writeState(state);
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
    countryPanel.show(info, null, { atLabel });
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
      countryPanel.show(info, detail, { atLabel });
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
  tooltip.replaceChildren(...nodes);
  tooltip.hidden = false;
  const { clientX, clientY } = event.originalEvent;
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
  basemap.setHovered(null);
  const f = hit.feature;
  const nodes = [line('strong', f.get('label') || String(f.get('value')))];
  if (f.get('time')) {
    nodes.push(line('span', new Date(f.get('time')).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })));
  }
  showTooltip(event, nodes);
});

map.getViewport().addEventListener('mouseleave', hideTooltip);

function showPopup(feature, coordinate, layer) {
  const d = active.get(layer.get('layerId'))?.descriptor;
  const children = [line('strong', feature.get('label') || String(feature.get('value')))];
  if (feature.get('time')) {
    children.push(line('p', new Date(feature.get('time')).toLocaleString(undefined, { dateStyle: 'long', timeStyle: 'short' })));
  }
  if (typeof feature.get('depthKm') === 'number') {
    children.push(line('p', `Depth: ${Math.round(feature.get('depthKm'))} km`));
  }
  if (feature.get('url')) {
    const p = document.createElement('p');
    const a = line('a', `Details from ${d ? d.attribution : 'the source'} ↗`);
    a.href = feature.get('url');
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
  popupElement.replaceChildren(...children);
  popupElement.hidden = false;
  popup.setPosition(coordinate);
}

function hidePopup() {
  popupElement.hidden = true;
  popup.setPosition(undefined);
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
  state.view = { zoom: view.getZoom(), center: view.getCenter() };
  writeState(state);
});

// ------------------------------------------------------------------ search

function populateSearch() {
  const list = $('country-names');
  list.replaceChildren(...basemap.countries().map((c) => new Option(c.name)));
}

$('country-search').addEventListener('change', (event) => {
  const query = event.target.value.trim().toLowerCase();
  if (!query) {
    return;
  }
  const countries = basemap.countries();
  const match = countries.find((c) => c.name.toLowerCase() === query)
    || countries.find((c) => c.name.toLowerCase().startsWith(query))
    || countries.find((c) => c.iso && c.iso.toLowerCase() === query);
  if (match && selectCountry(match.code)) {
    event.target.value = '';
    event.target.blur();
  }
});

// ------------------------------------------------------------------ theme & layout

onThemeChange(() => {
  theme = readTheme();
  basemap.applyTheme();
  for (const e of active.values()) {
    e.renderer.restyle();
    if (e.data) {
      panel.setLegend(e.descriptor.id, legendElement(e.descriptor, e.data, ctx));
    }
  }
});

$('layer-panel-toggle').addEventListener('click', (event) => {
  const button = event.currentTarget;
  const collapsed = $('layer-panel').classList.toggle('collapsed');
  button.setAttribute('aria-expanded', String(!collapsed));
  button.title = collapsed ? 'Expand' : 'Collapse';
  button.firstElementChild.textContent = collapsed ? '+' : '–';
});

// ------------------------------------------------------------------ start

async function start() {
  if (narrow()) {
    $('layer-panel').classList.add('collapsed');
    $('layer-panel-toggle').firstElementChild.textContent = '+';
    $('layer-panel-toggle').setAttribute('aria-expanded', 'false');
  }
  timeline.setAt(state.at);
  state.at = timeline.current();
  basemap.setBordersVisible(state.base.has('borders'));
  basemap.setGraticuleVisible(state.base.has('grid'));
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
  populateSearch();

  if (state.country && !selectCountry(state.country, { fit: !state.view })) {
    // small countries exist only in the detailed shapes, which arrive a moment later
    const code = state.country;
    state.country = null;
    basemap.detailReady.then(() => selectCountry(code, { fit: !state.view }));
  }
  basemap.detailReady.then(populateSearch);
  writeState(state);
}

start();

// exposed for debugging in the browser console only
window.worldInLayers = { map, state, active, ctx, formatValue };
