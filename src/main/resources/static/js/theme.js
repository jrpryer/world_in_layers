/**
 * Map colours come from CSS custom properties (css/map.css), so light and dark mode are defined in one
 * place. The canvas can't read CSS by itself, so this module copies the values into a plain object.
 */
export function readTheme() {
  const css = getComputedStyle(document.documentElement);
  const v = (name) => css.getPropertyValue(name).trim();
  return {
    surface: v('--surface'),
    ink: v('--ink'),
    ocean: v('--map-ocean'),
    land: v('--map-land'),
    border: v('--map-border'),
    graticule: v('--map-graticule'),
    edge: v('--map-edge'),
    select: v('--map-select'),
    points: v('--series-points'),
    travel: v('--series-travel'),
    lines: v('--series-lines'),
    areas: v('--series-areas'),
    ramp: [1, 2, 3, 4, 5].map((i) => v(`--ramp-${i}`)),
  };
}

/** Calls back when the visitor's OS switches between light and dark. */
export function onThemeChange(callback) {
  window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', callback);
}

/** '#rrggbb' + alpha -> 'rgba(r, g, b, a)' */
export function withAlpha(hex, alpha) {
  const n = parseInt(hex.replace('#', ''), 16);
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`;
}

const rgb = (hex) => {
  const n = parseInt(hex.replace('#', ''), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
};

/** Two '#rrggbb' colours mixed: `amount` 0 is all `a`, 1 all `b`. */
function mix(a, b, amount) {
  const [x, y] = [rgb(a), rgb(b)];
  return `#${x.map((c, i) => Math.round(c + (y[i] - c) * amount).toString(16).padStart(2, '0')).join('')}`;
}

/** Whether a theme is the dark one (its card surface is dark). */
export function isDark(t) {
  const [r, g, b] = rgb(t.surface);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b < 128;
}

/**
 * A five-step shading ramp from one colour (a layer the visitor recoloured), running the way the theme's own
 * ramp does: light to dark on the light map (higher values darker), dark to light on the dark one (higher
 * values brighter). The chosen colour is the middle step.
 */
export function rampFrom(hex, t) {
  return isDark(t)
    ? [mix(hex, '#000000', 0.55), mix(hex, '#000000', 0.3), hex, mix(hex, '#ffffff', 0.25), mix(hex, '#ffffff', 0.5)]
    : [mix(hex, '#ffffff', 0.62), mix(hex, '#ffffff', 0.36), hex, mix(hex, '#000000', 0.3), mix(hex, '#000000', 0.55)];
}

/**
 * Layers' own default colours, in place of the theme's shared blue ramp, so shading layers don't all look alike
 * (chosen by the user, 2026-12-01). Each still builds its ramp for the light or dark map (rampFrom), and a
 * visitor can pick another from the legend; Reset comes back here. Layers not listed keep the theme's colours.
 */
export const LAYER_COLORS = {
  'currency-areas': '#82c91e',
  'currency-value': '#2f9e44',
  languages: '#1098ad',
  population: '#8c5a3c',
  relations: '#d6336c',
  'travel-advisories': '#e03131',
};

/**
 * The theme's colours for one data layer: with the colour the visitor picked for it (if any) in place of its
 * series colours (`layerColor(id)` gives '#rrggbb' or nothing).
 */
export function layerTheme(t, id, layerColor) {
  const color = layerColor?.(id);
  return color ? { ...t, ramp: rampFrom(color, t), points: color, travel: color, lines: color, areas: color } : t;
}
