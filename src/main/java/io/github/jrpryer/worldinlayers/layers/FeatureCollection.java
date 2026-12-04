package io.github.jrpryer.worldinlayers.layers;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A GeoJSON FeatureCollection (RFC 7946), the format every layer returns, plus two extra members
 * (GeoJSON allows them): a {@code legend} describing the value scale for this particular response, and an
 * optional {@code summary} table shown under the legend (e.g. "Most valuable currencies today").
 *
 * <p>Property conventions the map's generic renderers rely on:
 * <ul>
 *   <li>{@code value}: the number that drives colour (region shading, areas) or size (points, lines)</li>
 *   <li>{@code label}: one line shown in the hover tooltip</li>
 *   <li>{@code url}: optional "more info" link shown when the feature is clicked</li>
 * </ul>
 */
public record FeatureCollection(String type, List<Feature> features, Legend legend, Summary summary) {

	public static FeatureCollection of(List<Feature> features) {
		return of(features, null, null);
	}

	public static FeatureCollection of(List<Feature> features, Legend legend) {
		return of(features, legend, null);
	}

	public static FeatureCollection of(List<Feature> features, Legend legend, Summary summary) {
		return new FeatureCollection("FeatureCollection", List.copyOf(features), legend, summary);
	}

	/**
	 * How to read {@code value}: e.g. "Share of population that speaks Spanish", unit "%", 0 to 100.
	 *
	 * @param title      what the colour or size means
	 * @param unit       unit appended to numbers, e.g. "%"; may be empty
	 * @param min        value at the light end of the colour scale (or smallest marker)
	 * @param max        value at the dark end (or largest marker)
	 * @param scale      {@code "linear"}, or {@code "log"} for values spanning many orders of magnitude
	 *                   (exchange rates, story counts), so small differences at the low end stay visible
	 * @param categories when set, {@code value} is one of these named classes instead of a continuous number,
	 *                   e.g. 1 = "Also used", 2 = "Main currency"; the legend shows one swatch per class
	 */
	public record Legend(String title, String unit, double min, double max, String scale, List<Category> categories) {

		public Legend {
			scale = scale == null ? "linear" : scale;
			categories = categories == null ? List.of() : List.copyOf(categories);
		}

		/** A continuous linear scale. */
		public Legend(String title, String unit, double min, double max) {
			this(title, unit, min, max, "linear", List.of());
		}

		/** A continuous logarithmic scale. */
		public static Legend log(String title, String unit, double min, double max) {
			return new Legend(title, unit, min, max, "log", List.of());
		}

		/** Named classes, lowest value first. */
		public static Legend categories(String title, List<Category> categories) {
			double min = categories.stream().mapToDouble(Category::value).min().orElse(0);
			double max = categories.stream().mapToDouble(Category::value).max().orElse(1);
			return new Legend(title, "", min, max, "linear", categories);
		}
	}

	/** One named class of a categorical legend. */
	public record Category(double value, String label) {
	}

	/**
	 * A small table shown under the layer's legend, e.g. the top 10 of something.
	 *
	 * @param title heading of the table; null for none
	 * @param lead  optional single line shown above the layer's options, label then value, e.g. "Most coverage in
	 *              the last 72 hours: India (412)". Its id, if any, is a country the value selects when clicked.
	 * @param feed  heading of the layer's scrollable list, loaded page by page from
	 *              {@code GET /api/layers/{id}/feed} (see {@link io.github.jrpryer.worldinlayers.layers.DataLayer#feed});
	 *              null for none
	 */
	public record Summary(String title, List<Row> rows, Row lead, String feed) {

		public Summary {
			rows = List.copyOf(rows);
		}

		public Summary(String title, List<Row> rows) {
			this(title, rows, null, null);
		}
	}

	/** A GeoJSON Feature. {@code geometry} is null for region-shading features. */
	public record Feature(String type, String id, Geometry geometry, Map<String, Object> properties) {

		/** A value for a country or province, drawn by joining {@code region} to the map's border shapes. */
		public static Feature region(String regionCode, Map<String, Object> properties) {
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("region", regionCode);
			props.putAll(properties);
			return new Feature("Feature", regionCode, null, Collections.unmodifiableMap(props));
		}

		/** A feature with its own geometry: a point or a line. */
		public static Feature of(String id, Geometry geometry, Map<String, Object> properties) {
			return new Feature("Feature", id, geometry, Collections.unmodifiableMap(new LinkedHashMap<>(properties)));
		}
	}

	/** A GeoJSON geometry. Coordinates are [longitude, latitude] in WGS 84; the map projects them to Equal Earth. */
	public record Geometry(String type, Object coordinates) {

		public static Geometry point(double longitude, double latitude) {
			return new Geometry("Point", List.of(longitude, latitude));
		}

		/** A line through {@code [longitude, latitude]} pairs. */
		public static Geometry line(List<List<Double>> lonLatPairs) {
			return new Geometry("LineString", List.copyOf(lonLatPairs));
		}

		/** Several lines that form one feature, e.g. a storm track split where it crosses the 180° meridian. */
		public static Geometry multiLine(List<List<List<Double>>> lines) {
			return new Geometry("MultiLineString", List.copyOf(lines));
		}

		/**
		 * A shape for an AREAS layer: an outer ring of {@code [longitude, latitude]} pairs, then any holes.
		 * Each ring must end where it starts. Shapes that cross the 180° meridian should be split there.
		 */
		public static Geometry polygon(List<List<List<Double>>> rings) {
			return new Geometry("Polygon", List.copyOf(rings));
		}

		/** Several separate shapes that form one feature, e.g. an archipelago. */
		public static Geometry multiPolygon(List<List<List<List<Double>>>> polygons) {
			return new Geometry("MultiPolygon", List.copyOf(polygons));
		}
	}
}
