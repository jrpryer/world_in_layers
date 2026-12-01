/**
 * One generic renderer per layer kind (see the Java LayerKind enum). A new layer of an existing kind needs
 * no front-end code: the renderer reads the GeoJSON conventions documented on FeatureCollection.java
 * (`value` drives colour or size, `label` is the tooltip line, `url` is the "more info" link).
 *
 * Colour rules (dataviz reference palette):
 *  - REGION_SHADING: one blue sequential ramp, 5 equal classes; countries without data keep the land colour.
 *  Any layer can be given a colour of its own from its legend (main.js, the visitor's pick): paletteOf.
 *  - AREAS: translucent aqua shapes on their own map layer; fill gets denser as `value` rises.
 *  - LINES: aqua strokes; POINTS: orange markers.
 *  Blue, orange and aqua are the three hues that stay distinguishable for colour-blind viewers in every
 *  pairing. AREAS and LINES share aqua but differ in mark (fill vs stroke). A second layer of the same kind
 *  will need a shape or texture difference rather than a fourth hue.
 *
 * Every kind except REGION_SHADING gets its own OpenLayers layer, stacked above the base map:
 * AREAS (12) < LINES (15) < POINTS (20), so small marks are never buried under large shapes.
 */
import { EQUAL_EARTH, LON_LAT } from './projection.js';
import { withAlpha, layerTheme } from './theme.js';

/** A layer's colours: the theme's, or the one the visitor picked for it from its legend (main.js). */
const paletteOf = (descriptor, ctx) => layerTheme(ctx.theme(), descriptor.id, ctx.layerColor);
import { LIVE } from './basemap.js';

// Created on first use: Equal Earth must be registered (main.js) before a format can project into it.
let format = null;
function geojson() {
  format = format || new ol.format.GeoJSON({ dataProjection: LON_LAT, featureProjection: EQUAL_EARTH });
  return format;
}

const MIN_RADIUS = 4;
const MAX_RADIUS = 14;

export function scale(value, legend) {
  const span = legend.max - legend.min || 1;
  return Math.min(1, Math.max(0, (value - legend.min) / span));
}

/** Log scale for values spanning orders of magnitude. With min 0 (counts) it uses log(1 + v). */
function logOf(legend) {
  return legend.min > 0 ? (v) => Math.log10(Math.max(v, legend.min)) : (v) => Math.log10(Math.max(v, 0) + 1);
}

/** Where a value sits along the legend's scale, 0 to 1. */
function position(value, legend) {
  if (legend.scale === 'log') {
    const f = logOf(legend);
    const span = f(legend.max) - f(legend.min) || 1;
    return Math.min(1, Math.max(0, (f(value) - f(legend.min)) / span));
  }
  return scale(value, legend);
}

/** The value at a position 0..1 along the legend's scale (for tick labels). */
function valueAt(t, legend) {
  if (legend.scale === 'log') {
    if (legend.min > 0) {
      const lo = Math.log10(legend.min);
      return 10 ** (lo + t * (Math.log10(legend.max) - lo));
    }
    return 10 ** (t * Math.log10(legend.max + 1)) - 1;
  }
  return legend.min + (legend.max - legend.min) * t;
}

/** Ramp steps used for named classes: spread across the ramp, skipping the faintest step. */
function categoryIndex(i, count, rampLength) {
  return count === 1 ? rampLength - 1 : Math.round(1 + (i * (rampLength - 2)) / (count - 1));
}

export function rampColor(value, legend, ramp) {
  const categories = legend.categories || [];
  if (categories.length) {
    let i = categories.findIndex((c) => c.value === value);
    if (i < 0) {
      i = categories.reduce((best, c, k) => (Math.abs(c.value - value) < Math.abs(categories[best].value - value) ? k : best), 0);
    }
    return ramp[categoryIndex(i, categories.length, ramp.length)];
  }
  const index = Math.min(ramp.length - 1, Math.floor(position(value, legend) * ramp.length));
  return ramp[index];
}

