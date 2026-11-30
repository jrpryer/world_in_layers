/**
 * The 3D view: the Earth as a globe (D3's orthographic projection, drawn on a canvas every frame), so it
 * can be spun and zoomed smoothly. It draws the same data as the 2D map: country shading, AREAS, LINES and
 * POINTS layers from the layer list, plus the selected country, hover outline and search pin. Hover and
 * click report hits back to main.js, which shows the same tooltips, popups and country panel as in 2D.
 *
 * Drag to spin (it keeps turning briefly when let go), wheel or pinch to zoom.
 */
import { rampColor, radiusFor, areaStep, AREA_ALPHAS, scale } from './renderers.js';
import { withAlpha } from './theme.js';

const MIN_ZOOM = 0.8;
const MAX_ZOOM = 14;
const FLY_MS = 900;
const EARTH_RADIUS = 6371008.8; // metres, to match the flat map's scale when switching

/**
 * D3 treats a polygon ring as the area on its LEFT, so a ring wound the other way would cover the whole
 * world except the country. GeoJSON files wind rings either way; flip any polygon bigger than a hemisphere.
 */
function rewind(feature) {
  if (!feature || !feature.geometry || feature.__wound) {
    return feature;
  }
  const g = feature.geometry;
  const polygons = g.type === 'Polygon' ? [g.coordinates] : g.type === 'MultiPolygon' ? g.coordinates : [];
  for (const polygon of polygons) {
    if (d3.geoArea({ type: 'Polygon', coordinates: polygon }) > 2 * Math.PI) {
      polygon.forEach((ring) => ring.reverse());
    }
  }
  Object.defineProperty(feature, '__wound', { value: true });
  return feature;
}

