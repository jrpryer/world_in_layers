/**
 * Size comparisons: a brightly coloured copy of a country or state that can be slid anywhere on the map, to see
 * its true size against what's there. The flat map is Equal Earth, which already draws every country at its true
 * relative size; the copy makes the comparison direct (the United States laid over North Africa).
 *
 * The copy keeps its area exactly. It's moved over the sphere, not across the screen: along its meridian to the
 * new latitude, then round the Earth's axis to the new longitude, so north stays up at its middle. Then it's
 * projected afresh: on the flat map it bends to the local distortion as anything drawn there does; on the globe
 * it keeps its true shape too.
 *
 * Shapes here are GeoJSON-style polygon coordinate arrays in longitude/latitude: polygon = [outer ring, holes...].
 */
const RAD = Math.PI / 180;
const EARTH_KM = 6371;

/** One colour per copy: bright in both themes, and none of them the map's selection blue. */
export const COMPARE_COLORS = ['#f2c12e', '#e8590c', '#d6336c', '#2f9e44', '#7048e8', '#1098ad'];
export const MAX_COMPARISONS = COMPARE_COLORS.length;

const unit = ([lon, lat]) => {
  const p = lat * RAD;
  const l = lon * RAD;
  return [Math.cos(p) * Math.cos(l), Math.cos(p) * Math.sin(l), Math.sin(p)];
};
/** [lon, lat] of a direction (any length: a sum of unit vectors works as well as a unit vector) */
const lonLatOf = ([x, y, z]) => [Math.atan2(y, x) / RAD, Math.atan2(z, Math.hypot(x, y)) / RAD];

/** Great-circle distance in km. */
export function km(a, b) {
  const [x1, y1, z1] = unit(a);
  const [x2, y2, z2] = unit(b);
  return EARTH_KM * Math.acos(Math.max(-1, Math.min(1, x1 * x2 + y1 * y2 + z1 * z2)));
}

/** The middle of a ring: the mean of its points on the sphere, so it works across the 180° meridian too. */
export function middleOf(ring) {
  let x = 0;
  let y = 0;
  let z = 0;
  for (const point of ring) {
    const [a, b, c] = unit(point);
    x += a;
    y += b;
    z += c;
  }
  return lonLatOf([x, y, z]);
}

/** A ring's area on the sphere, in km² (spherical excess, as OpenLayers' getArea does it). */
function ringArea(ring) {
  let sum = 0;
  for (let i = 0; i < ring.length - 1; i++) {
    const [l1, p1] = ring[i];
    const [l2, p2] = ring[i + 1];
    sum += (l2 - l1) * RAD * (2 + Math.sin(p1 * RAD) + Math.sin(p2 * RAD));
  }
  return Math.abs((sum * EARTH_KM * EARTH_KM) / 2);
}

export function polygonArea(polygon) {
  return polygon.reduce((area, ring, i) => (i === 0 ? area + ringArea(ring) : area - ringArea(ring)), 0);
}

/**
 * The part of a country to compare: its largest piece with the pieces near it (Sicily with Italy, Hokkaido with
 * Japan, Northern Ireland with Great Britain), not far-off ones (Alaska, French Guiana), which would drag along an
 * ocean away. Specks under 0.2% of the largest piece are left out. `partial` is true when a real part (over 2% of
 * the whole) was left out, so the list can say "main part".
 */
export function mainPart(polygons) {
  const sized = polygons.map((p) => ({ p, area: polygonArea(p), middle: middleOf(p[0]) }));
  const total = sized.reduce((sum, s) => sum + s.area, 0);
  const main = sized.reduce((a, b) => (b.area > a.area ? b : a));
  const reach = Math.max(...main.p[0].map((point) => km(main.middle, point))) + 800;
  const kept = sized.filter((s) => s === main || (s.area >= main.area * 0.002 && km(main.middle, s.middle) <= reach));
  const keptArea = kept.reduce((sum, s) => sum + s.area, 0);
  return { polygons: kept.map((s) => s.p), area: keptArea, partial: total - keptArea > total * 0.02, middle: main.middle };
}

/**
 * The move taking `from` to `to` ([lon, lat]): round the axis to longitude 0, along that meridian by the change in
 * latitude, round to the new longitude. A rotation of the sphere, so it keeps every distance and area.
 */
export function mover(from, to) {
  const a = -from[0] * RAD;
  const d = (to[1] - from[1]) * RAD;
  const b = to[0] * RAD;
  const [ca, sa, cd, sd, cb, sb] = [Math.cos(a), Math.sin(a), Math.cos(d), Math.sin(d), Math.cos(b), Math.sin(b)];
  return (point) => {
    let [x, y, z] = unit(point);
    [x, y] = [x * ca - y * sa, x * sa + y * ca];
    [x, z] = [x * cd - z * sd, x * sd + z * cd];
    [x, y] = [x * cb - y * sb, x * sb + y * cb];
    return lonLatOf([x, y, z]);
  };
}

