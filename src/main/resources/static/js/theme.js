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
