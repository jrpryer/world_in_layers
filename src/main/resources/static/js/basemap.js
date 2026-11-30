/**
 * The base map: ocean (the Earth's outline), latitude/longitude grid, country shapes and their borders,
 * optional subdivisions (states, provinces, counties...), the hover/selection outlines, and the search pin.
 * Region-shading layers colour the country shapes, so a new shading layer only has to send values per
 * country code.
 *
 * Shapes come from Natural Earth (prepared by scripts/PrepareMapData.java): 1:110m for the world view and
 * 1:50m once zoomed in. The detailed file loads in the background after the map first appears; the
 * subdivisions load the first time they are switched on.
 */
import { EQUAL_EARTH, LON_LAT, sphereRing, graticuleLines } from './projection.js';
import { getJson } from './api.js';
import { withAlpha } from './theme.js';

/**
 * Redraw vector layers on every frame while panning or zooming. OpenLayers' default stretches a snapshot and
 * redraws only when the movement stops, which looks stuck; these layers are light enough to draw live.
 */
export const LIVE = { updateWhileAnimating: true, updateWhileInteracting: true };

/** Metres per pixel; zoomed in further than this, the 1:50m shapes replace the 1:110m ones. */
const DETAIL_RESOLUTION = 9000;

const INVISIBLE = 'rgba(0, 0, 0, 0)'; // a fill that can't be seen but can still be hovered and clicked

