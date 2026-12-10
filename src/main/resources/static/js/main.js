/**
 * Boots the map and connects its parts:
 *   base map (basemap.js) · data layers (renderers.js, driven by /api/layers) · layer panel · timeline ·
 *   country panel · URL state (state.js).
 *
 * Every visitor's choices live in their own URL and browser tab only (requirement 3).
 */
import { registerEqualEarth } from './projection.js';
import { readTheme, onThemeChange, layerTheme, LAYER_COLORS } from './theme.js';
import { createBasemap } from './basemap.js';
import { createRenderer, legendElement, formatValue } from './renderers.js';
import { createLayerPanel } from './layer-panel.js';
import { createTimeline } from './timeline.js';
import { createCountryPanel } from './country-panel.js';
import { readState, writeState } from './state.js';
import { api, getJson } from './api.js';
import { createSearch } from './search.js';
import { forgetTrip, isSaved, parseTrip, replaceSavedTrip, saveTrip, savedTrips, tripLabel, tripToken } from './trips.js';
import { createGlobe, DETAIL_ATTRIBUTION } from './globe.js';
import { flagsFor, hasFlag } from './flags.js';
import { capitalsOf, fold, loadAirports, loadPlaces } from './places.js';
import { COMPARE_COLORS, MAX_COMPARISONS, mainPart, moveShape, splitAt180, areaText, areaTextMiles } from './compare.js';
import { openColorPicker } from './color-picker.js';

const $ = (id) => document.getElementById(id);
const narrow = () => window.matchMedia('(max-width: 760px)').matches;

const state = readState();
let theme = readTheme();
/**
 * What the renderers and legends need. layerColor: the colour the visitor gave a layer from its legend (kept in
 * the link, ?colors=news-impact@2f9e44); pickColor: opens the picker from a legend (renderers.colorTarget).
 */
const ctx = {
  theme: () => theme,
  // the visitor's pick, else the layer's own default (LAYER_COLORS), else the theme's colours
  layerColor: (id) => state.colors[id] || LAYER_COLORS[id] || null,
  pickColor: (descriptor, anchor) => pickLayerColor(descriptor, anchor),
};

// ------------------------------------------------------------------ map