export function createGlobe({
  canvas, getTheme, getLayers, getShading, getSelected, getPin, getBase, getFocus, markerScale, onHover, onLeave, onClick, onViewChange,
}) {
  const ctx = canvas.getContext('2d');
  const projection = d3.geoOrthographic().clipAngle(90).precision(0.5);
  const path = d3.geoPath(projection, ctx);
  const graticule = d3.geoGraticule10();
  let countries = [];
  let bounds = [];
  let width = 0;
  let height = 0;
  let dpr = 1;
  let baseScale = 1;
  let zoom = 1;
  let rotation = [0, -15, 0];
  let hovered = null;
  let frame = 0;
  let visible = false;
  let flight = null;
  let spin = null;

  // ---------------------------------------------------------------- drawing

  function render() {
    if (visible && !frame) {
      frame = requestAnimationFrame(draw);
    }
  }

  function resize() {
    const box = canvas.getBoundingClientRect();
    dpr = window.devicePixelRatio || 1;
    width = box.width;
    height = box.height;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    baseScale = Math.min(width, height) * 0.4;
    render();
  }

  function center() {
    return [-rotation[0], -rotation[1]];
  }

  function isFacing(lonLat) {
    return d3.geoDistance(lonLat, center()) < Math.PI / 2 - 0.01;
  }

  function draw() {
    frame = 0;
    const t = getTheme();
    const base = getBase();
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);
    // the globe's middle sits at the focus point: the window's centre, or above a phone's bottom sheet
    projection.scale(baseScale * zoom).translate(getFocus?.() || [width / 2, height / 2]).rotate(rotation);
    const r = projection.scale();
    const [cx, cy] = projection.translate();

    // ocean
    ctx.beginPath();
    path({ type: 'Sphere' });
    ctx.fillStyle = t.ocean;
    ctx.fill();

    if (base.grid) {
      ctx.beginPath();
      path(graticule);
      ctx.strokeStyle = t.graticule;
      ctx.lineWidth = 1;
      ctx.stroke();
    }

    // countries, coloured by the active shading layer
    const shading = getShading();
    for (const f of countries) {
      ctx.beginPath();
      path(f);
      const props = shading ? shading.values.get(f.properties.iso) : null;
      ctx.fillStyle = props && typeof props.value === 'number' ? rampColor(props.value, shading.legend, t.ramp) : t.land;
      ctx.fill();
    }
    ctx.beginPath();
    for (const f of countries) {
      path(f);
    }
    ctx.strokeStyle = base.borders ? t.border : t.land;
    ctx.lineWidth = base.borders ? 0.7 : 0.4;
    ctx.stroke();

    // data layers: areas under lines under points
    const layers = getLayers();
    for (const { descriptor, data } of layers.filter((l) => l.descriptor.kind === 'AREAS')) {
      for (const f of data.features) {
        rewind(f);
        ctx.beginPath();
        path(f);
        ctx.fillStyle = withAlpha(t.areas, AREA_ALPHAS[areaStep(f.properties.value, data.legend || { min: 0, max: 1 })]);
        ctx.fill();
        ctx.strokeStyle = withAlpha(t.areas, 0.9);
        ctx.lineWidth = 1.2;
        ctx.stroke();
      }
    }
    for (const { data } of layers.filter((l) => l.descriptor.kind === 'LINES')) {
      for (const f of data.features) {
        ctx.beginPath();
        path(f);
        ctx.strokeStyle = withAlpha(t.lines, 0.85);
        ctx.lineWidth = 1 + scale(f.properties.value, data.legend || { min: 0, max: 1 }) * 4;
        ctx.stroke();
      }
    }
    const factor = markerScale();
    for (const { data } of layers.filter((l) => l.descriptor.kind === 'POINTS')) {
      const legend = data.legend || { min: 0, max: 1 };
      const points = data.features
        .filter((f) => f.geometry && f.geometry.type === 'Point' && isFacing(f.geometry.coordinates))
        .sort((a, b) => b.properties.value - a.properties.value); // big ones underneath
      for (const f of points) {
        const [x, y] = projection(f.geometry.coordinates);
        const radius = Math.max(3, radiusFor(f.properties.value, legend, factor));
        ctx.beginPath();
        ctx.arc(x, y, radius, 0, 2 * Math.PI);
        ctx.fillStyle = withAlpha(t.points, 0.78);
        ctx.fill();
        ctx.strokeStyle = t.surface;
        ctx.lineWidth = 1.5;
        ctx.stroke();
      }
    }

    // selection and hover outlines
    const selected = countries.find((f) => f.properties.code === getSelected());
    if (selected) {
      ctx.beginPath();
      path(selected);
      ctx.strokeStyle = t.surface;
      ctx.lineWidth = 5;
      ctx.stroke();
      ctx.strokeStyle = t.select;
      ctx.lineWidth = 2.5;
      ctx.stroke();
    }
    if (hovered && hovered.type === 'country' && hovered.feature !== selected) {
      ctx.beginPath();
      path(hovered.feature);
      ctx.strokeStyle = t.select;
      ctx.lineWidth = 1.5;
      ctx.stroke();
    }

    const pin = getPin();
    if (pin && isFacing(pin.lonLat)) {
      const [x, y] = projection(pin.lonLat);
      ctx.beginPath();
      ctx.arc(x, y, 6, 0, 2 * Math.PI);
      ctx.fillStyle = t.select;
      ctx.fill();
      ctx.strokeStyle = t.surface;
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.font = '600 13px system-ui, -apple-system, "Segoe UI", sans-serif';
      ctx.textAlign = 'center';
      ctx.lineWidth = 4;
      ctx.strokeText(pin.label, x, y - 12);
      ctx.fillStyle = t.ink;
      ctx.fillText(pin.label, x, y - 12);
    }

    // a soft light from the upper left and a darker limb make the sphere read as round
    const shade = ctx.createRadialGradient(cx - r * 0.35, cy - r * 0.4, r * 0.1, cx, cy, r);
    shade.addColorStop(0, 'rgba(255, 255, 255, 0.10)');
    shade.addColorStop(0.7, 'rgba(255, 255, 255, 0)');
    shade.addColorStop(1, 'rgba(0, 0, 0, 0.22)');
    ctx.beginPath();
    path({ type: 'Sphere' });
    ctx.fillStyle = shade;
    ctx.fill();
    ctx.strokeStyle = t.edge;
    ctx.lineWidth = 1;
    ctx.stroke();

    const now = `${rotation[0].toFixed(2)}/${rotation[1].toFixed(2)}/${zoom.toFixed(3)}`;
    if (now !== lastView) {
      lastView = now;
      onViewChange?.(viewNow());
    }
  }
  let lastView = '';

  /** Where the globe is looking, and how many metres of ground one pixel covers at the centre. */
  function viewNow() {
    return { center: center(), zoom, metresPerPixel: EARTH_RADIUS / (baseScale * zoom) };
  }

  // ---------------------------------------------------------------- hit testing

  function hitAt(x, y) {
    const layers = getLayers();
    const factor = markerScale();
    // markers first: the nearest one within its radius (plus a few pixels' grace)
    for (const { descriptor, data } of [...layers].reverse().filter((l) => l.descriptor.kind === 'POINTS')) {
      let best = null;
      for (const f of data.features) {
        if (!f.geometry || f.geometry.type !== 'Point' || !isFacing(f.geometry.coordinates)) {
          continue;
        }
        const [px, py] = projection(f.geometry.coordinates);
        const d = Math.hypot(px - x, py - y);
        const reach = Math.max(3, radiusFor(f.properties.value, data.legend || { min: 0, max: 1 }, factor)) + 5;
        if (d <= reach && (!best || d < best.d)) {
          best = { d, f };
        }
      }
      if (best) {
        return { type: 'feature', layerId: descriptor.id, properties: best.f.properties, lonLat: best.f.geometry.coordinates };
      }
    }
    const lonLat = projection.invert([x, y]);
    if (!lonLat || d3.geoDistance(lonLat, center()) > Math.PI / 2) {
      return null; // off the globe
    }
    for (const { descriptor, data } of [...layers].reverse().filter((l) => l.descriptor.kind === 'AREAS')) {
      const area = data.features.find((f) => d3.geoContains(rewind(f), lonLat));
      if (area) {
        return { type: 'feature', layerId: descriptor.id, properties: area.properties, lonLat };
      }
    }
    for (let i = 0; i < countries.length; i++) {
      const [[w, s], [e, n]] = bounds[i];
      const inBox = s <= lonLat[1] && lonLat[1] <= n && (w <= e ? w <= lonLat[0] && lonLat[0] <= e : lonLat[0] >= w || lonLat[0] <= e);
      if (inBox && d3.geoContains(countries[i], lonLat)) {
        return { type: 'country', feature: countries[i], properties: countries[i].properties, lonLat };
      }
    }
    return { type: 'ocean', lonLat };
  }

  // ---------------------------------------------------------------- interaction

  const pointers = new Map();
  let drag = null;
  let pinch = null;

  function stopMotion() {
    if (spin) {
      cancelAnimationFrame(spin);
      spin = null;
    }
    flight = null;
  }

  canvas.addEventListener('pointerdown', (event) => {
    try {
      canvas.setPointerCapture(event.pointerId); // keep receiving moves if the drag leaves the canvas
    }
    catch {
      // synthetic or already-ended pointers can't be captured; the drag still works without it
    }
    pointers.set(event.pointerId, [event.clientX, event.clientY]);
    stopMotion();
    if (pointers.size === 2) {
      const [a, b] = [...pointers.values()];
      pinch = { distance: Math.hypot(a[0] - b[0], a[1] - b[1]), zoom };
      drag = null;
    }
    else {
      drag = { x: event.clientX, y: event.clientY, moved: 0, vx: 0, vy: 0, time: performance.now() };
    }
  });

  canvas.addEventListener('pointermove', (event) => {
    const box = canvas.getBoundingClientRect();
    if (pointers.has(event.pointerId)) {
      pointers.set(event.pointerId, [event.clientX, event.clientY]);
    }
    if (pinch && pointers.size === 2) {
      const [a, b] = [...pointers.values()];
      zoom = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, pinch.zoom * Math.hypot(a[0] - b[0], a[1] - b[1]) / pinch.distance));
      render();
      return;
    }
    if (drag) {
      const dx = event.clientX - drag.x;
      const dy = event.clientY - drag.y;
      const degreesPerPixel = 180 / (Math.PI * projection.scale()); // the point under the cursor follows it
      rotation = [rotation[0] + dx * degreesPerPixel, Math.max(-89, Math.min(89, rotation[1] - dy * degreesPerPixel)), 0];
      const now = performance.now();
      const dt = Math.max(1, now - drag.time);
      drag = { x: event.clientX, y: event.clientY, moved: drag.moved + Math.abs(dx) + Math.abs(dy),
        vx: (dx * degreesPerPixel) / dt, vy: (-dy * degreesPerPixel) / dt, time: now };
      onLeave();
      render();
      return;
    }
    const hit = hitAt(event.clientX - box.left, event.clientY - box.top);
    const changed = (hit?.feature || hit?.properties) !== (hovered?.feature || hovered?.properties);
    hovered = hit && hit.type !== 'ocean' ? hit : null;
    canvas.style.cursor = hovered ? 'pointer' : 'grab';
    if (hovered) {
      onHover(hovered, event.clientX, event.clientY);
    }
    else {
      onLeave();
    }
    if (changed) {
      render();
    }
  });

  function release(event) {
    pointers.delete(event.pointerId);
    if (pinch) {
      if (pointers.size < 2) {
        pinch = null;
      }
      return;
    }
    if (!drag) {
      return;
    }
    const wasClick = drag.moved < 5;
    const { vx, vy } = drag;
    const recent = performance.now() - drag.time < 80;
    drag = null;
    if (wasClick && event.type === 'pointerup') {
      const box = canvas.getBoundingClientRect();
      onClick(hitAt(event.clientX - box.left, event.clientY - box.top), event.clientX, event.clientY);
      return;
    }
    if (recent && Math.hypot(vx, vy) > 0.005) {
      // keep turning, slowing down; capped so a hard flick can't send the globe spinning half way round
      const MAX_DEGREES_PER_FRAME = 2.5;
      let velocity = [vx * 16, vy * 16];
      const speed = Math.hypot(...velocity);
      if (speed > MAX_DEGREES_PER_FRAME) {
        velocity = velocity.map((v) => (v * MAX_DEGREES_PER_FRAME) / speed);
      }
      const step = () => {
        velocity = [velocity[0] * 0.94, velocity[1] * 0.94];
        rotation = [rotation[0] + velocity[0], Math.max(-89, Math.min(89, rotation[1] + velocity[1])), 0];
        draw();
        spin = Math.hypot(...velocity) > 0.01 ? requestAnimationFrame(step) : null;
      };
      spin = requestAnimationFrame(step);
    }
  }
  canvas.addEventListener('pointerup', release);
  canvas.addEventListener('pointercancel', release);
  canvas.addEventListener('pointerleave', () => {
    if (!drag) {
      hovered = null;
      onLeave();
      render();
    }
  });

  canvas.addEventListener('wheel', (event) => {
    event.preventDefault();
    stopMotion();
    zoom = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, zoom * Math.exp(-event.deltaY * 0.0015)));
    render();
  }, { passive: false });

  new ResizeObserver(resize).observe(canvas);

  // ---------------------------------------------------------------- flying to places

  function flyTo(lonLat, targetZoom = zoom) {
    stopMotion();
    const from = { rotation: [...rotation], zoom };
    const to = { rotation: [-lonLat[0], Math.max(-89, Math.min(89, -lonLat[1])), 0], zoom: Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, targetZoom)) };
    // turn the short way round
    while (to.rotation[0] - from.rotation[0] > 180) {
      to.rotation[0] -= 360;
    }
    while (to.rotation[0] - from.rotation[0] < -180) {
      to.rotation[0] += 360;
    }
    const interpolate = d3.interpolate(from, to);
    const start = performance.now();
    const token = {};
    flight = token;
    const step = (now) => {
      if (flight !== token) {
        return;
      }
      const k = d3.easeCubicInOut(Math.min(1, (now - start) / FLY_MS));
      const state = interpolate(k);
      rotation = state.rotation;
      zoom = state.zoom;
      draw();
      if (k < 1) {
        requestAnimationFrame(step);
      }
      else {
        flight = null;
      }
    };
    requestAnimationFrame(step);
  }

  return {
    setCountries(features) {
      countries = features.map(rewind);
      bounds = countries.map((f) => d3.geoBounds(f));
      render();
    },
    setVisible(value) {
      visible = value;
      canvas.hidden = !value;
      if (value) {
        resize();
      }
      else {
        stopMotion();
      }
    },
    render,
    /** Where the globe is looking, for switching back to 2D. */
    view: viewNow,
    /** Look at a place at a ground scale, without animating (used when switching from 2D; call once visible). */
    lookAt(lonLat, metresPerPixel) {
      rotation = [-lonLat[0], Math.max(-89, Math.min(89, -lonLat[1])), 0];
      zoom = Math.min(MAX_ZOOM, Math.max(1, EARTH_RADIUS / (metresPerPixel * baseScale))); // at least the whole globe
      render();
    },
    flyTo,
    /** Frames a [west, south, east, north] box. */
    flyToBox(bbox, lonLat) {
      if (!bbox) {
        flyTo(lonLat, Math.max(zoom, 4));
        return;
      }
      const span = Math.max(bbox[2] - bbox[0], bbox[3] - bbox[1], 1);
      flyTo([(bbox[0] + bbox[2]) / 2, (bbox[1] + bbox[3]) / 2], Math.min(MAX_ZOOM, Math.max(1, 90 / span)));
    },
    flyToCountry(code) {
      const f = countries.find((c) => c.properties.code === code);
      if (f) {
        // like the flat map, frame the largest piece (France without French Guiana, the US without Alaska)
        let shape = f;
        if (f.geometry.type === 'MultiPolygon') {
          shape = f.geometry.coordinates
            .map((coordinates) => ({ type: 'Polygon', coordinates }))
            .reduce((a, b) => (d3.geoArea(b) > d3.geoArea(a) ? b : a));
        }
        const [[w, s], [e, n]] = d3.geoBounds(shape);
        const box = w <= e ? [w, s, e, n] : [w, s, e + 360, n]; // crossing the date line
        this.flyToBox(box, d3.geoCentroid(shape));
      }
    },
    zoomBy(factor) {
      stopMotion();
      zoom = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, zoom * factor));
      render();
    },
  };
}