/** Marker radius in pixels. `sizeFactor` shrinks markers on small maps (phones) so they don't bury the land. */
export function radiusFor(value, legend, sizeFactor = 1) {
  return (MIN_RADIUS + scale(value, legend) * (MAX_RADIUS - MIN_RADIUS)) * sizeFactor;
}

export function createRenderer(descriptor, ctx) {
  switch (descriptor.kind) {
    case 'REGION_SHADING': return shadingRenderer(descriptor, ctx);
    case 'AREAS': return areasRenderer(descriptor, ctx);
    case 'LINES': return linesRenderer(descriptor, ctx);
    case 'POINTS': return pointsRenderer(descriptor, ctx);
    default: throw new Error(`No renderer for layer kind ${descriptor.kind}`);
  }
}

/** Colours the base map's country shapes. Only one shading layer is on at a time. */
function shadingRenderer(descriptor, ctx) {
  let current = null;
  let visible = true;
  const apply = () => {
    ctx.basemap.setShading(current && visible
      ? { values: current.values, colorFor: (v) => rampColor(v, current.legend, paletteOf(descriptor, ctx).ramp) }
      : null);
  };
  return {
    show(data) {
      const values = new Map();
      for (const f of data.features) {
        values.set(f.properties.region, f.properties);
      }
      current = { values, legend: data.legend || { min: 0, max: 1 } };
      apply();
    },
    setVisible(v) {
      visible = v;
      apply();
    },
    setStale() {
      // keep the previous colours on screen until the new values arrive
    },
    restyle: apply,
    destroy() {
      ctx.basemap.setShading(null);
    },
  };
}

const Z_INDEX = { AREAS: 12, LINES: 15, POINTS: 20 };

/** Fill opacity for AREAS: five steps from faint to dense; shapes without a value use the middle step. */
export const AREA_ALPHAS = [0.14, 0.24, 0.34, 0.44, 0.54];

export function areaStep(value, legend) {
  return typeof value === 'number' ? Math.min(AREA_ALPHAS.length - 1, Math.floor(scale(value, legend) * AREA_ALPHAS.length)) : 2;
}

function vectorRenderer(descriptor, ctx, styleFor) {
  const source = new ol.source.Vector();
  let legend = { min: 0, max: 1 };
  let cache = new Map();
  const layer = new ol.layer.Vector({
    ...LIVE,
    source,
    zIndex: Z_INDEX[descriptor.kind],
    properties: { hit: 'feature', layerId: descriptor.id },
    style: (feature) => styleFor(feature, legend, cache),
  });
  ctx.map.addLayer(layer);
  return {
    show(data) {
      legend = data.legend || legend;
      cache = new Map();
      source.clear(true);
      source.addFeatures(geojson().readFeatures(data));
    },
    setVisible: (v) => layer.setVisible(v),
    // while new data loads, the old marks stay at reduced opacity instead of vanishing
    setStale: (stale) => layer.setOpacity(stale ? 0.35 : 1),
    restyle() {
      cache = new Map();
      layer.changed();
    },
    destroy: () => ctx.map.removeLayer(layer),
  };
}

/**
 * Marker shapes, so point layers that share the points colour stay apart: a feature's `marker` property
 * picks one (earthquakes are circles, volcanoes triangles, fire squares squares, airports diamonds). Squares
 * are drawn a little smaller: they stand for areas packed side by side. Diamonds are small: there are
 * thousands of airports, and their size only tells large from small.
 */
export const MARKER_SIZE = { circle: 1, triangle: 1.25, square: 0.8, diamond: 0.45 };

/** A marker's colour: travel diamonds (airports) are gold; the hazards and news markers share the points orange. */
export function markerColor(marker, t) {
  return marker === 'diamond' ? t.travel : t.points;
}