const projection = registerEqualEarth();
const basemap = createBasemap(ctx.theme);
const worldExtent = projection.getExtent();
const view = new ol.View({
  projection,
  center: [0, 0],
  zoom: 2,
  // past the deepest flat view (zoom 7, about 1 km a pixel): going beyond HANDOVER_ZOOM hands over to the globe,
  // which can show street-level detail in the right place. 9, not 8: OpenLayers keeps whole zoom steps from the
  // minimum zoom, and fitWorld's minimum is fractional (e.g. 0.77), so the real limit is a little under this
  // (7.77 with maxZoom 8, and with some window sizes under HANDOVER_ZOOM, so the hand-over never came)
  maxZoom: 9,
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
  updateMinZoom(); // a bigger or smaller window changes how small the whole world gets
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
  updateMinZoom();
}

/** How many zoom steps past the whole world the flat map goes out: 3, where the world is an eighth of that size. */
const ZOOM_OUT_PAST_WORLD = 3;

/**
 * The flat map's zoom-out limit, from the whole world in view in this window (not from wherever the view is: a
 * link that opens zoomed in used to stop 3 steps out from there, short of the world). It used to be half a step
 * past the whole world; the user wanted much further. Zoom can go below 0 (OpenLayers numbers it from a fixed
 * resolution), so this works on any screen. Rechecked when the window changes size.
 */
function updateMinZoom() {
  const size = map.getSize();
  if (!size || !size[0] || !size[1]) {
    return;
  }
  const [top, right, bottom, left] = worldPadding();
  const world = view.getResolutionForExtent(worldExtent, [Math.max(1, size[0] - left - right), Math.max(1, size[1] - top - bottom)]);
  view.setMinZoom(view.getZoomForResolution(world) - ZOOM_OUT_PAST_WORLD);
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
    panel.setSummary(id, data.summary, { at: state.at, options: optionValues(d) });
    globe.render();
    const n = data.features.length;
    panel.setStatus(id, {
      text: d.kind === 'REGION_SHADING'
        ? `${n} ${n === 1 ? 'country or territory' : 'countries and territories'} with data`
        : `${n.toLocaleString()} shown`,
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
    followSelection(d); // e.g. Relations: of the selected country, from the start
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

/**
 * A card row's id is one of its layer's choices (a currency or language code): show that choice on the map,
 * switching the layer on if needed (another shading layer then switches off). The selection stays.
 */
function filterLayer(d, key, value) {
  state.options[d.id] = { ...(state.options[d.id] || {}), [key]: value };
  panel.setOptionValue(d.id, key, value);
  if (active.has(d.id)) {
    refreshLayer(d.id);
    afterChange();
  }
  else {
    setLayerOn(d, true); // fetches with the new choice, then refreshes the card
  }
}

/**
 * The option of a layer whose choices include the given value (e.g. Currency areas' "currency" for "CNY"),
 * so the card can make that row a filter for the map. Null when the value isn't a choice.
 */
function filterFor(layerId, value) {
  const d = descriptors.find((x) => x.id === layerId);
  const option = value && d?.options.find((o) => o.choices.some((c) => c.value === value));
  return option ? { descriptor: d, option, shown: active.has(d.id) && optionValue(d, option) === value } : null;
}

function optionValue(d, option) {
  return state.options[d.id]?.[option.key] ?? option.defaultValue;
}

/**
 * Layers whose country option follows the selection: Relations shows the relations of the country picked on
 * the map (the user's call, 2026-12-01). Its drop-down still picks any other, until the next selection.
 */
const FOLLOWS_SELECTION = { relations: 'with' };
/** While a link is being opened, the choices it spells out stand (relations.with=US with France's card open, say). */
let followPaused = false;

/**
 * Points a layer that follows the selection at the selected country, where it has that country among its
 * choices. Returns whether its option changed (the caller then refreshes it).
 */
function followSelection(d) {
  const key = FOLLOWS_SELECTION[d.id];
  const iso = state.country ? basemap.feature(state.country)?.get('iso') : null;
  const option = key && d.options.find((o) => o.key === key);
  // while a link opens, a choice it spells out (relations.with=US) stands; without one, it follows as usual
  const linkChose = followPaused && state.options[d.id]?.[key] !== undefined;
  if (linkChose || !iso || !option?.choices.some((c) => c.value === iso) || optionValue(d, option) === iso) {
    return false;
  }
  state.options[d.id] = { ...(state.options[d.id] || {}), [key]: iso };
  panel?.setOptionValue(d.id, key, iso);
  return true;
}

/**
 * @param fromPanel switched in the layer panel (not just held with a number key): switching the states off
 *        there also steps back from a picked state or city to the whole country
 */
function setBase(id, on, fromPanel = false) {
  if (on) {
    state.base.add(id);
  }
  else {
    state.base.delete(id);
  }
  applyBase();
  if (id === 'timezones') {
    refreshCountry(); // the card's time-zone line is highlighted while they're shown
  }
  if (id === 'borders') {
    updateTimelineAvailability();
  }
  writeState(state);
  if (fromPanel && id === 'subdivisions' && !on && currentPlace && state.country) {
    selectCountry(state.country, { fit: false, makeRoom: false });
  }
}

function applyBase() {
  basemap.setBordersVisible(state.base.has('borders'));
  basemap.setGraticuleVisible(true); // the latitude & longitude grid is always on
  basemap.setSubdivisionsVisible(state.base.has('subdivisions')).catch((err) => {
    console.warn('Subdivisions failed to load', err);
  });
  basemap.setTimezonesVisible(state.base.has('timezones')).catch((err) => {
    console.warn('Time zones failed to load', err);
  });
  globe.render();
}

function afterChange() {
  updateTimelineAvailability();
  renderCredits();
  writeState(state);
  refreshCountry();
  globe.render();
}

// ------------------------------------------------------------------ sources and credits

const OSM_COPYRIGHT = 'https://www.openstreetmap.org/copyright';
/** The open card's sources ("Leaders: Wikidata (CC0)"), from the country panel. */
let cardSources = [];

/**
 * The credits box by the title: every source behind what's on screen (the map, the layers switched on, the
 * open card), then the other layers. It replaces the credits line under the timeline and the "Source:" lines on
 * cards and layers (the user's call, 2026-12-01).
 */
function renderCredits() {
  const box = $('credits');
  const tiled = is3d() && globe.usesDivisionTiles();
  const item = (text, href) => {
    const li = document.createElement('li');
    const cut = text.indexOf(': ');
    const label = cut > 0 ? text.slice(0, cut) : null;
    const rest = cut > 0 ? text.slice(cut + 2) : text;
    if (label) {
      li.append(line('strong', `${label}: `));
    }
    if (href) {
      const a = line('a', rest);
      a.href = href;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      li.append(a);
    }
    else {
      li.append(document.createTextNode(rest));
    }
    return li;
  };
  const section = (title, items) => {
    if (!items.length) {
      return [];
    }
    const list = document.createElement('ul');
    list.append(...items);
    return [line('h3', title), list];
  };
  const map = [
    item(`${tiled ? 'Countries, states and regions' : 'States and regions'}: © OpenStreetMap contributors, Overture Maps (ODbL)`, OSM_COPYRIGHT),
    item(`${tiled ? 'List of countries' : 'Countries'}: Natural Earth (public domain)`),
    ...(historyDate(state.at) ? [item('Borders of the year: CShapes 2.0, ETH Zürich (CC BY-NC-SA 4.0)')] : []),
    ...(is3d() ? [item(DETAIL_ATTRIBUTION, OSM_COPYRIGHT)] : []),
    ...(state.base.has('timezones') ? [item('Time zones: Natural Earth (public domain)')] : []),
    item('Projection: Equal Earth (Šavrič, Patterson & Jenny, 2018)'),
  ];
  const on = [...active.values()].map((e) => item(`${e.descriptor.title}: ${e.descriptor.attribution}`));
  const others = descriptors.filter((d) => !active.has(d.id)).map((d) => item(`${d.title}: ${d.attribution}`));
  const foot = line('p', 'World in Layers is open source: ');
  foot.className = 'credits-foot';
  const code = line('a', 'its code on GitHub ↗');
  code.href = 'https://github.com/jrpryer/world_in_layers';
  code.target = '_blank';
  code.rel = 'noopener noreferrer';
  foot.append(code);
  box.replaceChildren(
    ...section('The map', map),
    ...section('Layers on the map', on),
    ...section('This card', cardSources.map((s) => item(s))),
    ...section('Other layers', others),
    foot,
  );
}

/**
 * How the credits box is open: 'arrival' (shown on arrival until the visitor does something, as OpenStreetMap's
 * attribution guidelines ask: visible without having to click), 'hover', 'pinned' (clicked), or null.
 */
let creditsMode = null;

function setCredits(mode) {
  creditsMode = mode;
  $('credits').hidden = !mode;
  $('credits-button').setAttribute('aria-expanded', String(Boolean(mode)));
}

{
  const button = $('credits-button');
  const box = $('credits');
  const canHover = window.matchMedia('(hover: hover)');
  let leaving = 0;
  button.addEventListener('click', () => setCredits(creditsMode === 'pinned' ? null : 'pinned'));
  for (const target of [button, box]) {
    target.addEventListener('mouseenter', () => {
      clearTimeout(leaving);
      if (canHover.matches && !creditsMode) {
        setCredits('hover');
      }
    });
    target.addEventListener('mouseleave', () => {
      if (creditsMode === 'hover') {
        leaving = setTimeout(() => creditsMode === 'hover' && setCredits(null), 250);
      }
    });
  }
  // a click or tap anywhere else closes it, as does scrolling the map (the arrival showing included)
  document.addEventListener('pointerdown', (event) => {
    if (creditsMode && !box.contains(event.target) && !button.contains(event.target)) {
      setCredits(null);
      // on a phone with Layers folded, the search bar stayed out only for this box: now it can slide away too,
      // unless it's what was tapped
      if (narrow() && $('layer-panel').classList.contains('collapsed') && !event.target.closest('.topbar')) {
        tuckPanels(true);
      }
    }
  }, true);
  document.addEventListener('wheel', (event) => {
    if (creditsMode && creditsMode !== 'pinned' && !box.contains(event.target)) {
      setCredits(null);
    }
  }, { capture: true, passive: true });
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && creditsMode) {
      setCredits(null);
    }
  });
  setCredits('hover');
}

// ------------------------------------------------------------------ borders of the past

/** The shown year's borders (GeoJSON features from data/borders-history.json), or null for today's. */
let historyFeatures = null;
let historyLoading = null;
/** The whole border history: every version, plus state names by period (regimes) and today's successors. */
let historyData = null;

/** What a state was called on a date, with its Wikidata id, where the border data names it by period. */
function regimeFor(gwcode, date) {
  const periods = historyData?.regimes?.[gwcode];
  const period = periods?.find(([until]) => date < until);
  return period ? { title: period[1], qid: period[2] } : null;
}

/** "Soviet Union" rather than CShapes' "Russia (Soviet Union)", for the year the timeline shows. */
function pastTitle(get) {
  return regimeFor(get('gwcode'), historyDate(state.at) || '9999')?.title || get('name');
}
const HISTORY_LAST_YEAR = 2019; // CShapes 2.0 runs 1886-2019; later years use today's borders

/**
 * The date whose borders the map shows for a timeline position: 1 January of a past year (CShapes'
 * own convention for a year), or null for today's borders (the present, recent months, and 2020 on).
 */
function historyDate(at) {
  return at && /^\d{4}$/.test(at) && Number(at) <= HISTORY_LAST_YEAR ? `${at}-01-01` : null;
}

/** Shows the borders for the timeline's year: loads the border history the first time it's needed. */
async function updateHistory() {
  const date = historyDate(state.at);
  if (!date) {
    if (historyFeatures) {
      historyFeatures = null;
      basemap.setHistory(null);
      if (state.past) {
        // back to today's borders: a picked past state becomes the country that holds it today
        const iso = historyData?.successors?.[state.past];
        const today = iso ? basemap.countryForIso(iso) : null;
        state.past = null;
        basemap.setSelectedPast(null);
        if (today) {
          selectCountry(today.get('code'), { fit: false, makeRoom: false });
        }
        else {
          clearCountry();
        }
      }
      else {
        refreshCountry();
      }
      globe.render();
    }
    renderCredits();
    return;
  }
  historyLoading = historyLoading || getJson('/data/borders-history.json').catch((err) => {
    historyLoading = null;
    throw err;
  });
  try {
    const all = await historyLoading;
    historyData = all;
    if (historyDate(state.at) !== date) {
      return; // the timeline moved on while the file loaded
    }
    // a version is in force from its first day to its last day, both included
    const wasShowingPast = Boolean(historyFeatures);
    historyFeatures = all.features.filter((f) => f.properties.from <= date && date <= f.properties.to);
    basemap.setHistory(historyFeatures);
    if (state.past) {
      // a past state stays picked while it exists, in whatever borders it had that year
      const same = basemap.historyFeatureByState(state.past);
      if (same) {
        basemap.setSelectedPast(same);
        refreshCountry();
      }
      else {
        clearCountry();
      }
    }
    else if (!wasShowingPast) {
      refreshCountry(); // the card says whose borders the map shows; it was drawn before the file arrived
    }
    globe.render();
  }
  catch (err) {
    console.warn("Historical borders failed to load; showing today's", err);
  }
  renderCredits();
}

// ------------------------------------------------------------------ timeline

const timeline = createTimeline({ onChange: setTime });

function setTime(at) {
  state.at = at;
  for (const id of active.keys()) {
    refreshLayer(id);
  }
  updateHistory();
  updateTimelineAvailability();
  writeState(state);
  refreshCountry();
}

function updateTimelineAvailability() {
  const withHistory = [...active.values()].filter((e) => e.descriptor.time !== 'PRESENT_ONLY');
  // country borders have a history of their own (1886-2019), so they keep the timeline in use too
  if (withHistory.length === 0 && !state.base.has('borders')) {
    timeline.setEnabled(false);
    timeline.setNote('Turn on Country borders or a layer with history, such as Major earthquakes, to use the timeline.');
    if (state.at) {
      timeline.setAt(null);
      setTime(null);
    }
    return;
  }
  timeline.setEnabled(true);
  // no note while the timeline works: the borders follow the year shown, which goes without saying (the user's
  // call, 2026-12-01); the line folds away when empty. The CShapes credit is in the credits box (renderCredits).
  timeline.setNote('');
}

// ------------------------------------------------------------------ country focus

const countryPanel = createCountryPanel($('country-panel'), {
  onClose: clearCountry,
  // the country's flag (or "Show all news"): back from a picked state or city to the whole country
  onPickCountry: () => state.country && selectCountry(state.country),
  // a region's flag or the capital: select that place
  onPickPlace: (place) => goToPlace(place),
  // a currency or language row: show it on its layer
  filterFor,
  onFilter: (f, value) => filterLayer(f.descriptor, f.option.key, value),
  // an airport in the country card's Airports section
  onPickAirport: (code) => selectAirport(code),
  // a clickable section heading (Relations): its layer on or off; Relations then shows this country's
  onToggleLayer: (id) => {
    const d = descriptors.find((x) => x.id === id);
    if (d) {
      setLayerOn(d, !active.has(id));
    }
  },
  // the card's sources go in the credits box, not on the card
  onSources: (sources) => {
    cardSources = sources;
    renderCredits();
  },
  // on a phone, unfolding the card closes the Layers panel (the two are never both open)
  onExpand: () => narrow() && setLayersCollapsed(true),
  // "See the other 462 in the News impact list": that layer's list, of the selected country
  onShowList: (id) => {
    const d = descriptors.find((x) => x.id === id);
    if (!d) {
      return;
    }
    setLayerOn(d, true);
    setLayersCollapsed(false);
    panel.showList(id);
  },
});
let countryController = null;
/** A layer whose section the next country card opens at (a story picked from News impact's list: the news). */
let cardScrollsTo = null;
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
 * Tells the Layers panel which country is selected, if any: a layer's list ("From") narrows to it. fromList: it
 * was picked from a list, which stays as it is.
 */
function noteSelection({ fromList = false } = {}) {
  const feature = state.country ? basemap.feature(state.country) : null;
  const iso = feature?.get('iso');
  panel?.setSelection(iso ? { iso, name: feature.get('name') } : null, { keepScope: fromList });
}

/**
 * @param place optional { name, kind, parent } shown at the top of the country panel, e.g. a state that
 *              was clicked or a city that was searched for
 * @param makeRoom false when it isn't the visitor's own pick (e.g. a switch in the Layers panel widened the
 *                 selection back to the country): the Layers panel stays open on a phone
 * @param fromList it was picked from a layer's list (News impact's stories), which stays as it is rather than
 *                 narrowing to this country
 */
function selectCountry(code, { fit = true, place = null, makeRoom = true, fromList = false } = {}) {
  if (!basemap.feature(code)) {
    return false;
  }
  if (makeRoom) {
    makeRoomForCard();
  }
  clearFlight();
  state.country = code;
  state.past = null;
  state.airport = null;
  basemap.setSelectedPast(null);
  currentPlace = place;
  if (!place) {
    basemap.setSelectedPlaces([]);
    setPin(null);
  }
  basemap.setSelected(code);
  noteSelection({ fromList });
  // layers that follow the selection (Relations) switch to this country
  for (const e of active.values()) {
    if (followSelection(e.descriptor)) {
      refreshLayer(e.descriptor.id);
    }
  }
  if (fit) {
    if (is3d()) {
      flyGlobeLike(() => basemap.fitCountry(view, code, countryPadding(), { animate: false }));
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

/**
 * Picks a state as it was in the year the timeline shows (a CShapes feature), e.g. the Soviet Union in 1956:
 * outlines its borders of that year and opens its card.
 */
function selectPast(feature, { fit = true, place = null } = {}) {
  makeRoomForCard();
  clearFlight();
  state.past = feature.get('gwcode');
  state.country = null;
  noteSelection();
  state.airport = null;
  currentPlace = place;
  if (!place) {
    basemap.setSelectedPlaces([]);
    setPin(null);
  }
  basemap.setSelected(null);
  basemap.setSelectedPast(feature);
  if (fit) {
    if (is3d()) {
      flyGlobeLike(() => basemap.fitPast(view, feature, countryPadding(), { animate: false }));
    }
    else {
      basemap.fitPast(view, feature, countryPadding());
    }
  }
  globe.render();
  refreshCountry();
  writeState(state);
}

// ------------------------------------------------------------------ airports

/** The airport card's latest answer, kept so the card can be redrawn (e.g. on a theme change) without a fetch. */
let airportCard = null;

/**
 * Opens an airport's card (by IATA or ICAO code): its facts, local time, weather, US delays and runways, with
 * a pin on the map. Selecting a country, state or past state closes it.
 */
async function selectAirport(code, { fit = true } = {}) {
  makeRoomForCard();
  hidePopup();
  clearFlight();
  state.airport = code;
  state.country = null;
  noteSelection();
  state.past = null;
  currentPlace = null;
  basemap.setSelected(null);
  basemap.setSelectedPast(null);
  basemap.setSelectedPlaces([]);
  countryController?.abort();
  const controller = new AbortController();
  countryController = controller;
  countryPanel.showLoading({ name: code, code: `airport:${code}` });
  writeState(state);
  let card;
  try {
    card = await getJson(`/api/airports/${encodeURIComponent(code)}`, { signal: controller.signal });
  }
  catch (err) {
    if (!controller.signal.aborted) {
      countryPanel.showError({ name: code, code: `airport:${code}` }, err.message);
    }
    return;
  }
  if (controller.signal.aborted) {
    return;
  }
  airportCard = card;
  const { lon, lat, iata } = card.airport;
  setPin([lon, lat], iata);
  if (fit) {
    // about 50 km across: the airport and the city it serves
    const around = [lon - 0.3, lat - 0.2, lon + 0.3, lat + 0.2];
    const go = (animate) => basemap.fitLonLat(view, around, [lon, lat], countryPadding(), 7, { animate });
    if (is3d()) {
      flyGlobeLike(() => go(false));
    }
    else {
      go(true);
    }
  }
  await showAirportCard(controller);
  refreshTraffic();
}

// planes heard near the open airport, refreshed every 30 s while its card is open
let currentPlanes = [];
let trafficTimer = 0;

async function refreshTraffic() {
  clearTimeout(trafficTimer);
  const code = state.airport;
  if (!code) {
    return;
  }
  try {
    const planes = await getJson(`/api/airports/${encodeURIComponent(code)}/traffic`);
    if (state.airport !== code) {
      return;
    }
    setPlanes(planes);
    const airborne = planes.filter((x) => !x.position.onGround).length;
    countryPanel.setAirportTraffic(planes.length
      ? `${planes.length} planes within 25 nautical miles: ${airborne} in the air, ${planes.length - airborne} on the ground. Click one on the map for its flight.`
      : 'No planes heard nearby right now (coverage depends on volunteer receivers).');
  }
  catch {
    // keep what's drawn; try again next time
  }
  if (state.airport === code) {
    trafficTimer = setTimeout(refreshTraffic, FLIGHT_REFRESH_MS);
  }
}

function setPlanes(list) {
  currentPlanes = list;
  basemap.setPlanes(list);
  globe.render();
}

function clearTraffic() {
  clearTimeout(trafficTimer);
  if (currentPlanes.length) {
    setPlanes([]);
  }
}

async function showAirportCard(controller = countryController) {
  const card = airportCard;
  if (!card || !state.airport) {
    return;
  }
  const { lon, lat, iso } = card.airport;
  const country = basemap.countryForIso(iso);
  const timeZone = await zonesOfPlace({ lonLat: [lon, lat] });
  if (controller?.signal.aborted || !state.airport) {
    return;
  }
  countryPanel.showAirport(card, {
    timeZone,
    country: country ? { code: country.get('code'), name: country.get('name'), wikidata: country.get('wikidata') } : null,
    onPickCountry: (code) => selectCountry(code),
  });
}

// ------------------------------------------------------------------ flights

/** The flight card's latest answer, and its route as drawn on both maps (null: no flight shown). */
let flightCard = null;
let currentRoute = null;
let flightTimer = 0;
const FLIGHT_REFRESH_MS = 30_000;
/** Positions heard for the open flight since its card opened, oldest first: drawn as the path it actually took. */
let flightTrack = [];

/** Points along the great circle from a to b ([lon, lat] each), for drawing a route. */
function greatCircle(a, b, steps = 96) {
  const rad = Math.PI / 180;
  const [l1, p1, l2, p2] = [a[0] * rad, a[1] * rad, b[0] * rad, b[1] * rad];
  const d = 2 * Math.asin(Math.sqrt(Math.sin((p2 - p1) / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin((l2 - l1) / 2) ** 2));
  if (d < 1e-9) {
    return [a, b];
  }
  const out = [];
  for (let i = 0; i <= steps; i++) {
    const f = i / steps;
    const A = Math.sin((1 - f) * d) / Math.sin(d);
    const B = Math.sin(f * d) / Math.sin(d);
    const x = A * Math.cos(p1) * Math.cos(l1) + B * Math.cos(p2) * Math.cos(l2);
    const y = A * Math.cos(p1) * Math.sin(l1) + B * Math.cos(p2) * Math.sin(l2);
    const z = A * Math.sin(p1) + B * Math.sin(p2);
    out.push([Math.atan2(y, x) / rad, Math.atan2(z, Math.sqrt(x * x + y * y)) / rad]);
  }
  return out;
}

/** The route to draw for a flight card: flown (origin to plane) solid, the rest dashed. */
function routeOf(card) {
  const o = card.origin?.place;
  const d = card.destination?.place;
  const position = card.live?.position;
  const plane = position && !position.onGround ? { lonLat: [position.lon, position.lat], track: position.track } : null;
  if (!o || !d) {
    // route unknown: just the plane, and the path heard since the card opened
    return plane ? { flown: flightTrack.length > 1 ? flightTrack : [], ahead: [], ends: [], plane } : null;
  }
  const from = [o.lon, o.lat];
  const to = [d.lon, d.lat];
  // flown: the great circle up to the first position heard, then the positions heard since (the real path)
  const heard = flightTrack.length ? flightTrack : plane ? [plane.lonLat] : [];
  return {
    flown: plane ? [...greatCircle(from, heard[0], 48), ...heard.slice(1)] : [],
    ahead: plane ? greatCircle(plane.lonLat, to, 48) : greatCircle(from, to),
    ends: [{ lonLat: from, label: o.iata || o.icao }, { lonLat: to, label: d.iata || d.icao }],
    plane,
  };
}

function setRoute(route) {
  currentRoute = route;
  basemap.setRoute(route);
  globe.render();
}

/**
 * Opens a flight's card by its number ("AA100"): route and airline, each end's weather and delays, and while
 * it's airborne the plane on the map, refreshed every 30 seconds while the card is open.
 */
async function selectFlight(number, { fit = true } = {}) {
  makeRoomForCard();
  hidePopup();
  const n = number.replace(/[\s-]/g, '').toUpperCase();
  clearTraffic();
  if (state.flight !== n) {
    flightTrack = [];
  }
  if (state.trip) {
    clearTimeout(tripTimer);
    state.trip = null;
    tripCard = null;
  }
  state.flight = n;
  state.airport = null;
  state.country = null;
  noteSelection();
  state.past = null;
  currentPlace = null;
  basemap.setSelected(null);
  basemap.setSelectedPast(null);
  basemap.setSelectedPlaces([]);
  setPin(null);
  countryPanel.showLoading({ name: `Flight ${n}`, code: `flight:${n}` });
  writeState(state);
  await refreshFlight({ fit });
}

async function refreshFlight({ fit = false } = {}) {
  clearTimeout(flightTimer);
  const n = state.flight;
  if (!n) {
    return;
  }
  countryController?.abort();
  const controller = new AbortController();
  countryController = controller;
  let card;
  try {
    card = await getJson(`/api/flights/${encodeURIComponent(n)}`, { signal: controller.signal });
  }
  catch (err) {
    if (!controller.signal.aborted && state.flight === n) {
      flightCard = null;
      setRoute(null);
      countryPanel.showError({ name: `Flight ${n}`, code: `flight:${n}` }, err.message);
    }
    return;
  }
  if (controller.signal.aborted || state.flight !== n) {
    return;
  }
  flightCard = card;
  const p = card.live?.position;
  if (p && !p.onGround) {
    const last = flightTrack.at(-1);
    if (!last || last[0] !== p.lon || last[1] !== p.lat) {
      flightTrack.push([p.lon, p.lat]);
    }
  }
  const route = routeOf(card);
  setRoute(route);
  if (fit && route) {
    const path = [...route.flown, ...route.ahead];
    if (is3d()) {
      flyGlobeLike(() => basemap.fitPath(view, path, countryPadding(), { animate: false }));
    }
    else {
      basemap.fitPath(view, path, countryPadding());
    }
  }
  await showFlightCard(controller);
  if (state.flight === n) {
    flightTimer = setTimeout(() => refreshFlight(), FLIGHT_REFRESH_MS);
  }
}

async function showFlightCard(controller = countryController) {
  const card = flightCard;
  if (!card || !state.flight) {
    return;
  }
  const zoneAt = async (end) => {
    if (!end?.place) {
      return null;
    }
    try {
      const zone = await basemap.timezoneAt([end.place.lon, end.place.lat]);
      return zone ? zone.get('zone') : null;
    }
    catch {
      return null;
    }
  };
  const [fromZone, toZone] = await Promise.all([zoneAt(card.origin), zoneAt(card.destination)]);
  if (controller?.signal.aborted || !state.flight) {
    return;
  }
  countryPanel.showFlight(card, {
    zones: { from: fromZone, to: toZone },
    localTime: (offset) => (offset === null ? null : standardTime(offset)),
    onPickAirport: (code) => selectAirport(code),
    refreshSeconds: FLIGHT_REFRESH_MS / 1000,
    onDate: (number, date) => selectTrip(`${number}@${date}`),
  });
}

/** Lets go of the open flight or trip (and its route on the map). */
function clearFlight() {
  clearTraffic();
  clearTimeout(flightTimer);
  clearTimeout(tripTimer);
  state.flight = null;
  state.trip = null;
  flightCard = null;
  tripCard = null;
  flightTrack = [];
  if (currentRoute) {
    setRoute(null);
  }
}

// ------------------------------------------------------------------ trips (dated flights)

/** The trip card's latest answer (GET /api/trips), and its gate walks as they come in. */
let tripCard = null;
let tripTimer = 0;
const TRIP_REFRESH_MS = 60_000;
/** Walks between gates, by "airport|from|to": the answer ({ walk, problem }) or a message. */
const tripWalks = new Map();

/**
 * Opens a trip's card: one or more flights, each a number on a date ("BA286@2027-03-12,BA117@2027-03-13"; see
 * trips.js), with their schedules, connections and walks between gates, and the legs drawn on the map.
 */
async function selectTrip(token, { fit = true } = {}) {
  if (!parseTrip(token)) {
    return;
  }
  makeRoomForCard();
  hidePopup();
  clearFlight();
  state.trip = token;
  state.airport = null;
  state.country = null;
  noteSelection();
  state.past = null;
  currentPlace = null;
  basemap.setSelected(null);
  basemap.setSelectedPast(null);
  basemap.setSelectedPlaces([]);
  setPin(null);
  countryPanel.showLoading({ name: tripLabel(parseTrip(token)), code: `trip:${token}` });
  writeState(state);
  await refreshTrip({ fit });
}

async function refreshTrip({ fit = false } = {}) {
  clearTimeout(tripTimer);
  const token = state.trip;
  if (!token) {
    return;
  }
  countryController?.abort();
  const controller = new AbortController();
  countryController = controller;
  let card;
  try {
    card = await getJson(`/api/trips?legs=${encodeURIComponent(token)}`, { signal: controller.signal });
  }
  catch (err) {
    if (!controller.signal.aborted && state.trip === token) {
      tripCard = null;
      setRoute(null);
      countryPanel.showError({ name: tripLabel(parseTrip(token)), code: `trip:${token}` }, err.message);
    }
    return;
  }
  if (controller.signal.aborted || state.trip !== token) {
    return;
  }
  tripCard = card;
  announceBudget(card);
  const route = tripRoute(card);
  setRoute(route);
  if (fit) {
    const path = [...route.flown, ...route.ahead, ...route.done.flat(), ...route.others.flat()];
    if (path.length) {
      if (is3d()) {
        flyGlobeLike(() => basemap.fitPath(view, path, countryPadding(), { animate: false }));
      }
      else {
        basemap.fitPath(view, path, countryPadding());
      }
    }
  }
  // a form being typed into stays as it is: the card is redrawn next time
  if (!countryPanel.isEditing() || fit) {
    showTripCard();
  }
  // around the day of travel (a live plane, or weather shown), the card keeps itself up to date
  const near = card.legs.some((l) => l.live || l.from?.weather || l.to?.weather);
  if (near && state.trip === token) {
    tripTimer = setTimeout(() => refreshTrip(), TRIP_REFRESH_MS);
  }
}

/** Which budget warning has popped up this visit: "low", then "out" when none are left. */
let announcedBudget = null;

/** The month's schedule lookups running low (or out): a pop-up, once a visit for each. The card keeps the line. */
function announceBudget(card) {
  if (!card.budgetWarning) {
    return;
  }
  const kind = card.lookupsLeft === 0 ? 'out' : 'low';
  if (announcedBudget !== kind) {
    announcedBudget = kind;
    showToast(card.budgetWarning);
  }
}

let toastTimer = 0;

/** A short message at the top of the map, gone after 15 seconds or when closed. */
function showToast(text) {
  let toast = $('toast');
  if (!toast) {
    toast = document.createElement('div');
    toast.id = 'toast';
    toast.className = 'toast';
    toast.setAttribute('role', 'status');
    toast.setAttribute('aria-live', 'polite');
    document.body.append(toast);
  }
  const message = document.createElement('p');
  message.textContent = text;
  const close = document.createElement('button');
  close.type = 'button';
  close.className = 'toast-close';
  close.textContent = '×';
  close.setAttribute('aria-label', 'Dismiss');
  const hide = () => {
    toast.hidden = true;
  };
  close.addEventListener('click', hide);
  toast.replaceChildren(message, close);
  toast.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(hide, 15_000);
}

function showTripCard() {
  const card = tripCard;
  const token = state.trip;
  if (!card || !token) {
    return;
  }
  const requests = parseTrip(token);
  countryPanel.showTrip(card, {
    token, requests, saved: isSaved(token),
    onPickAirport: (code) => selectAirport(code),
    refreshSeconds: TRIP_REFRESH_MS / 1000,
    onChange: (changed) => {
      if (!changed.length) {
        clearCountry();
        return;
      }
      const next = tripToken(changed);
      replaceSavedTrip(token, next, tripLabel(changed));
      selectTrip(next, { fit: false });
    },
    onSave: () => {
      saveTrip(token, tripLabel(requests));
      showTripCard();
    },
    onForget: () => {
      forgetTrip(token);
      showTripCard();
    },
  });
  loadTripWalks(card);
}

/** The walk between gates for each connection that has both, from OpenStreetMap (once per pair of gates). */
function loadTripWalks(card) {
  card.connections.forEach((c, i) => {
    if (!c.arrivalGate || !c.departureGate || !c.airport || c.level === 'change airports') {
      return;
    }
    const key = `${c.airport}|${c.arrivalGate}|${c.departureGate}`;
    if (tripWalks.has(key)) {
      const known = tripWalks.get(key);
      if (known !== null) {
        countryPanel.setTripWalk(i, known);
      }
      return;
    }
    tripWalks.set(key, null); // asked
    const url = `/api/airports/${encodeURIComponent(c.airport)}/walk?from=${encodeURIComponent(c.arrivalGate)}&to=${encodeURIComponent(c.departureGate)}`;
    getJson(url)
      .then((answer) => {
        if (answer.temporary) {
          tripWalks.delete(key); // OpenStreetMap's servers were busy: asked again at the next refresh
        }
        else {
          tripWalks.set(key, answer);
        }
        if (tripCard === card) {
          countryPanel.setTripWalk(i, answer);
          setRoute(tripRoute(card));
        }
      })
      .catch((err) => {
        tripWalks.delete(key); // asked again next time
        if (tripCard === card) {
          countryPanel.setTripWalk(i, `Couldn't work out the walk: ${err.message}`);
        }
      });
  });
}

/**
 * A trip on the map: each leg's great circle (flown ones solid, the rest dashed; the one in the air split at
 * the plane), its airports, and the walks between gates that are known.
 */
function tripRoute(card) {
  const route = { flown: [], ahead: [], ends: [], plane: null, done: [], others: [], walks: [] };
  const seen = new Set();
  for (const leg of card.legs) {
    const o = leg.from?.place;
    const d = leg.to?.place;
    for (const p of [o, d]) {
      const code = p && (p.iata || p.icao);
      if (code && !seen.has(code)) {
        seen.add(code);
        route.ends.push({ lonLat: [p.lon, p.lat], label: code });
      }
    }
    if (!o || !d) {
      continue;
    }
    const from = [o.lon, o.lat];
    const to = [d.lon, d.lat];
    const p = leg.live?.position;
    if (p && !p.onGround && !route.plane) {
      route.plane = { lonLat: [p.lon, p.lat], track: p.track };
      route.flown = greatCircle(from, route.plane.lonLat, 48);
      route.ahead = greatCircle(route.plane.lonLat, to, 48);
    }
    else if (leg.to?.actual || leg.status === 'Arrived') {
      route.done.push(greatCircle(from, to));
    }
    else {
      route.others.push(greatCircle(from, to));
    }
  }
  card.connections.forEach((c) => {
    const answer = tripWalks.get(`${c.airport}|${c.arrivalGate}|${c.departureGate}`);
    if (answer?.walk?.path?.length > 1) {
      route.walks.push(answer.walk.path);
    }
  });
  return route;
}

function clearCountry() {
  clearFlight();
  state.airport = null;
  airportCard = null;
  state.country = null;
  noteSelection();
  state.past = null;
  basemap.setSelectedPast(null);
  currentPlace = null;
  basemap.setSelected(null);
  basemap.setSelectedPlaces([]);
  setPin(null);
  countryController?.abort();
  countryPanel.close();
  writeState(state);
}

/**
 * "Texas · state", "Scotland · country". {@code get} reads one property of the state (an OpenLayers feature on
 * the flat map, a plain object on the globe). Older Natural Earth states also had a unit or region they sat in.
 */
function describeSubdivision(get) {
  const where = [get('unit'), get('region')].filter(Boolean)[0];
  return {
    name: get('name'), kind: (get('type') || 'region').toLowerCase() + (where ? ` in ${where}` : ''),
    parent: get('country') || basemap.feature(get('iso'))?.get('name') || '',
    code: get('code'), wikidata: get('wikidata'), subdivision: true, iso: get('iso'), unit: get('unit'), region: get('region'),
  };
}

/** Opens a state's country, shades the state, and names it in the panel. */
function selectSubdivision(get) {
  const country = basemap.countryForIso(get('iso'));
  if (!country) {
    return;
  }
  selectCountry(country.get('code'), { fit: false, place: describeSubdivision(get) });
  setPin(null);
  basemap.loadSubdivisions().then(() => {
    basemap.setSelectedPlaces([basemap.subdivision(get('code'))].filter(Boolean));
    globe.render();
  });
}

/** Picked in the search box: zoom there, outline or pin it, and open its country's panel. */
/** @param fit frame the place (from search); false for a name clicked on the map, which stays where it is */
async function goToPlace(place, { fit: frame = true } = {}) {
  hidePopup();
  if (historyFeatures) {
    await goToPlaceInThePast(place, { fit: frame });
    return;
  }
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
  const state = place.rank === 2 ? basemap.subdivision(place.code) : null;
  const context = {
    name: place.name, kind: place.kind, parent: place.parent, code: place.code, wikidata: place.wikidata,
    lonLat: [place.lon, place.lat], subdivision: place.rank === 2,
    // where a state sits, for its region's flag when Wikidata names none (e.g. Paris -> Île-de-France)
    iso: place.iso, unit: state?.get('unit'), region: state?.get('region'),
  };
  if (country) {
    selectCountry(country.get('code'), { fit: false, place: context });
  }
  else {
    state.country = null;
    noteSelection();
    currentPlace = null;
    basemap.setSelected(null);
    countryPanel.close();
  }
  const fit = (animate) => basemap.fitLonLat(view, place.bbox, [place.lon, place.lat], countryPadding(), isSubdivision ? 6 : 5.5, { animate });
  if (!frame) {
    return;
  }
  if (is3d()) {
    flyGlobeLike(() => fit(false));
  }
  else {
    fit(true);
  }
}

/**
 * On a past year, a searched place selects the state it belonged to that year (Paris in 1942 is in France;
 * Kyiv in 1960 in the Soviet Union), named in the card. Without one, today's country as usual.
 */
async function goToPlaceInThePast(place, { fit: frame = true } = {}) {
  const past = basemap.historyAtCoordinate(ol.proj.fromLonLat([place.lon, place.lat], projection));
  const isCountry = place.kind === 'country';
  const fit = (animate) => basemap.fitLonLat(view, place.bbox, [place.lon, place.lat], countryPadding(), isCountry ? 5 : 6, { animate });
  if (!past) {
    const saved = historyFeatures;
    historyFeatures = null; // nothing of that year here: fall back to today's country
    try {
      await goToPlace(place, { fit: frame });
    }
    finally {
      historyFeatures = saved;
    }
    return;
  }
  basemap.setSelectedPlaces([]);
  setPin(isCountry ? null : [place.lon, place.lat], place.name);
  selectPast(past, { fit: false, place: isCountry ? null : { name: place.name, kind: place.kind, parent: place.parent } });
  if (!frame) {
    return;
  }
  if (is3d()) {
    flyGlobeLike(() => fit(false));
  }
  else {
    fit(true);
  }
}

/** The state or province at a point, for a picked city's regional flags (loads the outlines if needed). */
async function subdivisionAt(lonLat) {
  await basemap.loadSubdivisions();
  const f = basemap.subdivisionAt(lonLat);
  return f ? {
    name: f.get('name'), kind: f.get('type').toLowerCase(), wikidata: f.get('wikidata'), code: f.get('code'),
    iso: f.get('iso'), unit: f.get('unit'), region: f.get('region'),
  } : null;
}

/** The country's capital cities for the panel, each with its flag if it has one. */
async function capitalsWithFlags(iso) {
  try {
    const capitals = await capitalsOf(iso);
    return Promise.all(capitals.map(async (place) => ({ place, flag: (await hasFlag(place.wikidata)) ? place.wikidata : null })));
  }
  catch {
    return []; // the place list didn't load; the panel just goes without
  }
}

// ------------------------------------------------------------------ a state of the past

let eventsLoading = null;

let disputesLoading = null;

/**
 * A picked state's disputed borders, for a note on its card: { with: [{ code, name, iso, country }] } (code left
 * out for a whole country), or null. From data/disputed-borders.json: the border lines Overture marks disputed
 * (tools/divisions FindDisputedBorders). Loaded the first time a state is picked.
 */
async function disputesOf(place) {
  if (!place?.subdivision || !place.code) {
    return null;
  }
  disputesLoading = disputesLoading || getJson('/data/disputed-borders.json').catch(() => {
    disputesLoading = null;
    return { regions: {} };
  });
  return (await disputesLoading).regions[place.code] || null;
}

/**
 * Notable events of a year involving a past state: those that started that year, then wars and occupations
 * still going on. A state matches by its Wikidata id (e.g. the Soviet Union) or by today's countries on its land.
 */
async function eventsFor(year, isos, qids) {
  eventsLoading = eventsLoading || getJson('/data/history-events.json').catch(() => {
    eventsLoading = null;
    return { events: [] };
  });
  const { events } = await eventsLoading;
  const y = String(year);
  return events
    .filter(([, , kind, start, end, eIsos, eQids]) => (eIsos.some((i) => isos.has(i)) || eQids.some((q) => qids.has(q)))
      && (start.startsWith(y) || (end && start.slice(0, 4) < y && end.slice(0, 4) >= y && /war|occupation/.test(kind))))
    .map(([qid, name, kind, start, end]) => ({ qid, name, kind, start, end, ongoing: !start.startsWith(y) }))
    .sort((a, b) => a.ongoing - b.ongoing || a.start.localeCompare(b.start))
    .slice(0, 15);
}

/** The card for the picked past state: its introduction, that year's events, and today's countries on its land. */
async function refreshPast() {
  const date = historyDate(state.at);
  const feature = date ? basemap.historyFeatureByState(state.past) : null;
  if (!feature) {
    return;
  }
  const get = (k) => feature.get(k);
  const gwcode = get('gwcode');
  const regime = regimeFor(gwcode, date);
  const title = regime?.title || get('name');
  const successorIso = historyData?.successors?.[gwcode];
  const successor = successorIso ? basemap.countryForIso(successorIso) : null;
  const { parts, same } = basemap.todaysCountriesFor(feature);
  const area = parts.map((part) => ({ code: part.feature.get('code'), name: part.feature.get('name'), iso: part.feature.get('iso'), share: part.share }));
  const year = Number(date.slice(0, 4));
  // the introduction: the state of the time if Wikipedia has it, else the same country today, else its successor
  const qid = regime?.qid || same?.get('wikidata') || successor?.get('wikidata');
  const summaryIsToday = !regime?.qid && !same && successor ? successor.get('name') : null;

  countryController?.abort();
  const controller = new AbortController();
  countryController = controller;
  countryPanel.showLoading({ code: `past:${get('key')}`, name: title });
  const options = {};
  for (const d of descriptors) {
    if (d.options.length) {
      options[d.id] = optionValues(d);
    }
  }
  const isos = new Set([successorIso, ...area.filter((a) => a.share >= 0.25).map((a) => a.iso)].filter(Boolean));
  const qids = new Set([regime?.qid].filter(Boolean));
  const [summary, events, todayDetail, timeZone] = await Promise.all([
    qid ? getJson(`/api/summary/${qid}`).catch(() => null) : null,
    eventsFor(year, isos, qids),
    same?.get('iso') ? api.country(same.get('iso'), state.at, options, controller.signal).catch(() => null) : null,
    zonesOf([feature.getGeometry()]),
  ]);
  if (controller.signal.aborted || state.past !== gwcode) {
    return;
  }
  countryPanel.showPast(
    { key: get('key'), title, from: get('from'), to: get('to'), capital: get('capital'), year, summary, summaryIsToday },
    {
      events, area, place: currentPlace, timeZone,
      activeLayers: descriptors.filter((d) => active.has(d.id)).map((d) => d.id),
      today: same ? { info: { name: same.get('name') }, detail: todayDetail } : null,
      onPickToday: (code) => selectCountry(code),
    },
  );
}

// ------------------------------------------------------------------ time zones in the card

/** Hours from UTC as "UTC+05:30" / "UTC−05:00" (a true minus sign). */
function offsetText(hours) {
  const minutes = Math.round(Math.abs(hours) * 60);
  return `UTC${hours < 0 ? '−' : '+'}${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;
}

/**
 * The card's time-zone line from the zones a place spans: one zone gives its offset and the standard time
 * there now; several give the range ("UTC−10:00 to UTC−05:00 · 6 zones"). Null when the zones can't load.
 * `on` highlights it while the Time zones switch is on.
 */
async function zonesOf(geometries) {
  try {
    return summariseZones(await basemap.timezonesIn(geometries));
  }
  catch {
    return null;
  }
}

function summariseZones(zones) {
  const offsets = [...new Set(zones.map((z) => z.zone))].sort((a, b) => a - b);
  if (!offsets.length) {
    return null;
  }
  const on = state.base.has('timezones');
  if (offsets.length === 1) {
    // one zone: the card shows its offset, and the time there on a bold line of its own
    return { text: offsetText(offsets[0]), count: 1, on, clock: clockAt(offsets[0]) };
  }
  return { text: `${offsetText(offsets[0])} to ${offsetText(offsets.at(-1))} · ${offsets.length} zones`, count: offsets.length, on };
}

/** The zones of a picked place: a state's or region's whole shape, or a city's or feature's point. */
async function zonesOfPlace(place) {
  try {
    if (place.subdivision || place.code?.startsWith('group:')) {
      await basemap.loadSubdivisions();
      const shapes = place.code?.startsWith('group:')
        ? basemap.subdivisionGroup(place.code.slice('group:'.length))
        : [basemap.subdivision(place.code)].filter(Boolean);
      if (shapes.length) {
        return zonesOf(shapes.map((f) => f.getGeometry()));
      }
    }
    if (place.lonLat) {
      const zone = await basemap.timezoneAt(place.lonLat);
      return zone ? summariseZones([{ zone: zone.get('zone') }]) : null;
    }
  }
  catch {
    // no zone line then
  }
  return null;
}

async function refreshCountry() {
  if (state.flight) {
    showFlightCard();
    return;
  }
  if (state.trip) {
    showTripCard();
    return;
  }
  if (state.airport) {
    showAirportCard();
    return;
  }
  if (state.past) {
    refreshPast();
    return;
  }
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
  const place = currentPlace;
  const scrollTo = cardScrollsTo;
  cardScrollsTo = null;
  // the layers switched on, in the panel's order: their sections come first in the panel
  const activeLayers = descriptors.filter((d) => active.has(d.id)).map((d) => d.id);
  if (!info.iso) {
    const [flags, disputed] = await Promise.all([flagsFor(info.wikidata, place, subdivisionAt), disputesOf(place)]);
    countryPanel.show(info, null, { atLabel, place, activeLayers, flags, disputed, compare: comparisonOffer() });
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
    // with a state, region or city picked, the news narrows to stories that mention it (with or without accents)
    const placeNames = place ? [...new Set([place.name, place.name.normalize('NFD').replace(/\p{M}+/gu, '')])] : [];
    const [detail, flags, capitals, timeZone, placeTimeZone, disputed] = await Promise.all([
      api.country(info.iso, state.at, options, controller.signal, placeNames),
      flagsFor(info.wikidata, place, subdivisionAt),
      capitalsWithFlags(info.iso),
      zonesOf([feature.getGeometry()]),
      place ? zonesOfPlace(place) : null,
      disputesOf(place),
    ]);
    if (!controller.signal.aborted) {
      countryPanel.show(info, detail, {
        atLabel, place, flags, capitals, activeLayers, newsFocus: place ? place.name : null,
        historicalBorders: Boolean(historyFeatures), timeZone, placeTimeZone, compare: comparisonOffer(), disputed, scrollTo,
      });
    }
  }
  catch (err) {
    if (err.name !== 'AbortError') {
      countryPanel.showError(info, err.message);
    }
  }
}

// ------------------------------------------------------------------ layer colours

/**
 * A layer's own colour, picked from its legend (so two blue layers can be told apart): recolours it on both
 * maps and redraws its legend; null goes back to the theme's colour. Kept in the link.
 */
function setLayerColor(id, hex) {
  if (hex && hex.toLowerCase() !== (LAYER_COLORS[id] || '').toLowerCase()) {
    state.colors[id] = hex; // the layer's own default needs no entry in the link
  }
  else {
    delete state.colors[id];
  }
  const e = active.get(id);
  if (e) {
    e.renderer.restyle();
    if (e.data && panel) {
      panel.setLegend(id, legendElement(e.descriptor, e.data, ctx));
    }
  }
  globe.render();
  writeState(state);
}

/** Opens the colour picker for a layer from its legend (renderers.colorTarget). */
function pickLayerColor(descriptor, anchor) {
  const t = layerTheme(theme, descriptor.id, ctx.layerColor);
  const marker = active.get(descriptor.id)?.data?.features?.[0]?.properties?.marker;
  const current = { REGION_SHADING: t.ramp[2], LINES: t.lines, AREAS: t.areas }[descriptor.kind] || (marker === 'diamond' ? t.travel : t.points);
  openColorPicker(anchor, {
    current,
    title: `Colour for ${descriptor.title}`,
    onPick: (hex) => setLayerColor(descriptor.id, hex),
    onReset: state.colors[descriptor.id] ? () => setLayerColor(descriptor.id, null) : null,
  });
}

// ------------------------------------------------------------------ size comparisons

/**
 * Bright copies of countries or states laid over the map to compare true sizes (compare.js): added from a card
 * ("Compare size"), dragged on either map, listed at the top of the layer panel, kept in the link
 * (?compare=US@-98.6/39.8,FR@...). Each: { id, code, kind, name, color, shape: { polygons, middle }, area,
 * partial, to: [lon, lat] where its middle is now, drawn: its moved polygons }.
 */
const comparisons = [];
let comparisonSeq = 0;
let comparisonFrame = 0;

/** A region code is ISO 3166-2 ("US-TX") or an Overture id (with dashes); a country's has none. */
const comparisonKind = (code) => (code.includes('-') ? 'region' : 'country');

async function addComparison(code, to = null, chosenColor = null) {
  if (comparisons.length >= MAX_COMPARISONS || code === 'AQ') {
    return; // Antarctica covers a pole: it can't be drawn as a moved copy
  }
  const kind = comparisonKind(code);
  let feature = null;
  if (kind === 'region') {
    await basemap.loadSubdivisions();
    feature = basemap.subdivision(code);
  }
  else {
    await basemap.detailReady; // the 1:50m shapes, not the world-view ones
    feature = basemap.feature(code);
  }
  if (!feature) {
    return;
  }
  const part = mainPart(basemap.lonLatPolygons(feature));
  const color = chosenColor || COMPARE_COLORS.find((c) => !comparisons.some((x) => x.color === c)) || COMPARE_COLORS[0];
  const shape = { polygons: part.polygons, middle: part.middle };
  const at = to || part.middle; // a new copy starts on its own country; drag it away
  comparisons.push({
    id: `copy${++comparisonSeq}`, code, kind, name: feature.get('name'), color, shape, area: part.area, partial: part.partial,
    to: at, drawn: moveShape(shape, at) || moveShape(shape, part.middle),
  });
  drawComparisons(true);
}

/** The card's "Compare size" button: for the picked state or region if there is one, else the country. */
function comparisonOffer() {
  const region = currentPlace?.subdivision && currentPlace.code ? currentPlace : null;
  const code = region ? region.code : state.country;
  if (!code || code === 'AQ') {
    return null;
  }
  const name = region ? region.name : basemap.feature(code)?.get('name') || code;
  return {
    title: comparisons.length >= MAX_COMPARISONS
      ? `Up to ${MAX_COMPARISONS} copies at once: remove one from the list first`
      : `Lay a copy of ${name} over the map, to drag anywhere and compare its true size`,
    onClick: () => addComparison(code),
  };
}

function removeComparison(id) {
  const i = comparisons.findIndex((c) => c.id === id);
  if (i >= 0) {
    comparisons.splice(i, 1);
    drawComparisons(true);
  }
}

/** Moves a copy by a change of longitude and latitude (a drag); it stays put where a pole would fall inside it. */
function nudgeComparison(id, [dLon, dLat]) {
  const c = comparisons.find((x) => x.id === id);
  if (!c) {
    return;
  }
  const to = [((c.to[0] + dLon + 540) % 360) - 180, Math.max(-89, Math.min(89, c.to[1] + dLat))];
  const drawn = moveShape(c.shape, to);
  if (drawn) {
    c.to = to;
    c.drawn = drawn;
    comparisonFrame = comparisonFrame || requestAnimationFrame(() => {
      comparisonFrame = 0;
      drawComparisons(false);
    });
  }
}

/** Draws the copies on both maps; `listChanged` redraws the list too (adding or removing, not dragging). */
function drawComparisons(listChanged) {
  const shown = comparisons.filter((c) => c.drawn);
  basemap.setComparisons(shown.map((c) => ({ id: c.id, color: c.color, label: c.name, polygons: splitAt180(c.drawn), labelAt: c.to })));
  globe.render();
  if (listChanged) {
    renderComparisonList();
  }
  state.compare = comparisons.map((c) => ({ code: c.code, to: c.to, color: c.color }));
  writeState(state);
}

/** The copies for the globe: moved, with continuous longitudes. */
function globeComparisons() {
  return comparisons.filter((c) => c.drawn).map((c) => ({ id: c.id, color: c.color, label: c.name, polygons: c.drawn, labelAt: c.to }));
}

/** "Comparing sizes" at the top of the layer panel: each copy's colour, name and area, to remove it. */
function renderComparisonList() {
  const box = $('compare-list');
  box.hidden = comparisons.length === 0;
  if (!comparisons.length) {
    box.replaceChildren();
    return;
  }
  const head = document.createElement('div');
  head.className = 'compare-head';
  const clear = line('button', 'Clear');
  clear.type = 'button';
  clear.className = 'text-button compare-clear';
  clear.addEventListener('click', () => {
    comparisons.length = 0;
    drawComparisons(true);
  });
  head.append(line('h3', 'Comparing sizes'), clear);
  const list = document.createElement('ul');
  for (const c of comparisons) {
    const item = document.createElement('li');
    // the copy's colour: click to change it
    const swatch = document.createElement('button');
    swatch.type = 'button';
    swatch.className = 'compare-swatch';
    swatch.style.background = c.color;
    swatch.title = `Change the colour of ${c.name}`;
    swatch.setAttribute('aria-label', `Change the colour of ${c.name}`);
    swatch.addEventListener('click', () => openColorPicker(swatch, {
      current: c.color,
      title: `Colour for ${c.name}`,
      onPick: (hex) => {
        c.color = hex;
        drawComparisons(true);
      },
    }));
    const name = line('span', c.partial ? `${c.name} (main part)` : c.name);
    name.className = 'compare-name';
    name.title = c.partial ? 'Its far-off parts (such as Alaska for the United States) are left out' : '';
    const area = line('span', areaText(c.area));
    area.className = 'compare-area';
    const remove = line('button', '×');
    remove.type = 'button';
    remove.className = 'compare-remove';
    remove.title = `Remove ${c.name}`;
    remove.setAttribute('aria-label', `Remove ${c.name}`);
    remove.addEventListener('click', () => removeComparison(c.id));
    item.append(swatch, name, area, remove);
    list.append(item);
  }
  box.replaceChildren(head, list, line('p', 'Drag a copy anywhere: it keeps its true size wherever it goes.'));
}

function comparisonTooltip(id) {
  const c = comparisons.find((x) => x.id === id);
  return c ? [
    line('strong', c.partial ? `${c.name} (main part)` : c.name),
    line('span', `${areaText(c.area)} · ${areaTextMiles(c.area)}`),
    line('span', 'Drag to move it'),
  ] : [];
}

/** Dragging a copy on the flat map: ahead of panning, so holding a copy moves it and not the map. */
{
  let held = null;
  map.addInteraction(new ol.interaction.Pointer({
    handleDownEvent(event) {
      const id = comparisons.length ? basemap.comparisonAt(map, event.pixel) : null;
      if (!id) {
        return false;
      }
      held = { id, last: ol.proj.toLonLat(event.coordinate, projection) };
      map.getTargetElement().style.cursor = 'grabbing';
      hideTooltip();
      return true;
    },
    handleDragEvent(event) {
      const now = ol.proj.toLonLat(event.coordinate, projection);
      if (!held || !now.every(Number.isFinite)) {
        return;
      }
      let dLon = now[0] - held.last[0];
      dLon -= 360 * Math.round(dLon / 360);
      nudgeComparison(held.id, [dLon, now[1] - held.last[1]]);
      held.last = now;
    },
    handleUpEvent() {
      held = null;
      map.getTargetElement().style.cursor = '';
      return false;
    },
  }));
}

// ------------------------------------------------------------------ hover, click, popup

const tooltip = $('tooltip');
const popupElement = $('popup');
const popup = new ol.Overlay({ element: popupElement, positioning: 'bottom-center', offset: [0, -14], stopEvent: true });
map.addOverlay(popup);

/**
 * What's under a pixel: markers, lines and areas first, then a state or province (when shown), then a
 * country. States and countries are looked up in the base map's spatial index rather than by OpenLayers'
 * pixel hit test, which took ~70 ms per mouse move across 4,400 states (~7 ms for countries); the index
 * finds the few shapes near the point and checks them in well under a millisecond.
 */
function hitTest(pixel) {
  // a size-comparison copy is drawn over everything it covers: it comes first (and is dragged, not picked)
  const copy = comparisons.length ? basemap.comparisonAt(map, pixel) : null;
  if (copy) {
    return { type: 'compare', id: copy };
  }
  let hit = null;
  map.forEachFeatureAtPixel(pixel, (feature, layer) => {
    hit = { type: 'feature', feature, layer };
    return true; // layers are visited top-down, so markers win over lines and areas beneath them
  }, { hitTolerance: 5, layerFilter: (layer) => layer.get('hit') === 'feature' });
  if (hit) {
    return hit;
  }
  const coordinate = map.getCoordinateFromPixel(pixel);
  const subdivision = state.base.has('subdivisions') ? basemap.subdivisionAtCoordinate(coordinate) : null;
  if (subdivision) {
    return { type: 'subdivision', feature: subdivision };
  }
  // on a past year, the states of that year are what's picked, not today's countries
  const past = historyFeatures ? basemap.historyAtCoordinate(coordinate) : null;
  if (past) {
    return { type: 'past', feature: past };
  }
  const country = basemap.countryAtCoordinate(coordinate, view.getResolution());
  return country ? { type: 'country', feature: country } : null;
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

// A mouse can report moves faster than the screen redraws: look up what's under it once per frame.
let pointerEvent = null;
let pointerFrame = 0;
map.on('pointermove', (event) => {
  if (event.dragging) {
    hideTooltip();
    return;
  }
  pointerEvent = event;
  pointerFrame = pointerFrame || requestAnimationFrame(() => {
    pointerFrame = 0;
    if (pointerEvent) {
      hoverFlatMap(pointerEvent);
    }
  });
});

function hoverFlatMap(event) {
  const hit = hitTest(event.pixel);
  const coordinate = map.getCoordinateFromPixel(event.pixel);
  map.getTargetElement().style.cursor = hit ? 'pointer' : '';
  if (!hit) {
    basemap.setHovered(null);
    // open sea: with time zones on, still say which zone it is
    const zone = state.base.has('timezones') ? basemap.timezoneAtCoordinate(coordinate) : null;
    if (zone) {
      showTooltip(event, zoneTooltip((k) => zone.get(k)));
    }
    else {
      hideTooltip();
    }
    return;
  }
  if (hit.type === 'compare') {
    map.getTargetElement().style.cursor = 'grab';
    basemap.setHovered(null);
    showTooltip(event, comparisonTooltip(hit.id));
    return;
  }
  if (hit.type === 'country') {
    const f = hit.feature;
    basemap.setHovered(f.get('code'));
    showTooltip(event, [...countryTooltip(f.get('name'), f.get('iso')), ...contextLines(coordinate, f.get('name'))]);
    return;
  }
  if (hit.type === 'subdivision') {
    basemap.setHoveredSubdivision(hit.feature);
    showTooltip(event, [...subdivisionTooltip((k) => hit.feature.get(k)), ...contextLines(coordinate, null)]);
    return;
  }
  if (hit.type === 'past') {
    basemap.setHoveredPast(hit.feature);
    showTooltip(event, pastTooltip((k) => hit.feature.get(k), coordinate));
    return;
  }
  basemap.setHovered(null);
  const f = hit.feature;
  const nodes = [line('strong', f.get('label') || String(f.get('value')))];
  if (f.get('time')) {
    nodes.push(line('span', new Date(f.get('time')).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })));
  }
  showTooltip(event, nodes);
}

map.getViewport().addEventListener('mouseleave', () => {
  pointerEvent = null; // a move still waiting for its frame mustn't bring the tooltip back
  hideTooltip();
});

/** A country's tooltip lines; with shading on, the value leads and the name follows. */
function countryTooltip(name, iso) {
  if (shadingEntry()) {
    const props = basemap.shadingFor(iso);
    return [line('strong', props ? props.label : 'No data'), line('span', name)];
  }
  return [line('strong', name)];
}

/**
 * A past state's tooltip: its name of the time and capital; with shading on, the shaded value of today's
 * country under the mouse (the data is by today's countries); and the time zone when shown.
 */
function pastTooltip(get, coordinate) {
  const nodes = [line('strong', pastTitle(get))];
  if (get('capital')) {
    nodes.push(line('span', `Capital: ${get('capital')}`));
  }
  if (shadingEntry()) {
    const today = basemap.countryAtCoordinate(coordinate, view.getResolution());
    const props = today ? basemap.shadingFor(today.get('iso')) : null;
    if (today) {
      nodes.push(line('span', `Today ${today.get('name')}: ${props ? props.label : 'no data'}`));
    }
  }
  const zone = state.base.has('timezones') ? basemap.timezoneAtCoordinate(coordinate) : null;
  if (zone) {
    nodes.push(line('span', `🕒 ${standardTime(zone.get('zone'))} · ${zoneLabel(zone.get('label'))}`));
  }
  return nodes;
}

/**
 * Lines added under a tooltip for a point on the map: the country there in the year the timeline shows
 * ("In 1950: Russia (Soviet Union)"), when it differs from today's, and the time zone when they're shown.
 */
function contextLines(coordinate, todayName) {
  const nodes = [];
  const past = basemap.historyAtCoordinate(coordinate);
  if (past && pastTitle((k) => past.get(k)) !== todayName) {
    nodes.push(line('span', `In ${historyDate(state.at).slice(0, 4)}: ${pastTitle((k) => past.get(k))}`));
  }
  const zone = state.base.has('timezones') ? basemap.timezoneAtCoordinate(coordinate) : null;
  if (zone) {
    nodes.push(line('span', `🕒 ${standardTime(zone.get('zone'))} · ${zoneLabel(zone.get('label'))}`));
  }
  return nodes;
}

/** "UTC-05:00" -> "UTC−05:00" (a true minus sign) */
function zoneLabel(label) {
  return (label || '').replace('-', '−');
}

/**
 * The time now at a standard offset from UTC, e.g. "09:32 standard time". Daylight saving isn't applied:
 * one zone covers places with different rules (UTC−5 holds New York, which shifts, and Colombia, which
 * doesn't).
 */
function standardTime(offsetHours) {
  return `${clockAt(offsetHours)} standard time`;
}

/** The clock time now at a standard offset from UTC, e.g. "09:32" (or "9:32 AM", by the visitor's locale). */
function clockAt(offsetHours) {
  const at = new Date(Date.now() + offsetHours * 3600_000);
  return new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', hour: '2-digit', minute: '2-digit' }).format(at);
}

/** A time zone's own tooltip (over open sea): "UTC−05:00" / "09:32 standard time" / example places. */
function zoneTooltip(get) {
  const nodes = [line('strong', zoneLabel(get('label'))), line('span', standardTime(get('zone')))];
  if (get('places')) {
    nodes.push(line('span', get('places')));
  }
  return nodes;
}

/** e.g. "Highland" / "Unitary district · Scotland · United Kingdom"; with shading on, the value leads. */
function subdivisionTooltip(get) {
  const country = get('country') || basemap.feature(get('iso'))?.get('name');
  const where = [get('type'), get('unit') || get('region'), country].filter(Boolean).join(' · ');
  const shading = shadingEntry();
  const props = shading ? basemap.shadingFor(get('iso')) : null;
  return shading
    ? [line('strong', props ? props.label : 'No data'), line('span', `${get('name')} · ${where}`)]
    : [line('strong', get('name')), line('span', where)];
}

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

/** Where the globe's popup is anchored: a marker's position, or where a shape or line was clicked. */
let popupLonLat = null;

/** The same card on the globe. It follows its place as the globe turns, and hides when it goes round the back. */
function showPopupAt(properties, layerId, lonLat) {
  const card = $('popup-3d');
  card.replaceChildren(...popupNodes((k) => properties[k], layerId));
  popupLonLat = lonLat;
  placeGlobePopup();
}

function placeGlobePopup() {
  const card = $('popup-3d');
  const at = popupLonLat && globe.project(popupLonLat);
  card.hidden = !at;
  if (at) {
    card.style.left = `${at[0]}px`;
    card.style.top = `${at[1]}px`;
  }
}

function hidePopup() {
  popupElement.hidden = true;
  popup.setPosition(undefined);
  popupLonLat = null;
  $('popup-3d').hidden = true;
}

map.on('singleclick', (event) => {
  if (justLongPressed()) {
    return; // the finger lifting after a long press (which let go of the selection) isn't a tap
  }
  const plane = currentPlanes.length ? basemap.planeAtPixel(map, event.pixel) : null;
  if (plane) {
    selectFlight(plane);
    return;
  }
  const hit = hitTest(event.pixel);
  if (hit?.type === 'compare') {
    return; // a comparison copy is for dragging; a click on it leaves the selection alone
  }
  if (hit?.type === 'feature' && hit.feature.get('airport')) {
    selectAirport(hit.feature.get('airport'), { fit: false });
    return;
  }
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
    selectSubdivision((k) => hit.feature.get(k));
  }
  else if (hit?.type === 'past') {
    selectPast(hit.feature);
  }
  else {
    clearCountry();
  }
});

/** Lets go of whatever is selected: the card, a country or state, a place's pin, an airport or flight, a popup. */
function deselectAll() {
  hidePopup();
  tooltip.hidden = true;
  clearCountry();
  globe.render();
}

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    deselectAll();
  }
});

/**
 * Right-click on the map (flat or globe) deselects, as Escape does; on a touch screen, a long press. The press is
 * timed here rather than left to the browser's own context menu, which iPhones don't send for it; a two-finger
 * tap would be hard to tell from the start of a pinch.
 */
const LONG_PRESS_MS = 550;
let press = null; // the touch being held: { id, x, y, timer, fired }
let longPressEndedAt = -Infinity;

function justLongPressed() {
  return Boolean(press?.fired) || performance.now() - longPressEndedAt < 700;
}

function endPress(event) {
  if (press && event.pointerId === press.id) {
    clearTimeout(press.timer);
    if (press.fired) {
      longPressEndedAt = performance.now(); // the click the lifting finger makes is ignored (justLongPressed)
    }
    press = null;
  }
}

for (const surface of [$('map'), $('globe')]) {
  surface.addEventListener('contextmenu', (event) => {
    event.preventDefault(); // no browser menu over the map
    if (press) {
      press.fired = true; // Android reports the long press itself: same as ours
      clearTimeout(press.timer);
    }
    deselectAll();
  });
  surface.addEventListener('pointerdown', (event) => {
    if (event.pointerType !== 'touch') {
      return;
    }
    if (press) { // a second finger: a pinch or pan, not a press
      clearTimeout(press.timer);
      press = null;
      return;
    }
    const held = { id: event.pointerId, x: event.clientX, y: event.clientY, fired: false };
    held.timer = setTimeout(() => {
      held.fired = true;
      navigator.vibrate?.(15);
      deselectAll();
    }, LONG_PRESS_MS);
    press = held;
  });
  surface.addEventListener('pointermove', (event) => {
    if (press && event.pointerId === press.id && !press.fired && Math.hypot(event.clientX - press.x, event.clientY - press.y) > 10) {
      clearTimeout(press.timer); // dragging the map, not pressing
      press = null;
    }
  });
  surface.addEventListener('pointerup', endPress);
  surface.addEventListener('pointercancel', endPress);
}

// ------------------------------------------------------------------ hold a number key to show a layer

/**
 * Number keys show a layer for as long as they're held, for a quick look. They run down the layer panel in
 * order: 1 states, provinces and regions, 2 time zones, then the data layers (News first, Hazards last), with
 * one key for the whole of Travel and one for the whole of Hazards.
 * Letting go puts everything back as it was, including a shading layer the held one had to switch off.
 * Shift + the number switches the layer on or off for good instead.
 */
let keyBindings = new Map(); // '1' -> { base: 'subdivisions' } | { layer: descriptor } | { group, layers: [descriptors] }
const heldKeys = new Map(); // key -> how to undo it (null when the layer was already on)

/**
 * The keys in number-row order: 1-9, then 0, then the two keys beside it, "-" and "=". They're handed out
 * down the layer panel: the base map's switches (Country borders excepted: it's nearly always on), then the
 * data layers in the panel's order (News first, Hazards last). Layers past the last key have none.
 */
const NUMBER_ROW = ['1', '2', '3', '4', '5', '6', '7', '8', '9', '0', '-', '='];
const BASE_WITH_KEYS = ['subdivisions', 'timezones'];
/** Groups whose layers share one key, for the whole group at once: 9 all of Travel, 0 all of Hazards (the user's call, 2026-12-01). */
const GROUPS_WITH_ONE_KEY = ['Travel', 'Hazards'];

function numberKeys(list) {
  const bindings = new Map();
  const targets = BASE_WITH_KEYS.map((id) => ({ base: id }));
  for (const d of list) {
    if (!GROUPS_WITH_ONE_KEY.includes(d.group)) {
      targets.push({ layer: d });
    }
    else if (!targets.some((t) => t.group === d.group)) {
      targets.push({ group: d.group, layers: list.filter((x) => x.group === d.group) });
    }
  }
  targets.slice(0, NUMBER_ROW.length).forEach((target, i) => bindings.set(NUMBER_ROW[i], target));
  return bindings;
}

function keyHints(bindings) {
  const hints = { base: {}, layers: {}, groups: {} };
  for (const [key, b] of bindings) {
    if (b.base) {
      hints.base[b.base] = key;
    }
    else if (b.group) {
      hints.groups[b.group] = key;
    }
    else {
      hints.layers[b.layer.id] = key;
    }
  }
  return hints;
}

function typingIn(target) {
  return target instanceof HTMLElement && (target.isContentEditable || ['INPUT', 'SELECT', 'TEXTAREA'].includes(target.tagName));
}

/** Shows what a key is bound to; returns how to undo it, or null if it was already showing. */
function showWhileHeld(binding) {
  if (binding.group) {
    // every layer of the group that isn't on yet; letting go puts each back (a group has one shading at most)
    const undo = binding.layers.filter((d) => !active.has(d.id)).map((d) => showWhileHeld({ layer: d }));
    return undo.length ? () => undo.reverse().forEach((fn) => fn?.()) : null;
  }
  if (binding.base) {
    const id = binding.base;
    if (state.base.has(id)) {
      return null;
    }
    setBase(id, true);
    panel.setBaseChecked(id, true);
    return () => {
      setBase(id, false);
      panel.setBaseChecked(id, false);
    };
  }
  const d = binding.layer;
  if (active.has(d.id)) {
    return null;
  }
  // only one shading layer at a time: remember the one this replaces, to bring it back afterwards
  const replaced = d.kind === 'REGION_SHADING'
    ? [...active.values()].filter((e) => e.descriptor.kind === 'REGION_SHADING').map((e) => e.descriptor)
    : [];
  setLayerOn(d, true);
  return () => {
    setLayerOn(d, false);
    replaced.forEach((r) => setLayerOn(r, true));
  };
}

function releaseKey(key) {
  if (heldKeys.has(key)) {
    heldKeys.get(key)?.();
    heldKeys.delete(key);
  }
}

/**
 * The number on the key pressed, from the physical key: with Shift held, the browser reports Shift+1 as "!"
 * (on a US keyboard) and other symbols elsewhere, but the key is still Digit1.
 */
function digitOf(event) {
  const code = event.code || '';
  const match = /^(?:Digit|Numpad)([0-9])$/.exec(code);
  if (match) {
    return match[1];
  }
  if (code === 'Minus' || code === 'NumpadSubtract') {
    return '-'; // Shift+- arrives as "_"
  }
  if (code === 'Equal') {
    return '='; // Shift+= arrives as "+"
  }
  return event.key;
}

/** Shift + a number key: switches the layer on or off for good, like ticking its box in the layer panel. */
function toggleForGood(binding) {
  if (binding.group) {
    // all on, unless all are on already: then all off
    const on = binding.layers.some((d) => !active.has(d.id));
    binding.layers.forEach((d) => setLayerOn(d, on));
    return;
  }
  if (binding.base) {
    const on = !state.base.has(binding.base);
    setBase(binding.base, on, true);
    panel.setBaseChecked(binding.base, on);
  }
  else {
    setLayerOn(binding.layer, !active.has(binding.layer.id));
  }
}

document.addEventListener('keydown', (event) => {
  const key = digitOf(event);
  const binding = keyBindings.get(key);
  if (!binding || !panel || event.repeat || event.ctrlKey || event.metaKey || event.altKey || typingIn(event.target)) {
    return;
  }
  if (event.shiftKey) {
    event.preventDefault();
    toggleForGood(binding);
  }
  else if (!heldKeys.has(key)) {
    heldKeys.set(key, showWhileHeld(binding));
  }
});
document.addEventListener('keyup', (event) => releaseKey(digitOf(event)));
// switching to another window while a key is down would otherwise leave the layer showing
window.addEventListener('blur', () => [...heldKeys.keys()].forEach(releaseKey));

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

createSearch({
  input: $('country-search'), list: $('search-results'),
  saved: savedTrips,
  onPick: (place) => {
    if (place.trip) {
      selectTrip(place.trip);
    }
    else if (place.flight) {
      selectFlight(place.flight);
    }
    else if (place.airport) {
      selectAirport(place.airport);
    }
    else {
      goToPlace(place);
    }
  },
});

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

/**
 * Opens or closes the Layers panel. On a phone it and the card are never both open: opening Layers folds the
 * card for the time being, and closing Layers brings it back (unless the visitor folded it themselves).
 * On a phone, closing Layers also slides it and the search bar off to the left (tuckPanels).
 */
function setLayersCollapsed(collapsed) {
  const button = $('layer-panel-toggle');
  $('layer-panel').classList.toggle('collapsed', collapsed);
  button.setAttribute('aria-expanded', String(!collapsed));
  button.title = collapsed ? 'Expand' : narrow() ? 'Hide search and layers' : 'Collapse';
  button.firstElementChild.textContent = collapsed ? '+' : narrow() ? '‹' : '–';
  if (narrow()) {
    // the sources box shown on arrival lives in the search bar, so the two stay out until it closes
    tuckPanels(collapsed && !creditsMode);
    if (collapsed) {
      countryPanel.layersClosed();
    }
    else {
      countryPanel.makeWayForLayers();
    }
  }
}

/**
 * On a phone, the search bar and Layers slide off to the left together (map.css, under .panels-tucked), leaving
 * the › tab at the left edge, which brings both back.
 */
function tuckPanels(tucked) {
  document.body.classList.toggle('panels-tucked', tucked);
  $('panels-handle').setAttribute('aria-expanded', String(!tucked));
}

$('layer-panel-toggle').addEventListener('click', () => setLayersCollapsed(!$('layer-panel').classList.contains('collapsed')));
$('panels-handle').addEventListener('click', () => setLayersCollapsed(false));

/** On a phone, a selection folds the Layers panel away: the card that opens needs the room. */
function makeRoomForCard() {
  if (narrow()) {
    setLayersCollapsed(true);
  }
}

// ------------------------------------------------------------------ 2D / 3D

const shadingValues = new WeakMap(); // layer response -> Map(iso -> properties), built once per response

const globe = createGlobe({
  container: $('globe'),
  getTheme: ctx.theme,
  getLayers: () => [...active.values()]
    .filter((e) => e.data && e.descriptor.kind !== 'REGION_SHADING' && servesAt(e.descriptor, state.at))
    // palette: the theme's colours, or the layer's own if the visitor picked one from its legend
    .map((e) => ({ descriptor: e.descriptor, data: e.data, palette: layerTheme(theme, e.descriptor.id, ctx.layerColor) })),
  getShading: () => {
    const e = shadingEntry();
    if (!e) {
      return null;
    }
    if (!shadingValues.has(e.data)) {
      shadingValues.set(e.data, new Map(e.data.features.map((f) => [f.properties.region, f.properties])));
    }
    return {
      values: shadingValues.get(e.data), legend: e.data.legend || { min: 0, max: 1 },
      ramp: layerTheme(theme, e.descriptor.id, ctx.layerColor).ramp, // the layer's own colour, if picked
    };
  },
  getSelected: () => state.country,
  // the picked past state's version key, for its outline on the globe
  getSelectedPast: () => (state.past ? basemap.historyFeatureByState(state.past)?.get('key') || null : null),
  getSelectedPlaces: () => basemap.selectedPlaceCodes(),
  getPin: () => currentPin,
  getRoute: () => currentRoute,
  getPlanes: () => currentPlanes,
  getBase: () => ({
    borders: state.base.has('borders'), grid: true, // always on
    subdivisions: state.base.has('subdivisions'), timezones: state.base.has('timezones'),
  }),
  getHistory: () => historyFeatures,
  getPadding: viewPadding,
  markerScale: () => Math.min(1, Math.max(0.5, window.innerWidth / 1100)),
  onHover: globeHover,
  onLeave: () => { tooltip.hidden = true; },
  onClick: globeClick,
  onMove: placeGlobePopup,
  airportCode: airportWithCard,
  // size comparisons: the copies to draw, and their drags (compare.js moves them over the sphere)
  getComparisons: globeComparisons,
  onCompareDrag: nudgeComparison,
  onCompareDragEnd: () => writeState(state),
  // keep the link's view= in step with the globe, written in flat-map terms so it works in both modes
  onViewChange: (globeView) => {
    if (is3d() && globeView) {
      const { center, resolution } = flatViewFor(globeView);
      state.view = { center, zoom: Math.max(view.getMinZoom(), view.getZoomForResolution(resolution)) };
      writeState(state);
      if (handedOver && !state.lock && state.view.zoom < FLAT_MAX_ZOOM - 0.5) {
        // zoomed back out after the flat map handed over: back to the flat map
        handedOver = false;
        setMode('2d');
      }
    }
  },
});

/**
 * The part of the screen where the map can be seen, as padding: the layer panel covers the left on a
 * desktop, and on a phone the country sheet covers the lower half while a country is selected. The globe
 * centres itself in this area, and the 2D/3D switch keeps the same place at its middle.
 */
function viewPadding() {
  if (narrow()) {
    return { top: 120, right: 12, bottom: state.country ? Math.round(window.innerHeight * 0.55) + 12 : 110, left: 12 };
  }
  return { top: 24, right: 24, bottom: 110, left: 360 };
}

/** The middle of that area, as an offset from the middle of the window, in pixels. */
function visibleCenterPixel() {
  const [w, h] = map.getSize() ?? [window.innerWidth, window.innerHeight];
  const { top, right, bottom, left } = viewPadding();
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

/**
 * Frames something on the globe exactly as the flat map would: runs the flat map's own fit (same padding,
 * same zoom limits) on the hidden flat map, then flies the globe to the matching place and scale.
 */
function flyGlobeLike(fitFlat) {
  fitFlat();
  const { lonLat, metresPerPixel } = globeViewForFlat();
  globe.flyTo(lonLat, metresPerPixel);
}

/** The same tooltips as the flat map: values lead, names follow. */
function globeHover(hit, clientX, clientY) {
  const p = hit.properties;
  if (hit.type === 'compare') {
    placeTooltip(clientX, clientY, comparisonTooltip(p.id));
    return;
  }
  if (hit.type === 'plane') {
    placeTooltip(clientX, clientY, [
      line('strong', p.callsign || 'No callsign broadcast'),
      line('span', `${p.onGround ? 'On the ground' : 'In the air'}${p.callsign ? ' · click for its flight' : ''}`),
    ]);
    return;
  }
  if (hit.type === 'town') {
    placeTooltip(clientX, clientY, [line('strong', p.name), line('span', capitalise(p.kind || 'place'))]);
    return;
  }
  if (hit.type === 'airport') {
    placeTooltip(clientX, clientY, [line('strong', p.name), line('span', [p.iata, p.icao].filter(Boolean).join(' · '))]);
    return;
  }
  const coordinate = hit.lonLat ? ol.proj.fromLonLat(hit.lonLat, projection) : null;
  if (hit.type === 'sea') {
    const zone = state.base.has('timezones') ? basemap.timezoneAtCoordinate(coordinate) : null;
    if (zone) {
      placeTooltip(clientX, clientY, zoneTooltip((k) => zone.get(k)));
    }
    else {
      tooltip.hidden = true;
    }
    return;
  }
  if (hit.type === 'country') {
    placeTooltip(clientX, clientY, [...countryTooltip(p.name, p.iso), ...contextLines(coordinate, p.name)]);
    return;
  }
  if (hit.type === 'subdivision') {
    placeTooltip(clientX, clientY, [...subdivisionTooltip((k) => p[k]), ...contextLines(coordinate, null)]);
    return;
  }
  if (hit.type === 'past') {
    placeTooltip(clientX, clientY, pastTooltip((k) => p[k], coordinate));
    return;
  }
  const nodes = [line('strong', p.label || String(p.value))];
  if (p.time) {
    nodes.push(line('span', new Date(p.time).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })));
  }
  placeTooltip(clientX, clientY, nodes);
}

function globeClick(hit) {
  if (justLongPressed() || hit?.type === 'compare') {
    return; // a long press's lifting finger isn't a tap; a comparison copy is for dragging, not picking
  }
  hidePopup();
  tooltip.hidden = true;
  if (hit?.type === 'plane') {
    if (hit.properties.callsign) {
      selectFlight(hit.properties.callsign);
    }
  }
  else if (hit?.type === 'feature' && hit.properties.airport) {
    selectAirport(hit.properties.airport, { fit: false });
  }
  else if (hit?.type === 'airport') {
    selectAirport(hit.properties.code, { fit: false });
  }
  else if (hit?.type === 'town') {
    pickTown(hit.properties, hit.lonLat);
  }
  else if (hit?.type === 'feature') {
    showPopupAt(hit.properties, hit.layerId, hit.lonLat);
  }
  else if (hit?.type === 'country') {
    selectCountry(hit.properties.code);
  }
  else if (hit?.type === 'subdivision') {
    selectSubdivision((k) => hit.properties[k]);
  }
  else if (hit?.type === 'past') {
    const feature = basemap.historyFeatureByKey(hit.properties.key);
    if (feature) {
      selectPast(feature);
    }
  }
  else {
    clearCountry();
  }
}

const capitalise = (text) => text.charAt(0).toUpperCase() + text.slice(1);

/** IATA and ICAO codes of the airports that have a card (OurAirports' scheduled-service list), once loaded. */
let airportCodes = null;
let airportCodesLoading = null;

/**
 * The code to open an airport's card by, if the app has one for it; null otherwise, or while the list is still
 * loading (it starts loading on the first ask, so it's ready by the time a name is clicked).
 */
function airportWithCard(...codes) {
  if (!airportCodes) {
    airportCodesLoading = airportCodesLoading || loadAirports()
      .then((list) => { airportCodes = new Set(list.flatMap((a) => [a.icao, a.iata]).filter(Boolean)); })
      .catch(() => { airportCodesLoading = null; });
    return null;
  }
  return codes.find((c) => c && airportCodes.has(c)) || null;
}

/** How far a map label may sit from the gazetteer's point for the same city (Natural Earth and OSM differ). */
const SAME_TOWN_KM = 40;

/**
 * A city, town or village name clicked on the globe's close-up map: opens it as if it had been searched for,
 * without moving the map. The gazetteer's entry is used when there is one (Wikidata id, flag, region); a
 * smaller place still gets a card, named as the map names it, in the country it sits in.
 */
async function pickTown({ name, localName, kind, iso }, [lon, lat]) {
  let known = null;
  try {
    const { all } = await loadPlaces();
    const names = new Set([name, localName].filter(Boolean).map(fold));
    let best = Infinity;
    for (const p of all) {
      if ((p.kind === 'city' || p.kind === 'capital city') && names.has(p.folded)) {
        const km = distanceKm([lon, lat], [p.lon, p.lat]);
        if (km < SAME_TOWN_KM && km < best) {
          best = km;
          known = p;
        }
      }
    }
  }
  catch {
    // no gazetteer: the map's own name will do
  }
  const place = known || { name, kind: kind || 'place', parent: null, code: null, iso, lon, lat, bbox: null, rank: 4, wikidata: null };
  await goToPlace(place, { fit: false });
}

/** Great-circle distance in kilometres between two [lon, lat] points. */
function distanceKm([lon1, lat1], [lon2, lat2]) {
  const rad = Math.PI / 180;
  const a = Math.sin(((lat2 - lat1) * rad) / 2) ** 2
    + Math.cos(lat1 * rad) * Math.cos(lat2 * rad) * Math.sin(((lon2 - lon1) * rad) / 2) ** 2;
  return 12742 * Math.asin(Math.sqrt(a));
}

function is3d() {
  return state.mode === '3d';
}

/**
 * The flat map's deepest zoom (about 1 km a pixel). Past it Equal Earth can't place street-level map tiles, so
 * zooming further in (to anything over HANDOVER_ZOOM) hands over to the globe at the same spot and scale, and
 * zooming the globe back out below the flat map's deepest zoom returns to the flat map. Only an automatic
 * hand-over goes back by itself; choosing 3D with the switch stays. Choosing 2D from closer in lands at this
 * zoom, just short of the hand-over, so the flat map stays until zoomed in again. The lock under the switch
 * (state.lock) turns both hand-overs off: the map type then only changes with the switch.
 */
const FLAT_MAX_ZOOM = 7;
const HANDOVER_ZOOM = FLAT_MAX_ZOOM + 0.25;
let handedOver = false;

map.on('moveend', () => {
  if (!is3d() && !state.lock && view.getZoom() > HANDOVER_ZOOM) {
    handOverToGlobe();
  }
});

const lockButton = $('view-lock');

/** The lock's look and tooltip, which say what zooming will do in the current map type. */
function renderLock() {
  lockButton.setAttribute('aria-pressed', String(state.lock));
  if (state.lock) {
    lockButton.title = `Kept on the ${is3d() ? 'globe (3D)' : 'flat map (2D)'}: zooming won't switch map type. Click to unlock.`;
  }
  else if (!is3d()) {
    lockButton.title = 'Zooming in far enough switches to the globe. Click to keep the flat map.';
  }
  else {
    lockButton.title = handedOver
      ? 'Zooming out returns to the flat map. Click to keep the globe.'
      : "Click to lock the map type: the flat map then won't switch to the globe when zoomed in.";
  }
}

lockButton.addEventListener('click', () => {
  state.lock = !state.lock;
  handedOver = false; // kept on purpose: even unlocked later, this globe doesn't go back by itself
  renderLock();
  writeState(state);
});
renderLock();

function handOverToGlobe() {
  // the globe carries on from exactly what the flat map showed: the same place in the middle at the same scale
  // (setMode does that). It used to fly on in to street level, which was jarring (the user's call, 2026-12-01).
  setMode('3d').then(() => {
    // only now: while the globe is still appearing it reports its starting view, which would send it straight back
    handedOver = true;
    renderLock();
  });
}

/** Switches between the flat map and the globe, keeping the same place in view at the same ground scale. */
function setMode(mode) {
  const to3d = mode === '3d';
  const globeView = globe.view();
  if (!to3d && is3d() && globeView) {
    // from closer in than the flat map goes, stop at its deepest zoom: past HANDOVER_ZOOM it would hand
    // straight back to the globe
    const metresPerPixel = Math.max(globeView.metresPerPixel, view.getResolutionForZoom(FLAT_MAX_ZOOM));
    const { center, resolution } = flatViewFor({ ...globeView, metresPerPixel });
    view.setResolution(resolution);
    view.setCenter(center);
  }
  state.mode = to3d ? '3d' : null;
  $('map').style.visibility = to3d ? 'hidden' : '';
  const shown = globe.setVisible(to3d); // the first time, this loads the globe's map library
  if (to3d) {
    const { lonLat, metresPerPixel } = globeViewForFlat();
    globe.lookAt(lonLat, metresPerPixel);
    shown.then(renderCredits, (err) => { // once loaded, the globe knows whose shapes it drew
      $('loading').hidden = false;
      $('loading').textContent = `The globe couldn't load: ${err.message}`;
    });
  }
  for (const b of document.querySelectorAll('[data-view]')) {
    b.setAttribute('aria-pressed', String(b.dataset.view === (to3d ? '3d' : '2d')));
  }
  renderLock();
  tooltip.hidden = true;
  hidePopup();
  renderCredits();
  writeState(state);
  return to3d ? shown : Promise.resolve();
}

for (const b of document.querySelectorAll('[data-view]')) {
  b.addEventListener('click', () => {
    handedOver = false; // chosen with the switch: stays until switched back
    setMode(b.dataset.view);
  });
}
$('zoom-in').addEventListener('click', () => (is3d() ? globe.zoomBy(1.6) : view.animate({ zoom: view.getZoom() + 1, duration: 250 })));
$('zoom-out').addEventListener('click', () => (is3d() ? globe.zoomBy(1 / 1.6) : view.animate({ zoom: view.getZoom() - 1, duration: 250 })));

// ------------------------------------------------------------------ start

async function start() {
  if (narrow()) {
    setLayersCollapsed(true);
  }
  timeline.setAt(state.at);
  state.at = timeline.current();
  applyBase();
  const linkHasView = state.view !== null; // decided now: the map and globe fill state.view in as they settle
  if (state.view) {
    // the zoom-out limit first: a link saved zoomed far out (zoom below 0) would otherwise be clamped to 0
    map.updateSize();
    updateMinZoom();
    view.setCenter(state.view.center);
    view.setZoom(state.view.zoom);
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
  // the link's size comparisons, in order (so each keeps its colour), where they were left
  const savedComparisons = state.compare || [];
  (async () => {
    for (const c of savedComparisons) {
      await addComparison(c.code, c.to, c.color);
    }
  })();
  if (state.mode === '3d') {
    const linkView = linkHasView ? { ...state.view } : null;
    setMode('3d').then(() => {
      // a globe link zoomed in past the flat map's deepest zoom (an airport close-up, say): the flat map
      // clamped it, so look at the link's own scale on the globe
      if (linkView && linkView.zoom > view.getMaxZoom()) {
        const resolution = view.getResolutionForZoom(linkView.zoom);
        const { dx, dy } = visibleCenterPixel();
        const [x, y] = linkView.center;
        globe.lookAt(ol.proj.toLonLat([x + dx * resolution, y - dy * resolution], projection), resolution);
      }
    });
  }

  descriptors = layers.status === 'fulfilled' ? layers.value : [];
  keyBindings = numberKeys(descriptors);
  panel = createLayerPanel($('layer-list'), {
    descriptors, state,
    onToggle: setLayerOn,
    onOption: setOption,
    onBase: (id, on) => setBase(id, on, true),
    // a layer's list (News impact's stories): a line selects its country, whose card opens at that layer's section
    onFeed: (d, query, after, signal) => api.layerFeed(d.id, query.at, query.options, after, signal, query.region),
    onPickRegion: (code, d, { fromList = false } = {}) => {
      cardScrollsTo = d.id;
      selectCountry(code, { fromList });
    },
    keys: keyHints(keyBindings),
  });
  if (layers.status === 'rejected') {
    $('layer-list').append(line('p', `Couldn't load the layer list: ${layers.reason.message}`));
  }

  followPaused = true; // the link's own layer choices stand while it's opened
  const wanted = [...state.layers];
  state.layers.clear();
  for (const id of wanted) {
    const d = descriptors.find((x) => x.id === id);
    if (d) {
      setLayerOn(d, true);
    }
  }
  updateTimelineAvailability();
  renderCredits();
  updateHistory(); // a link into the past opens with that year's borders
  loadUpdateStatus();

  let late = false; // a country that can only be selected once the detailed shapes are in
  if (state.flight) {
    selectFlight(state.flight, { fit: !linkHasView });
  }
  else if (state.trip) {
    selectTrip(state.trip, { fit: !linkHasView });
  }
  else if (state.airport) {
    selectAirport(state.airport, { fit: !linkHasView });
  }
  else if (state.country && !selectCountry(state.country, { fit: !linkHasView })) {
    // small countries exist only in the detailed shapes, which arrive a moment later
    const code = state.country;
    state.country = null;
    late = true;
    basemap.detailReady.then(() => {
      selectCountry(code, { fit: !linkHasView });
      followPaused = false;
    });
  }
  if (!late) {
    followPaused = false; // from here on, selecting a country points Relations at it
  }
  writeState(state);
}

start();

// exposed for debugging in the browser console only
window.worldInLayers = { map, state, active, ctx, formatValue };
