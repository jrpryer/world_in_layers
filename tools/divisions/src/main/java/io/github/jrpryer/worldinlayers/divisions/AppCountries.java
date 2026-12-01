package io.github.jrpryer.worldinlayers.divisions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;

/**
 * The app's list of countries (Natural Earth 1:50m, {@code static/data/countries-50m.json}: what the cards, the
 * flat map and the data layers use), and which of them an Overture country belongs to. Most share their ISO code.
 * Overture lists a few places on their own that the app keeps inside a country (French Guiana in France); disputed
 * areas (codes X…) go to whichever country the app has at that place.
 */
final class AppCountries {

	/** Overture codes the app files under another country. */
	static final Map<String, String> PART_OF = Map.ofEntries(Map.entry("GF", "FR"), Map.entry("GP", "FR"),
			Map.entry("MQ", "FR"), Map.entry("RE", "FR"), Map.entry("YT", "FR"), Map.entry("CP", "FR"),
			Map.entry("BQ", "NL"), Map.entry("XE", "NL"), Map.entry("XS", "NL"), Map.entry("SJ", "NO"),
			Map.entry("BV", "NO"), Map.entry("XJ", "NO"), Map.entry("CC", "AU"), Map.entry("CX", "AU"),
			Map.entry("TK", "NZ"), Map.entry("UM", "US"), Map.entry("GI", "GB"), Map.entry("XG", "PS"),
			Map.entry("XW", "PS"));

	private static final GeometryFactory GEO = new GeometryFactory();

	private record Shape(String code, PreparedGeometry geometry) {
	}

	private final Map<String, String> byCode = new HashMap<>(); // code -> name
	private final List<Shape> shapes = new ArrayList<>();

	AppCountries(Path countriesFile) throws IOException {
		JsonNode root = new ObjectMapper().readTree(countriesFile.toFile());
		for (JsonNode f : root.path("features")) {
			String code = f.path("properties").path("code").asText();
			byCode.put(code, f.path("properties").path("name").asText(code));
			Geometry g = geometry(f.path("geometry"));
			if (g != null) {
				shapes.add(new Shape(code, PreparedGeometryFactory.prepare(g)));
			}
		}
	}

	/** The app's name for one of its countries ("United States of America"). */
	String nameOf(String code) {
		return byCode.getOrDefault(code, code);
	}

	/**
	 * The app's code for an Overture country, given (only when the code alone doesn't settle it) its area in
	 * lon/lat; null if the app has no country there.
	 */
	String codeFor(String overture, Supplier<Geometry> areaOf) {
		if (overture != null && byCode.containsKey(overture)) {
			return overture;
		}
		if (overture != null && byCode.containsKey(PART_OF.get(overture))) {
			return PART_OF.get(overture);
		}
		Geometry area = areaOf.get();
		if (area == null || area.isEmpty()) {
			return null;
		}
		Geometry point = area.getInteriorPoint();
		for (Shape s : shapes) {
			if (s.geometry().covers(point)) {
				return s.code();
			}
		}
		return null;
	}

	private static Geometry geometry(JsonNode g) {
		String type = g.path("type").asText();
		List<Polygon> polygons = new ArrayList<>();
		if ("Polygon".equals(type)) {
			polygons.add(polygon(g.path("coordinates")));
		}
		else if ("MultiPolygon".equals(type)) {
			for (JsonNode p : g.path("coordinates")) {
				polygons.add(polygon(p));
			}
		}
		return polygons.isEmpty() ? null : GEO.createMultiPolygon(polygons.toArray(Polygon[]::new)).buffer(0);
	}

	private static Polygon polygon(JsonNode rings) {
		LinearRing shell = ring(rings.get(0));
		LinearRing[] holes = new LinearRing[rings.size() - 1];
		for (int i = 1; i < rings.size(); i++) {
			holes[i - 1] = ring(rings.get(i));
		}
		return GEO.createPolygon(shell, holes);
	}

	private static LinearRing ring(JsonNode coords) {
		Coordinate[] c = new Coordinate[coords.size()];
		for (int i = 0; i < c.length; i++) {
			c[i] = new Coordinate(coords.get(i).get(0).asDouble(), coords.get(i).get(1).asDouble());
		}
		return GEO.createLinearRing(c);
	}
}