function pointsRenderer(descriptor, ctx) {
  return vectorRenderer(descriptor, ctx, (feature, legend, cache) => {
    const marker = MARKER_SIZE[feature.get('marker')] ? feature.get('marker') : 'circle';
    const radius = Math.max(3, Math.round(radiusFor(feature.get('value'), legend, ctx.markerScale()) * MARKER_SIZE[marker] * 2) / 2);
    const key = `${marker}|${radius}`;
    let style = cache.get(key);
    if (!style) {
      const t = paletteOf(descriptor, ctx);
      const fill = new ol.style.Fill({ color: withAlpha(markerColor(marker, t), 0.78) });
      const stroke = new ol.style.Stroke({ color: t.surface, width: 1.5 }); // a ring separates overlapping markers
      const image = marker === 'circle'
        ? new ol.style.Circle({ radius, fill, stroke })
        : new ol.style.RegularShape({ points: marker === 'triangle' ? 3 : 4, radius, angle: marker === 'square' ? Math.PI / 4 : 0, fill, stroke }); // a diamond is a square on its corner
      style = new ol.style.Style({
        image,
        zIndex: -Math.round(radius * 10), // big markers underneath, small ones on top
      });
      cache.set(key, style);
    }
    return style;
  });
}

function areasRenderer(descriptor, ctx) {
  return vectorRenderer(descriptor, ctx, (feature, legend, cache) => {
    const step = areaStep(feature.get('value'), legend);
    let style = cache.get(step);
    if (!style) {
      const t = paletteOf(descriptor, ctx);
      style = new ol.style.Style({
        fill: new ol.style.Fill({ color: withAlpha(t.areas, AREA_ALPHAS[step]) }),
        stroke: new ol.style.Stroke({ color: withAlpha(t.areas, 0.9), width: 1.25 }),
        zIndex: step, // denser (higher-value) shapes draw on top of fainter ones
      });
      cache.set(step, style);
    }
    return style;
  });
}

function linesRenderer(descriptor, ctx) {
  return vectorRenderer(descriptor, ctx, (feature, legend, cache) => {
    const width = Math.round((1 + scale(feature.get('value'), legend) * 4) * 2) / 2;
    let style = cache.get(width);
    if (!style) {
      style = new ol.style.Style({ stroke: new ol.style.Stroke({ color: withAlpha(paletteOf(descriptor, ctx).lines, 0.85), width }) });
      cache.set(width, style);
    }
    return style;
  });
}

// ------------------------------------------------------------------ legends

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

/** 83%, 6.2, 1,234, 3.26 USD, 0.0077 USD, depending on the legend's range. */
export function formatValue(value, legend) {
  const unit = legend.unit || '';
  const wholeNumbers = Number.isInteger(legend.min) && Number.isInteger(legend.max)
    && (legend.max - legend.min >= 10 || legend.scale === 'log');
  const abs = Math.abs(value);
  let text;
  if (abs >= 10_000) {
    // big counts (e.g. population) as 68M or 1.4B, short enough for a legend tick
    text = value.toLocaleString('en', { notation: 'compact', maximumSignificantDigits: 2 });
  }
  else if (wholeNumbers || abs >= 100) {
    text = Math.round(value).toLocaleString('en');
  }
  else if (abs !== 0 && abs < 1) {
    // two significant digits, never scientific notation: 0.0077, 0.00000058
    text = value.toLocaleString('en', { maximumSignificantDigits: 2, maximumFractionDigits: 20 });
  }
  else if (legend.scale === 'log') {
    text = String(Number(value.toFixed(2)));
  }
  else {
    text = value.toFixed(1);
  }
  return `${text}${unit}`;
}

