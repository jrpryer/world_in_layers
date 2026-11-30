/**
 * The base map: ocean (the Earth's outline), latitude/longitude grid, country shapes and their borders,
 * plus the hover/selection outlines. Region-shading layers colour these same country shapes, so a new
 * shading layer only has to send values per country code.
 *
 * Shapes come from Natural Earth (prepared by scripts/PrepareMapData.java): 1:110m for the world view and
 * 1:50m once zoomed in. The detailed file loads in the background after the map first appears.
 */
import { EQUAL_EARTH, LON_LAT, sphereRing, graticuleLines } from './projection.js';
import { getJson } from './api.js';

/** Metres per pixel; zoomed in further than this, the 1:50m shapes replace the 1:110m ones. */
const DETAIL_RESOLUTION = 9000;

export function createBasemap(getTheme) {
  const format = new ol.format.GeoJSON({ dataProjection: LON_LAT, featureProjection: EQUAL_EARTH });
  const lowSource = new ol.source.Vector();
  const highSource = new ol.source.Vector();
  const highlightSource = new ol.source.Vector();
  const byCode = new Map();

  let shading = null; // { values: Map<iso, properties>, colorFor(value) }
  let bordersVisible = true;
  let selectedCode = null;
  let hoveredCode = null;
  let countryStyles = new Map();
  let fixed = buildFixedStyles(getTheme());

  function buildFixedStyles(t) {
    return {
      ocean: new ol.style.Style({ fill: new ol.style.Fill({ color: t.ocean }) }),
      edge: new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.edge, width: 1 }) }),
      graticule: new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.graticule, width: 1 }) }),
      hover: [new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.select, width: 1.5 }) })],
      // a surface-coloured halo under the outline keeps it visible on both light and dark fills
      selected: [
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.surface, width: 5 }) }),
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.select, width: 2.5 }) }),
      ],
    };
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
    source: new ol.source.Vector({ features: [sphere] }),
    style: () => fixed.ocean,
    zIndex: 0,
  });
  const graticule = new ol.layer.Vector({
    source: new ol.source.Vector({ features: graticuleLines().map((c) => new ol.Feature(new ol.geom.LineString(c))) }),
    style: () => fixed.graticule,
    zIndex: 1,
  });
  const low = new ol.layer.Vector({
    source: lowSource, style: countryStyle, zIndex: 2, minResolution: DETAIL_RESOLUTION,
    properties: { hit: 'country' },
  });
  const high = new ol.layer.Vector({
    source: highSource, style: countryStyle, zIndex: 2, maxResolution: DETAIL_RESOLUTION,
    properties: { hit: 'country' },
  });
  const edge = new ol.layer.Vector({
    source: new ol.source.Vector({ features: [sphere.clone()] }),
    style: () => fixed.edge,
    zIndex: 3,
  });
  const highlight = new ol.layer.Vector({
    source: highlightSource,
    style: (f) => (f.get('role') === 'selected' ? fixed.selected : fixed.hover),
    zIndex: 9,
  });

  function index(source) {
    for (const feature of source.getFeatures()) {
      byCode.set(feature.get('code'), feature); // the 1:50m feature replaces the 1:110m one
    }
  }

  function updateHighlight() {
    highlightSource.clear(true);
    const add = (code, role) => {
      const feature = byCode.get(code);
      if (feature) {
        highlightSource.addFeature(new ol.Feature({ geometry: feature.getGeometry(), role }));
      }
    };
    if (hoveredCode && hoveredCode !== selectedCode) {
      add(hoveredCode, 'hover');
    }
    if (selectedCode) {
      add(selectedCode, 'selected');
    }
  }

  function repaintCountries() {
    low.changed();
    high.changed();
  }

  let resolveDetail;
  const detailReady = new Promise((resolve) => { resolveDetail = resolve; });

  return {
    layers: [ocean, graticule, low, high, edge, highlight],
    detailReady,

    /** Loads the world-view shapes (awaited) and starts loading the detailed ones in the background. */
    async load() {
      const world = await getJson('/data/countries-110m.json');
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

    /** Every country/territory with a name, for the search box. */
    countries() {
      return [...byCode.values()]
        .map((f) => ({ code: f.get('code'), iso: f.get('iso'), name: f.get('name') }))
        .filter((c) => c.name)
        .sort((a, b) => a.name.localeCompare(b.name));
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

    setHovered(code) {
      if (code !== hoveredCode) {
        hoveredCode = code;
        updateHighlight();
      }
    },
    setSelected(code) {
      selectedCode = code;
      updateHighlight();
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

    applyTheme() {
      fixed = buildFixedStyles(getTheme());
      countryStyles = new Map();
      for (const layer of [ocean, graticule, low, high, edge, highlight]) {
        layer.changed();
      }
    },
  };
}