export function createBasemap(getTheme) {
  const format = new ol.format.GeoJSON({ dataProjection: LON_LAT, featureProjection: EQUAL_EARTH });
  const lowSource = new ol.source.Vector();
  const highSource = new ol.source.Vector();
  const subdivisionSource = new ol.source.Vector();
  const highlightSource = new ol.source.Vector();
  const pinSource = new ol.source.Vector();
  const byCode = new Map();
  const subdivisionByCode = new Map();

  let shading = null; // { values: Map<iso, properties>, colorFor(value) }
  let bordersVisible = true;
  let selectedCode = null;
  let hoveredCode = null;
  let hoveredSubdivision = null;
  let selectedPlaces = [];
  let countryStyles = new Map();
  let fixed = buildFixedStyles(getTheme());

  function buildFixedStyles(t) {
    return {
      ocean: new ol.style.Style({ fill: new ol.style.Fill({ color: t.ocean }) }),
      edge: new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.edge, width: 1 }) }),
      graticule: new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.graticule, width: 1 }) }),
      subdivision: new ol.style.Style({
        fill: new ol.style.Fill({ color: INVISIBLE }),
        stroke: new ol.style.Stroke({ color: t.border, width: 0.6, lineDash: [3, 3] }),
      }),
      hover: [new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.select, width: 1.5 }) })],
      // a surface-coloured halo under the outline keeps it visible on both light and dark fills
      selected: [
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.surface, width: 5 }) }),
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.select, width: 2.5 }) }),
      ],
      // a chosen state or region (possibly many pieces, e.g. Scotland's 32 council areas): a translucent
      // fill reads as one area without drawing every internal border
      place: new ol.style.Style({
        fill: new ol.style.Fill({ color: withAlpha(t.select, 0.28) }),
        stroke: new ol.style.Stroke({ color: withAlpha(t.select, 0.5), width: 0.6 }),
      }),
    };
  }

  function pinStyle(feature) {
    const t = getTheme();
    return new ol.style.Style({
      image: new ol.style.Circle({
        radius: 6,
        fill: new ol.style.Fill({ color: t.select }),
        stroke: new ol.style.Stroke({ color: t.surface, width: 2 }),
      }),
      text: new ol.style.Text({
        text: feature.get('label'),
        font: '600 13px system-ui, -apple-system, "Segoe UI", sans-serif',
        offsetY: -16,
        fill: new ol.style.Fill({ color: t.ink }),
        stroke: new ol.style.Stroke({ color: t.surface, width: 4 }),
      }),
    });
  }

  function countryStyle(feature) {
    const t = getTheme();
    let fill = t.land;
    if (shading) {
      const props = shading.values.get(feature.get('iso'));
      if (props && typeof props.value === 'number') {
        fill = shading.colorFor(props.value);
      }
    }
    const key = `${fill}|${bordersVisible}`;
    let style = countryStyles.get(key);
    if (!style) {
      style = new ol.style.Style({
        fill: new ol.style.Fill({ color: fill }),
        // With borders hidden, a stroke in the fill colour still hides hairline seams between neighbours.
        stroke: new ol.style.Stroke({ color: bordersVisible ? t.border : fill, width: bordersVisible ? 0.75 : 0.5 }),
      });
      countryStyles.set(key, style);
    }
    return style;
  }

  const sphere = new ol.Feature(new ol.geom.Polygon([sphereRing()]));
  const ocean = new ol.layer.Vector({
    ...LIVE,
    source: new ol.source.Vector({ features: [sphere] }),
    style: () => fixed.ocean,
    zIndex: 0,
  });
  const graticule = new ol.layer.Vector({
    ...LIVE,
    source: new ol.source.Vector({ features: graticuleLines().map((c) => new ol.Feature(new ol.geom.LineString(c))) }),
    style: () => fixed.graticule,
    zIndex: 1,
  });
  const low = new ol.layer.Vector({
    ...LIVE,
    source: lowSource, style: countryStyle, zIndex: 2, minResolution: DETAIL_RESOLUTION,
    properties: { hit: 'country' },
  });
  const high = new ol.layer.Vector({
    ...LIVE,
    source: highSource, style: countryStyle, zIndex: 2, maxResolution: DETAIL_RESOLUTION,
    properties: { hit: 'country' },
  });
  const edge = new ol.layer.Vector({
    ...LIVE,
    source: new ol.source.Vector({ features: [sphere.clone()] }),
    style: () => fixed.edge,
    zIndex: 3,
  });
  // ~4,400 outlines: redrawn when movement stops rather than on every frame, to keep panning smooth
  const subdivisions = new ol.layer.Vector({
    updateWhileAnimating: false,
    updateWhileInteracting: false,
    source: subdivisionSource,
    style: () => fixed.subdivision,
    zIndex: 4,
    visible: false,
    properties: { hit: 'subdivision' },
  });
  const highlight = new ol.layer.Vector({
    ...LIVE,
    source: highlightSource,
    style: (f) => fixed[f.get('role')] || fixed.hover,
    zIndex: 9,
  });
  const pin = new ol.layer.Vector({ ...LIVE, source: pinSource, style: pinStyle, zIndex: 30 });

  function index(source) {
    for (const feature of source.getFeatures()) {
      byCode.set(feature.get('code'), feature); // the 1:50m feature replaces the 1:110m one
    }
  }

  function updateHighlight() {
    highlightSource.clear(true);
    const add = (geometry, role) => highlightSource.addFeature(new ol.Feature({ geometry, role }));
    if (hoveredSubdivision) {
      add(hoveredSubdivision.getGeometry(), 'hover');
    }
    else if (hoveredCode && hoveredCode !== selectedCode && byCode.has(hoveredCode)) {
      add(byCode.get(hoveredCode).getGeometry(), 'hover');
    }
    if (selectedCode && byCode.has(selectedCode)) {
      // with a place chosen inside the country, the country's own outline steps back
      add(byCode.get(selectedCode).getGeometry(), selectedPlaces.length ? 'hover' : 'selected');
    }
    for (const place of selectedPlaces) {
      add(place.getGeometry(), 'place');
    }
  }

  function repaintCountries() {
    low.changed();
    high.changed();
  }

  let resolveDetail;
  const detailReady = new Promise((resolve) => { resolveDetail = resolve; });
  let subdivisionsLoading = null;
  let worldGeoJson = null; // the raw 1:110m countries in longitude/latitude, for the 3D globe

  function loadSubdivisions() {
    if (!subdivisionsLoading) {
      subdivisionsLoading = getJson('/data/subdivisions.json').then((data) => {
        subdivisionSource.addFeatures(format.readFeatures(data));
        for (const f of subdivisionSource.getFeatures()) {
          subdivisionByCode.set(f.get('code'), f);
        }
      });
    }
    return subdivisionsLoading;
  }

  return {
    layers: [ocean, graticule, low, high, edge, subdivisions, highlight, pin],
    detailReady,

    /** Loads the world-view shapes (awaited) and starts loading the detailed ones in the background. */
    async load() {
      const world = await getJson('/data/countries-110m.json');
      worldGeoJson = world;
      lowSource.addFeatures(format.readFeatures(world));
      index(lowSource);
      getJson('/data/countries-50m.json')
        .then((detail) => {
          highSource.addFeatures(format.readFeatures(detail));
          index(highSource);
          updateHighlight();
        })
        .catch((err) => console.warn('Detailed borders failed to load; keeping the world-view shapes.', err))
        .finally(resolveDetail);
    },

    feature: (code) => byCode.get(code),
    /** The world-view country shapes as plain GeoJSON (longitude/latitude), for the globe. */
    worldGeoJson: () => worldGeoJson,

    /** The country feature for an ISO code (most country codes are ISO codes; a few places have none). */
    countryForIso(iso) {
      if (!iso) {
        return null;
      }
      if (byCode.has(iso)) {
        return byCode.get(iso);
      }
      return [...byCode.values()].find((f) => f.get('iso') === iso) || null;
    },

    setShading(next) {
      shading = next;
      repaintCountries();
    },
    shadingFor: (iso) => (shading ? shading.values.get(iso) : undefined),
    hasShading: () => shading !== null,

    setBordersVisible(visible) {
      bordersVisible = visible;
      repaintCountries();
    },
    setGraticuleVisible(visible) {
      graticule.setVisible(visible);
    },

    /** Shows or hides states/provinces/regions; loads them the first time. */
    setSubdivisionsVisible(visible) {
      subdivisions.setVisible(visible);
      return visible ? loadSubdivisions() : Promise.resolve();
    },
    loadSubdivisions,
    subdivision: (code) => subdivisionByCode.get(code),
    /** Every subdivision in a group such as "GB|Scotland" or "ES|Canary Islands". */
    subdivisionGroup(key) {
      const [iso, name] = key.split('|');
      return [...subdivisionByCode.values()].filter((f) => f.get('iso') === iso
        && (f.get('unit') === name || f.get('region') === name));
    },

    setHovered(code) {
      if (code !== hoveredCode || hoveredSubdivision) {
        hoveredCode = code;
        hoveredSubdivision = null;
        updateHighlight();
      }
    },
    setHoveredSubdivision(feature) {
      if (feature !== hoveredSubdivision) {
        hoveredSubdivision = feature;
        hoveredCode = null;
        updateHighlight();
      }
    },
    setSelected(code) {
      selectedCode = code;
      updateHighlight();
    },
    /** Outlines a chosen state or region (several features for a group such as Scotland). */
    setSelectedPlaces(features) {
      selectedPlaces = features || [];
      updateHighlight();
    },

    /** Drops a labelled pin, e.g. on a city or mountain found with the search box. */
    setPin(lonLat, label) {
      pinSource.clear(true);
      if (lonLat) {
        pinSource.addFeature(new ol.Feature({ geometry: new ol.geom.Point(ol.proj.fromLonLat(lonLat, EQUAL_EARTH)), label }));
      }
    },

    /** Zooms to a country. For countries in several pieces (e.g. the US with Alaska) it frames the largest. */
    fitCountry(view, code, padding) {
      const feature = byCode.get(code);
      if (!feature) {
        return;
      }
      let geometry = feature.getGeometry();
      if (geometry.getType() === 'MultiPolygon') {
        geometry = geometry.getPolygons().reduce((a, b) => (b.getArea() > a.getArea() ? b : a));
      }
      // capped so neighbouring countries stay in view for context
      view.fit(geometry.getExtent(), { padding, duration: 700, maxZoom: 5 });
    },

    /** Zooms to a [west, south, east, north] box in degrees, or to a point when the box is tiny. */
    fitLonLat(view, bbox, lonLat, padding, maxZoom = 6) {
      if (bbox && bbox[2] - bbox[0] > 0.05 && bbox[3] - bbox[1] > 0.05) {
        const extent = ol.proj.transformExtent(bbox, LON_LAT, EQUAL_EARTH, 16);
        view.fit(extent, { padding, duration: 700, maxZoom });
      }
      else {
        view.animate({ center: ol.proj.fromLonLat(lonLat, EQUAL_EARTH), zoom: Math.max(view.getZoom(), 5), duration: 700 });
      }
    },

    applyTheme() {
      fixed = buildFixedStyles(getTheme());
      countryStyles = new Map();
      for (const layer of [ocean, graticule, low, high, edge, subdivisions, highlight, pin]) {
        layer.changed();
      }
    },
  };
}
