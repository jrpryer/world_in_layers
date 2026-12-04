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
  let hoveredPast = null; // a state of the shown past year under the mouse (CShapes feature)
  let selectedPast = null;
  let selectedPlaces = [];
  let historyActive = false; // the timeline is in the past: that year's borders replace today's lines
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
      // time zones: every other zone faintly tinted so the bands read, with dashed edges
      zoneTinted: new ol.style.Style({
        fill: new ol.style.Fill({ color: withAlpha(t.select, 0.07) }),
        stroke: new ol.style.Stroke({ color: withAlpha(t.select, 0.35), width: 0.8, lineDash: [4, 4] }),
      }),
      zonePlain: new ol.style.Style({
        stroke: new ol.style.Stroke({ color: withAlpha(t.select, 0.35), width: 0.8, lineDash: [4, 4] }),
      }),
      history: new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.border, width: 0.9 }) }),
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
    // today's borders are drawn unless they're switched off or the timeline shows another year's
    const lines = bordersVisible && !historyActive;
    const key = `${fill}|${lines}`;
    let style = countryStyles.get(key);
    if (!style) {
      style = new ol.style.Style({
        fill: new ol.style.Fill({ color: fill }),
        // With borders hidden, a stroke in the fill colour still hides hairline seams between neighbours.
        stroke: new ol.style.Stroke({ color: lines ? t.border : fill, width: lines ? 0.75 : 0.5 }),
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
  // ~4,400 outlines, drawn once into an image that is reused until the view moves: as an ordinary vector
  // layer they were all redrawn whenever anything changed, e.g. the hover outline on every mouse move
  const subdivisions = new ol.layer.VectorImage({
    imageRatio: 1.5, // a margin round the screen, so short pans don't show a blank edge before the redraw
    source: subdivisionSource,
    style: () => fixed.subdivision,
    zIndex: 4,
    visible: false,
    properties: { hit: 'subdivision' },
  });
  // time zones and a past year's borders: drawn once into an image that's reused until the view moves
  const timezoneSource = new ol.source.Vector();
  const timezones = new ol.layer.VectorImage({
    imageRatio: 1.5,
    source: timezoneSource,
    style: (f) => (Math.floor(f.get('zone')) % 2 !== 0 ? fixed.zoneTinted : fixed.zonePlain),
    zIndex: 3.5,
    visible: false,
  });
  const historySource = new ol.source.Vector();
  const history = new ol.layer.VectorImage({
    imageRatio: 1.5,
    source: historySource,
    style: () => fixed.history,
    zIndex: 2.5,
    visible: false,
  });

  const highlight = new ol.layer.Vector({
    ...LIVE,
    source: highlightSource,
    style: (f) => fixed[f.get('role')] || fixed.hover,
    zIndex: 9,
  });
  const pin = new ol.layer.Vector({ ...LIVE, source: pinSource, style: pinStyle, zIndex: 30 });

  // a flight: its great-circle route, its two airports and, while airborne, the plane (Flights tool)
  const routeSource = new ol.source.Vector();
  function routeStyle(feature) {
    const t = getTheme();
    const role = feature.get('role');
    if (role === 'line') {
      return [
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.surface, width: 5 }) }),
        new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.travel, width: 2.5, lineDash: feature.get('flown') ? undefined : [6, 6] }) }),
      ];
    }
    if (role === 'walk') {
      // the walk between two gates of a trip's connection: dotted, inside the airport
      return new ol.style.Style({ stroke: new ol.style.Stroke({ color: t.travel, width: 3, lineDash: [1, 5], lineCap: 'round' }) });
    }
    if (role === 'plane') {
      return new ol.style.Style({
        text: new ol.style.Text({
          text: '✈', font: '22px system-ui, "Segoe UI Symbol", sans-serif', rotation: ((feature.get('track') || 90) - 90) * Math.PI / 180,
          fill: new ol.style.Fill({ color: t.travel }), stroke: new ol.style.Stroke({ color: t.surface, width: 3 }),
        }),
        zIndex: 2,
      });
    }
    return new ol.style.Style({ // an airport at either end
      image: new ol.style.Circle({ radius: 5, fill: new ol.style.Fill({ color: t.travel }), stroke: new ol.style.Stroke({ color: t.surface, width: 2 }) }),
      text: new ol.style.Text({
        text: feature.get('label'), font: '600 13px system-ui, -apple-system, "Segoe UI", sans-serif', offsetY: -15,
        fill: new ol.style.Fill({ color: t.ink }), stroke: new ol.style.Stroke({ color: t.surface, width: 4 }),
      }),
      zIndex: 1,
    });
  }
  const route = new ol.layer.Vector({ ...LIVE, source: routeSource, style: routeStyle, zIndex: 29 });

  // planes heard near the open airport (Flights tool, live map extras): gold, turned to their heading
  const planeSource = new ol.source.Vector();
  const planeStyles = new Map();
  function planeStyle(feature) {
    const heading = Math.round((feature.get('track') ?? 90) / 5) * 5;
    const key = `${heading}|${feature.get('onGround')}`;
    if (!planeStyles.has(key)) {
      const t = getTheme();
      planeStyles.set(key, new ol.style.Style({
        text: new ol.style.Text({
          text: '✈', font: '16px system-ui, "Segoe UI Symbol", sans-serif', rotation: ((heading - 90) * Math.PI) / 180,
          fill: new ol.style.Fill({ color: feature.get('onGround') ? withAlpha(t.ink, 0.55) : t.travel }),
          stroke: new ol.style.Stroke({ color: t.surface, width: 3 }),
        }),
      }));
    }
    return planeStyles.get(key);
  }
  const planes = new ol.layer.Vector({ ...LIVE, source: planeSource, style: planeStyle, zIndex: 28 });

  // size comparisons (compare.js): bright copies of countries or states, dragged about to compare true sizes
  const compareSource = new ol.source.Vector();
  function compareStyle(feature) {
    const t = getTheme();
    if (feature.get('role') === 'label') {
      return new ol.style.Style({
        text: new ol.style.Text({
          text: feature.get('label'), font: '700 12px system-ui, -apple-system, "Segoe UI", sans-serif', overflow: true,
          fill: new ol.style.Fill({ color: t.ink }), stroke: new ol.style.Stroke({ color: t.surface, width: 3.5 }),
        }),
      });
    }
    const color = feature.get('color');
    return new ol.style.Style({ fill: new ol.style.Fill({ color: withAlpha(color, 0.55) }), stroke: new ol.style.Stroke({ color, width: 1.5 }) });
  }
  const compare = new ol.layer.Vector({ ...LIVE, source: compareSource, style: compareStyle, zIndex: 27 });

  /** A lon/lat path as line pieces, split where it crosses the 180° meridian so it doesn't streak across the map. */
  function splitAtAntimeridian(path) {
    const pieces = [[]];
    for (let i = 0; i < path.length; i++) {
      const [lon, lat] = path[i];
      const prev = path[i - 1];
      if (prev && Math.abs(lon - prev[0]) > 180) {
        const edge = prev[0] > 0 ? 180 : -180;
        const span = 360 - Math.abs(lon - prev[0]);
        const crossLat = prev[1] + (lat - prev[1]) * ((180 - Math.abs(prev[0])) / span);
        pieces.at(-1).push([edge, crossLat]);
        pieces.push([[-edge, crossLat]]);
      }
      pieces.at(-1).push([lon, lat]);
    }
    return pieces.filter((p) => p.length > 1).map((p) => p.map((c) => ol.proj.fromLonLat(c, EQUAL_EARTH)));
  }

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
    else if (hoveredPast && hoveredPast !== selectedPast) {
      add(hoveredPast.getGeometry(), 'hover');
    }
    else if (hoveredCode && hoveredCode !== selectedCode && byCode.has(hoveredCode)) {
      add(byCode.get(hoveredCode).getGeometry(), 'hover');
    }
    if (selectedCode && byCode.has(selectedCode)) {
      // with a place chosen inside the country, the country's own outline steps back
      add(byCode.get(selectedCode).getGeometry(), selectedPlaces.length ? 'hover' : 'selected');
    }
    if (selectedPast) {
      add(selectedPast.getGeometry(), selectedPlaces.length ? 'hover' : 'selected');
    }
    for (const place of selectedPlaces) {
      add(place.getGeometry(), 'place');
    }
  }

  /** The largest piece of a shape (the US without Alaska), for framing it. */
  function mainPiece(geometry) {
    return geometry.getType() === 'MultiPolygon' ? geometry.getPolygons().reduce((a, b) => (b.getArea() > a.getArea() ? b : a)) : geometry;
  }

  /**
   * How a shape divides among today's countries, from a grid of sample points over it: [{ feature, share }]
   * with the biggest share first. A few hundred point lookups, quick enough to run on a click.
   */
  function todaysCountriesIn(geometry, samplesPerSide = 40) {
    const [minX, minY, maxX, maxY] = geometry.getExtent();
    const counts = new Map();
    let inside = 0;
    for (let i = 0; i < samplesPerSide; i++) {
      for (let j = 0; j < samplesPerSide; j++) {
        const point = [minX + ((i + 0.5) * (maxX - minX)) / samplesPerSide, minY + ((j + 0.5) * (maxY - minY)) / samplesPerSide];
        if (!geometry.intersectsCoordinate(point)) {
          continue;
        }
        inside++;
        const country = lowSource.getFeaturesAtCoordinate(point)[0];
        if (country) {
          counts.set(country, (counts.get(country) || 0) + 1);
        }
      }
    }
    return [...counts.entries()].map(([feature, n]) => ({ feature, share: n / Math.max(1, inside) }))
      .sort((a, b) => b.share - a.share);
  }

  function repaintCountries() {
    low.changed();
    high.changed();
  }

  let resolveDetail;
  const detailReady = new Promise((resolve) => { resolveDetail = resolve; });
  let subdivisionsLoading = null;
  let timezonesLoading = null;

  function loadTimezones() {
    timezonesLoading = timezonesLoading || getJson('/data/timezones.json').then((data) => {
      timezoneSource.addFeatures(format.readFeatures(data));
    }).catch((err) => {
      timezonesLoading = null;
      throw err;
    });
    return timezonesLoading;
  }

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
    layers: [ocean, graticule, low, high, history, edge, timezones, subdivisions, highlight, compare, planes, route, pin],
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
      history.setVisible(visible && historyActive);
      repaintCountries();
    },

    /**
     * Draws a past year's borders instead of today's (plain GeoJSON features in longitude/latitude, as in
     * data/borders-history.json), or today's again with null. Countries keep today's shapes underneath, so
     * selection and shading still work by today's country.
     */
    setHistory(features) {
      historySource.clear(true);
      historyActive = Boolean(features);
      if (features) {
        historySource.addFeatures(format.readFeatures({ type: 'FeatureCollection', features }));
      }
      history.setVisible(bordersVisible && historyActive);
      countryStyles = new Map();
      repaintCountries();
    },
    /** The state of the shown past year at a map coordinate (e.g. under the mouse), if any. */
    historyAtCoordinate: (coordinate) => (historyActive && coordinate ? historySource.getFeaturesAtCoordinate(coordinate)[0] || null : null),
    /** The shown year's version of a state, by CShapes' state code (gwcode). */
    historyFeatureByState: (gwcode) => historySource.getFeatures().find((f) => f.get('gwcode') === gwcode) || null,
    /** The shown year's state with this version key ("365:1946-01-01"), e.g. one picked on the globe. */
    historyFeatureByKey: (key) => historySource.getFeatures().find((f) => f.get('key') === key) || null,
    setHoveredPast(feature) {
      if (feature !== hoveredPast) {
        hoveredPast = feature;
        hoveredCode = null;
        hoveredSubdivision = null;
        updateHighlight();
      }
    },
    setSelectedPast(feature) {
      selectedPast = feature;
      updateHighlight();
    },
    /**
     * Today's countries covering a past state: [{ feature, share }], biggest share first, plus whether one of
     * them is essentially the same country (each covers at least 85% of the other), e.g. France in 1950.
     */
    todaysCountriesFor(pastFeature) {
      const parts = todaysCountriesIn(pastFeature.getGeometry());
      const top = parts[0];
      let same = null;
      if (top && top.share >= 0.85) {
        // the reverse check: how much of today's country (its main piece) lies inside the past state
        const today = mainPiece(top.feature.getGeometry());
        const [minX, minY, maxX, maxY] = today.getExtent();
        let insidePast = 0;
        let total = 0;
        for (let i = 0; i < 25; i++) {
          for (let j = 0; j < 25; j++) {
            const point = [minX + ((i + 0.5) * (maxX - minX)) / 25, minY + ((j + 0.5) * (maxY - minY)) / 25];
            if (today.intersectsCoordinate(point)) {
              total++;
              if (pastFeature.getGeometry().intersectsCoordinate(point)) {
                insidePast++;
              }
            }
          }
        }
        if (total && insidePast / total >= 0.85) {
          same = top.feature;
        }
      }
      return { parts: parts.filter((p) => p.share >= 0.02), same };
    },
    /** Zooms to a past state's largest piece, like fitCountry. */
    fitPast(view, pastFeature, padding, { animate = true } = {}) {
      view.fit(mainPiece(pastFeature.getGeometry()).getExtent(), { padding, maxZoom: 5, ...(animate ? { duration: 700 } : {}) });
    },

    /** Shows or hides the time zones; loads them the first time. */
    /**
     * The time zones shapes span (a country, a state, or a group of states such as Scotland): [{ zone, label,
     * share }], biggest share first, with zone the standard offset in hours. Each piece's own middle always
     * counts, so small islands aren't missed; big pieces are also sampled on a grid. A zone touched only by a
     * few grid points along an edge (under 3%) is dropped as an artefact of the simplified outlines.
     * Loads the zones if they aren't yet.
     */
    async timezonesIn(geometries) {
      await loadTimezones();
      const counts = new Map();
      const anchors = new Set();
      const labels = new Map();
      let total = 0;
      const count = (point, anchor) => {
        const zone = timezoneSource.getFeaturesAtCoordinate(point)[0];
        if (zone) {
          counts.set(zone.get('zone'), (counts.get(zone.get('zone')) || 0) + 1);
          labels.set(zone.get('zone'), zone.get('label'));
          if (anchor) {
            anchors.add(zone.get('zone'));
          }
        }
        total++;
      };
      for (const geometry of geometries) {
        const polygons = geometry.getType() === 'MultiPolygon' ? geometry.getPolygons() : [geometry];
        for (const polygon of polygons) {
          count(polygon.getInteriorPoint().getCoordinates().slice(0, 2), true);
          if (polygon.getArea() > 2e10) { // bigger than about 140 km across
            const [minX, minY, maxX, maxY] = polygon.getExtent();
            for (let i = 0; i < 12; i++) {
              for (let j = 0; j < 12; j++) {
                const point = [minX + ((i + 0.5) * (maxX - minX)) / 12, minY + ((j + 0.5) * (maxY - minY)) / 12];
                if (polygon.intersectsCoordinate(point)) {
                  count(point, false);
                }
              }
            }
          }
        }
      }
      return [...counts.entries()]
        .map(([zone, n]) => ({ zone, label: labels.get(zone), share: n / Math.max(1, total) }))
        .filter((z) => anchors.has(z.zone) || z.share >= 0.03)
        .sort((a, b) => b.share - a.share);
    },
    /** The time zone at a [lon, lat] point (loads the zones if needed). */
    async timezoneAt(lonLat) {
      await loadTimezones();
      return timezoneSource.getFeaturesAtCoordinate(ol.proj.fromLonLat(lonLat, EQUAL_EARTH))[0] || null;
    },

    setTimezonesVisible(visible) {
      timezones.setVisible(visible);
      return visible ? loadTimezones() : Promise.resolve();
    },
    /** The time zone at a map coordinate, once they're loaded. */
    timezoneAtCoordinate: (coordinate) => (coordinate ? timezoneSource.getFeaturesAtCoordinate(coordinate)[0] || null : null),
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
    /** The state or province under a [lon, lat] point, once they're loaded. */
    subdivisionAt: (lonLat) => subdivisionSource.getFeaturesAtCoordinate(ol.proj.fromLonLat(lonLat, EQUAL_EARTH))[0] || null,
    /** The same for a map coordinate (Equal Earth metres), e.g. under the mouse. */
    subdivisionAtCoordinate: (coordinate) => (coordinate ? subdivisionSource.getFeaturesAtCoordinate(coordinate)[0] || null : null),
    /** The country at a map coordinate, in whichever detail is drawn at this resolution (metres per pixel). */
    countryAtCoordinate(coordinate, resolution) {
      if (!coordinate) {
        return null;
      }
      const detailed = resolution < DETAIL_RESOLUTION && highSource.getFeatures().length > 0;
      return (detailed ? highSource : lowSource).getFeaturesAtCoordinate(coordinate)[0] || null;
    },
    /** Every subdivision in a group such as "GB|Scotland" or "ES|Canary Islands". */
    subdivisionGroup(key) {
      const [iso, name] = key.split('|');
      return [...subdivisionByCode.values()].filter((f) => f.get('iso') === iso
        && (f.get('unit') === name || f.get('region') === name));
    },

    setHovered(code) {
      if (code !== hoveredCode || hoveredSubdivision || hoveredPast) {
        hoveredCode = code;
        hoveredSubdivision = null;
        hoveredPast = null;
        updateHighlight();
      }
    },
    setHoveredSubdivision(feature) {
      if (feature !== hoveredSubdivision) {
        hoveredSubdivision = feature;
        hoveredCode = null;
        hoveredPast = null;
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
    /** The codes of the chosen states or regions, for the globe. */
    selectedPlaceCodes: () => selectedPlaces.map((f) => f.get('code')),

    /**
     * Draws a flight, or clears it with null: { flown: [[lon, lat]...], ahead: [[lon, lat]...], ends: [{ lonLat,
     * label }], plane: { lonLat, track } | null }. The part flown is solid, the rest dashed. A trip adds its other
     * legs: done (flown, solid) and others (dashed), each a list of paths, and walks between gates (dotted).
     */
    setRoute(flight) {
      routeSource.clear(true);
      if (!flight) {
        return;
      }
      const lines = [[flight.flown, true], [flight.ahead, false], ...(flight.done || []).map((p) => [p, true]),
        ...(flight.others || []).map((p) => [p, false])];
      for (const [path, flown] of lines) {
        if (path?.length > 1) {
          routeSource.addFeature(new ol.Feature({ geometry: new ol.geom.MultiLineString(splitAtAntimeridian(path)), role: 'line', flown }));
        }
      }
      for (const path of flight.walks || []) {
        if (path.length > 1) {
          routeSource.addFeature(new ol.Feature({ geometry: new ol.geom.LineString(path.map((p) => ol.proj.fromLonLat(p, EQUAL_EARTH))), role: 'walk' }));
        }
      }
      for (const end of flight.ends) {
        routeSource.addFeature(new ol.Feature({ geometry: new ol.geom.Point(ol.proj.fromLonLat(end.lonLat, EQUAL_EARTH)), role: 'end', label: end.label }));
      }
      if (flight.plane) {
        routeSource.addFeature(new ol.Feature({ geometry: new ol.geom.Point(ol.proj.fromLonLat(flight.plane.lonLat, EQUAL_EARTH)), role: 'plane', track: flight.plane.track }));
      }
    },

    /** Planes near the open airport: [{ callsign, position: { lon, lat, track, onGround } }], or [] to clear. */
    setPlanes(list) {
      planeSource.clear(true);
      planeSource.addFeatures((list || []).map((p) => new ol.Feature({
        geometry: new ol.geom.Point(ol.proj.fromLonLat([p.position.lon, p.position.lat], EQUAL_EARTH)),
        callsign: p.callsign, track: p.position.track, onGround: p.position.onGround,
      })));
    },

    /** The callsign of the plane drawn at a pixel of the flat map, if any (only a handful are drawn, so a pixel test is cheap). */
    planeAtPixel(olMap, pixel) {
      const hit = olMap.forEachFeatureAtPixel(pixel, (f) => f, { layerFilter: (l) => l === planes, hitTolerance: 6 });
      return hit?.get('callsign') || null;
    },

    /** Fits the view to a lon/lat path (a flight's route). */
    fitPath(view, path, padding, { animate = true } = {}) {
      const coords = splitAtAntimeridian(path).flat();
      if (coords.length) {
        view.fit(ol.extent.boundingExtent(coords), { padding, maxZoom: 7, ...(animate ? { duration: 700 } : {}) });
      }
    },

    /**
     * The size-comparison copies (compare.js), already moved and cut for this map:
     * [{ id, color, label, polygons: lon/lat polygon coordinates, labelAt: [lon, lat] }].
     */
    setComparisons(items) {
      compareSource.clear(true);
      compareSource.addFeatures(items.flatMap((c) => [
        new ol.Feature({ geometry: new ol.geom.MultiPolygon(c.polygons).transform(LON_LAT, EQUAL_EARTH), id: c.id, color: c.color, role: 'shape' }),
        new ol.Feature({ geometry: new ol.geom.Point(ol.proj.fromLonLat(c.labelAt, EQUAL_EARTH)), id: c.id, label: c.label, role: 'label' }),
      ]));
    },

    /** The id of the comparison copy under a pixel (the top one), or null. */
    comparisonAt(olMap, pixel) {
      let id = null;
      olMap.forEachFeatureAtPixel(pixel, (f) => {
        id = f.get('id');
        return true;
      }, { layerFilter: (layer) => layer === compare, hitTolerance: 2 });
      return id;
    },

    /** A feature's shape in lon/lat polygon coordinates (for a comparison copy): [[outer, holes...], ...]. */
    lonLatPolygons(feature) {
      const g = feature.getGeometry().clone().transform(EQUAL_EARTH, LON_LAT);
      return g.getType() === 'Polygon' ? [g.getCoordinates()] : g.getType() === 'MultiPolygon' ? g.getCoordinates() : [];
    },

    /** Drops a labelled pin, e.g. on a city or mountain found with the search box. */
    setPin(lonLat, label) {
      pinSource.clear(true);
      if (lonLat) {
        pinSource.addFeature(new ol.Feature({ geometry: new ol.geom.Point(ol.proj.fromLonLat(lonLat, EQUAL_EARTH)), label }));
      }
    },

    /**
     * Zooms to a country. For countries in several pieces (e.g. the US with Alaska) it frames the largest.
     * With animate false it jumps there at once (used to work out the globe's framing on the hidden flat map).
     */
    fitCountry(view, code, padding, { animate = true } = {}) {
      const feature = byCode.get(code);
      if (!feature) {
        return;
      }
      let geometry = feature.getGeometry();
      if (geometry.getType() === 'MultiPolygon') {
        geometry = geometry.getPolygons().reduce((a, b) => (b.getArea() > a.getArea() ? b : a));
      }
      // capped so neighbouring countries stay in view for context
      view.fit(geometry.getExtent(), { padding, maxZoom: 5, ...(animate ? { duration: 700 } : {}) });
    },

    /** Zooms to a [west, south, east, north] box in degrees, or to a point when the box is tiny. */
    fitLonLat(view, bbox, lonLat, padding, maxZoom = 6, { animate = true } = {}) {
      if (bbox && bbox[2] - bbox[0] > 0.05 && bbox[3] - bbox[1] > 0.05) {
        const extent = ol.proj.transformExtent(bbox, LON_LAT, EQUAL_EARTH, 16);
        view.fit(extent, { padding, maxZoom, ...(animate ? { duration: 700 } : {}) });
      }
      else {
        const target = { center: ol.proj.fromLonLat(lonLat, EQUAL_EARTH), zoom: Math.max(view.getZoom(), 5) };
        if (animate) {
          view.animate({ ...target, duration: 700 });
        }
        else {
          view.setCenter(target.center);
          view.setZoom(target.zoom);
        }
      }
    },

    applyTheme() {
      fixed = buildFixedStyles(getTheme());
      countryStyles = new Map();
      planeStyles.clear();
      for (const layer of [ocean, graticule, low, high, history, edge, timezones, subdivisions, highlight, compare, planes, route, pin]) {
        layer.changed();
      }
    },
  };
}