/** Whether [lon, lat] lies in a polygon (inside its outer ring, outside its holes); plain longitudes, no wrapping. */
function inPolygon(polygon, [x, y]) {
  const inRing = (ring) => {
    let inside = false;
    for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
      const [xi, yi] = ring[i];
      const [xj, yj] = ring[j];
      if ((yi > y) !== (yj > y) && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) {
        inside = !inside;
      }
    }
    return inside;
  };
  return inRing(polygon[0]) && !polygon.slice(1).some(inRing);
}

/** A ring with continuous longitudes (179° then 181°, not then -179°), its first point within 180° of `near`. */
function unwrap(ring, near) {
  const out = [];
  for (const [lon, lat] of ring) {
    let l = lon;
    const prev = out.length ? out[out.length - 1][0] : near;
    while (l - prev > 180) {
      l -= 360;
    }
    while (prev - l > 180) {
      l += 360;
    }
    out.push([l, lat]);
  }
  return out;
}

/**
 * The shape moved so its middle is at `to`, with continuous longitudes (it may run past ±180°: the globe draws
 * that as it is; the flat map cuts it, see splitAt180). Null if a pole would fall inside it there: a shape over a
 * pole can't be drawn as a polygon of longitudes and latitudes.
 */
export function moveShape(shape, to) {
  const back = mover(to, shape.middle);
  for (const pole of [[0, 90], [0, -90]]) {
    const at = back(pole);
    if (shape.polygons.some((p) => inPolygon(p, at))) {
      return null;
    }
  }
  const move = mover(shape.middle, to);
  return shape.polygons.map((polygon) => polygon.map((ring) => unwrap(ring.map(move), to[0])));
}

/** Clips a ring to one side of a meridian (Sutherland-Hodgman), adding points up the cut so it follows the curve. */
function clipRing(ring, keep, lon) {
  const out = [];
  const cut = (a, b) => [lon, a[1] + ((b[1] - a[1]) * (lon - a[0])) / (b[0] - a[0])];
  const push = (point) => {
    const prev = out[out.length - 1];
    if (prev && prev[0] === lon && point[0] === lon) {
      // along the cut: points every degree, as the 180° meridian is a curve on the flat map
      const steps = Math.floor(Math.abs(point[1] - prev[1]));
      for (let s = 1; s < steps; s++) {
        out.push([lon, prev[1] + (Math.sign(point[1] - prev[1]) * s)]);
      }
    }
    out.push(point);
  };
  for (let i = 0; i < ring.length - 1; i++) {
    const a = ring[i];
    const b = ring[i + 1];
    if (keep(a)) {
      push(a);
      if (!keep(b)) {
        push(cut(a, b));
      }
    }
    else if (keep(b)) {
      push(cut(a, b));
    }
  }
  if (out.length) {
    out.push(out[0]);
  }
  return out;
}

/** For the flat map: the pieces of a moved shape cut at the 180° meridian, so none streaks across the map. */
export function splitAt180(polygons) {
  const out = [];
  for (const polygon of polygons) {
    const lons = polygon[0].map(([lon]) => lon);
    const shifts = [0];
    if (Math.max(...lons) > 180) {
      shifts.push(-360);
    }
    if (Math.min(...lons) < -180) {
      shifts.push(360);
    }
    for (const shift of shifts) {
      const [outer, ...holes] = polygon
        .map((ring) => ring.map(([lon, lat]) => [lon + shift, lat]))
        .map((ring) => clipRing(clipRing(ring, ([lon]) => lon <= 180, 180), ([lon]) => lon >= -180, -180));
      if (outer.length >= 4) { // nothing of this piece on this side: skip it (its holes can't stand alone)
        out.push([outer, ...holes.filter((ring) => ring.length >= 4)]);
      }
    }
  }
  return out;
}

/** "8.08M km²", "551K km²", "41.5K km²" */
export function areaText(km2) {
  if (km2 >= 1e6) {
    return `${(km2 / 1e6).toFixed(km2 >= 1e7 ? 1 : 2)}M km²`;
  }
  if (km2 >= 1e3) {
    return `${(km2 / 1e3).toFixed(km2 >= 1e5 ? 0 : 1)}K km²`;
  }
  return `${Math.round(km2).toLocaleString()} km²`;
}

/** The same in square miles, for the tooltip. */
export function areaTextMiles(km2) {
  return areaText(km2 / 2.589988).replace('km²', 'sq mi');
}
