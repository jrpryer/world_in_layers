/**
 * The Equal Earth projection (EPSG:8857), endorsed by the UN General Assembly in 2026.
 * OpenLayers has no built-in Equal Earth, so it is defined with proj4 and registered with OpenLayers.
 * All data arrives as longitude/latitude (EPSG:4326) and is projected in the browser.
 */
export const EQUAL_EARTH = 'EPSG:8857';
export const LON_LAT = 'EPSG:4326';

const DEFINITION = '+proj=eqearth +lon_0=0 +x_0=0 +y_0=0 +ellps=WGS84 +datum=WGS84 +units=m +no_defs +type=crs';

let registered = null;

/** Registers the projection once and returns it (with its full-world extent set). */
export function registerEqualEarth() {
  if (registered) {
    return registered;
  }
  proj4.defs(EQUAL_EARTH, DEFINITION);
  ol.proj.proj4.register(proj4);
  const [xMax] = project([180, 0]);
  const [, yMax] = project([0, 90]);
  registered = ol.proj.get(EQUAL_EARTH);
  registered.setExtent([-xMax, -yMax, xMax, yMax]);
  registered.setWorldExtent([-180, -90, 180, 90]);
  return registered;
}

/** [lon, lat] -> projected [x, y] */
export function project(lonLat) {
  return proj4(LON_LAT, EQUAL_EARTH, lonLat);
}

/** The outline of the whole Earth: the ±180° meridians, which bow outward in Equal Earth. */
export function sphereRing(stepDegrees = 1) {
  const ring = [];
  for (let lat = -90; lat <= 90; lat += stepDegrees) {
    ring.push(project([-180, lat]));
  }
  for (let lat = 90; lat >= -90; lat -= stepDegrees) {
    ring.push(project([180, lat]));
  }
  ring.push(ring[0]);
  return ring;
}

/** Latitude/longitude grid lines as projected coordinate arrays. */
export function graticuleLines(stepDegrees = 30) {
  const lines = [];
  for (let lon = -180 + stepDegrees; lon < 180; lon += stepDegrees) {
    const line = [];
    for (let lat = -90; lat <= 90; lat += 2) {
      line.push(project([lon, lat]));
    }
    lines.push(line);
  }
  for (let lat = -90 + stepDegrees; lat < 90; lat += stepDegrees) {
    const line = [];
    for (let lon = -180; lon <= 180; lon += 2) {
      line.push(project([lon, lat]));
    }
    lines.push(line);
  }
  return lines;
}
