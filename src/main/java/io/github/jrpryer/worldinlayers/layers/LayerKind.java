package io.github.jrpryer.worldinlayers.layers;

/**
 * How the map draws a layer. Each kind has one generic renderer in the front end (static/js/renderers.js),
 * and every layer except REGION_SHADING is drawn on its own map layer, above the base map.
 */
public enum LayerKind {
	/**
	 * Colour the base map's existing country shapes by a value (choropleth), e.g. the share of people
	 * speaking a language. Features carry a {@code region} code and no geometry. Only one shading layer is
	 * on at a time, because two colour scales on the same countries can't be read together.
	 */
	REGION_SHADING,
	/**
	 * Shapes with their own outlines, independent of country borders: storm or flood zones, wildfire
	 * perimeters, language areas, historical empires. Features carry Polygon/MultiPolygon geometry.
	 * Several AREAS layers can be on at once.
	 */
	AREAS,
	/** Lines between or along places, e.g. relations between two countries, plate boundaries, routes. */
	LINES,
	/** Markers at locations, e.g. earthquakes or disaster alerts. */
	POINTS
}