/** The legend for a layer's current data, built from its `legend` member. */
export function legendElement(descriptor, data, ctx) {
  const legend = data.legend;
  if (!legend) {
    return null;
  }
  const t = paletteOf(descriptor, ctx);
  const root = el('div', 'legend');
  root.append(el('div', 'legend-title', legend.title));

  if (descriptor.kind === 'REGION_SHADING' && legend.categories?.length) {
    const classes = el('div', 'legend-categories');
    legend.categories.forEach((category, i) => {
      const item = el('span');
      const swatch = el('i');
      swatch.style.background = t.ramp[categoryIndex(i, legend.categories.length, t.ramp.length)];
      item.append(swatch, document.createTextNode(category.label));
      classes.append(item);
    });
    const noData = el('span');
    const noDataSwatch = el('i');
    noDataSwatch.style.background = t.land;
    noData.append(noDataSwatch, document.createTextNode('Not used'));
    classes.append(noData);
    root.append(colorTarget(classes, descriptor, ctx));
  }
  else if (descriptor.kind === 'REGION_SHADING') {
    const ramp = el('div', 'legend-ramp');
    for (const color of t.ramp) {
      const swatch = el('span');
      swatch.style.background = color;
      ramp.append(swatch);
    }
    const ticks = el('div', 'legend-ticks');
    for (let i = 0; i <= t.ramp.length; i++) {
      ticks.append(el('span', null, formatValue(valueAt(i / t.ramp.length, legend), legend)));
    }
    const noData = el('div', 'legend-nodata');
    noData.append(el('i'), document.createTextNode(legend.scale === 'log' ? 'No data · log scale' : 'No data'));
    root.append(colorTarget(ramp, descriptor, ctx), ticks, noData);
  }
  else if (descriptor.kind === 'AREAS') {
    const ramp = el('div', 'legend-ramp');
    for (const alpha of AREA_ALPHAS) {
      const swatch = el('span');
      swatch.style.background = withAlpha(t.areas, alpha);
      swatch.style.boxShadow = `inset 0 0 0 1px ${withAlpha(t.areas, 0.9)}`;
      ramp.append(swatch);
    }
    const ticks = el('div', 'legend-ticks');
    ticks.append(el('span', null, formatValue(legend.min, legend)), el('span', null, formatValue(legend.max, legend)));
    root.append(colorTarget(ramp, descriptor, ctx), ticks);
  }
  else if (descriptor.kind === 'POINTS') {
    const sizes = el('div', 'legend-sizes');
    const marker = MARKER_SIZE[data.features[0]?.properties?.marker] ? data.features[0].properties.marker : 'circle';
    // named classes (airports: small, medium, large) where the layer has them, else low, middle and high
    const steps = legend.categories?.length
      ? legend.categories.map((c) => [c.value, c.label])
      : [legend.min, (legend.min + legend.max) / 2, legend.max].map((v) => [v, formatValue(v, legend)]);
    for (const [value, caption] of steps) {
      const figure = el('figure');
      const dot = el('i', `marker-${marker}`);
      const d = Math.max(3, radiusFor(value, legend, ctx.markerScale()) * MARKER_SIZE[marker]) * 2;
      dot.style.width = `${d}px`;
      dot.style.height = `${d}px`;
      dot.style.background = withAlpha(markerColor(marker, t), 0.78);
      figure.append(dot, el('figcaption', null, caption));
      sizes.append(figure);
    }
    root.append(colorTarget(sizes, descriptor, ctx));
  }
  else if (descriptor.kind === 'LINES') {
    const sizes = el('div', 'legend-sizes legend-line');
    for (const value of [legend.min, legend.max]) {
      const figure = el('figure');
      const line = el('i');
      line.style.borderTopWidth = `${1 + scale(value, legend) * 4}px`;
      line.style.borderTopColor = t.lines;
      figure.append(line, el('figcaption', null, formatValue(value, legend)));
      sizes.append(figure);
    }
    root.append(colorTarget(sizes, descriptor, ctx));
  }
  return root;
}

/**
 * The coloured part of a legend (the ramp, the class swatches, the sample markers or lines) as a button that
 * opens the colour picker for the layer (ctx.pickColor, main.js): the visitor can give layers colours of their own.
 */
function colorTarget(node, descriptor, ctx) {
  if (!ctx.pickColor) {
    return node;
  }
  node.classList.add('legend-colors');
  node.title = `Click to change the colour of ${descriptor.title}`;
  node.tabIndex = 0;
  node.setAttribute('role', 'button');
  node.setAttribute('aria-label', `Change the colour of ${descriptor.title}`);
  const pick = () => ctx.pickColor(descriptor, node);
  node.addEventListener('click', pick);
  node.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      pick();
    }
  });
  return node;
}
