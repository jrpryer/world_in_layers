package io.github.jrpryer.worldinlayers.divisions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.locationtech.jts.coverage.CoverageSimplifier;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.io.WKBReader;

/**
 * The flat map's states, provinces and regions ({@code static/data/subdivisions.json}), from the same Overture
 * regions as the globe's tiles, so both maps pick, outline and name the same regions by the same codes. Each
 * country's regions are simplified together as a coverage (JTS), so neighbours keep one shared border with no gaps
 * or overlaps. {@code scripts/PrepareMapData.java places} then lists them in the search index.
 *
 * <p>Properties, as the flat map has always read them: {@code code} (ISO 3166-2, or Overture's id where there's
 * none), {@code name}, {@code type} ("State", "Province"...), {@code iso} and {@code country} (the app's country
 * code and name), {@code wikidata}.
 *
 * <p>Settings: {@code out} (the work folder), {@code subdivisions} (the file written), {@code tolerance} (degrees,
 * default 0.04: about 4 km of Visvalingam area, close to a pixel at the flat map's deepest zoom. At 0.02 the file
 * was 9 MB against Natural Earth's 5; at 0.04 it's 5 MB, ~280k points).
 */
public final class MakeFlatShapes {

	private MakeFlatShapes() {
	}

	private record Region(String id, String code, String name, String type, String iso, String wikidata, Geometry shape) {
	}

	public static void main(String[] args) throws Exception {
		Path work = Path.of(System.getProperty("out", "tools/divisions/work")).toAbsolutePath();
		Path target = Path.of(System.getProperty("subdivisions", "src/main/resources/static/data/subdivisions.json")).toAbsolutePath();
		double tolerance = Double.parseDouble(System.getProperty("tolerance", "0.04"));
		Map<String, BuildDivisionTiles.Info> info = BuildDivisionTiles.readInfo(work.resolve("divisions.json"));
		AppCountries countries = new AppCountries(BuildDivisionTiles.appCountriesFile());

		// by the app's country: each country's regions are simplified together
		Map<String, List<Region>> byCountry = new LinkedHashMap<>();
		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
				Statement sql = connection.createStatement()) {
			sql.execute("INSTALL spatial");
			sql.execute("LOAD spatial");
			// snapped to a ~55 m grid first: shared borders snap the same way on both sides, and the full-detail
			// coastlines shrink to something the simplifier handles quickly
			String query = """
					SELECT division_id, country, region, name, ST_AsWKB(ST_ReducePrecision(geometry, 0.0005))
					FROM read_parquet('%s') WHERE subtype = 'region' ORDER BY country, region"""
				.formatted(work.resolve("areas.parquet").toString().replace('\\', '/'));
			WKBReader wkb = new WKBReader();
			try (ResultSet r = sql.executeQuery(query)) {
				while (r.next()) {
					Geometry shape = wkb.read(r.getBytes(5));
					String id = r.getString(1);
					String iso = countries.codeFor(r.getString(2), () -> shape);
					if (iso == null || shape.isEmpty()) {
						continue;
					}
					BuildDivisionTiles.Info about = info.getOrDefault(id, new BuildDivisionTiles.Info(null, null, null));
					String code = r.getString(3) != null ? r.getString(3) : id;
					String name = about.nameEn() != null ? about.nameEn() : r.getString(4);
					byCountry.computeIfAbsent(iso, k -> new ArrayList<>())
						.add(new Region(id, code, name, capitalise(about.kind() != null ? about.kind() : "region"), iso,
								about.wikidata(), shape));
				}
			}
		}

		List<Map<String, Object>> features = new ArrayList<>();
		for (List<Region> regions : byCountry.values()) {
			Geometry[] simplified = CoverageSimplifier.simplify(regions.stream().map(Region::shape).toArray(Geometry[]::new), tolerance);
			for (int i = 0; i < regions.size(); i++) {
				Region region = regions.get(i);
				Object geometry = geoJson(simplified[i], tolerance * tolerance);
				if (geometry == null) {
					continue;
				}
				Map<String, Object> props = new LinkedHashMap<>();
				props.put("code", region.code());
				props.put("name", region.name());
				props.put("type", region.type());
				props.put("iso", region.iso());
				props.put("country", countries.nameOf(region.iso()));
				props.put("wikidata", region.wikidata());
				Map<String, Object> feature = new LinkedHashMap<>();
				feature.put("type", "Feature");
				feature.put("id", region.code());
				feature.put("properties", props);
				feature.put("geometry", geometry);
				features.add(feature);
			}
		}
		Map<String, Object> collection = new LinkedHashMap<>();
		collection.put("type", "FeatureCollection");
		collection.put("source", "Overture Maps Foundation divisions " + FetchDivisions.DEFAULT_RELEASE
				+ " (ODbL; © OpenStreetMap contributors), simplified by tools/divisions MakeFlatShapes");
		collection.put("features", features);
		Files.writeString(target, new ObjectMapper().writeValueAsString(collection), StandardCharsets.UTF_8);
		System.out.printf("Wrote %d regions in %d countries to %s (%,d KB)%n", features.size(), byCountry.size(), target,
				Files.size(target) / 1024);
	}

	/**
	 * GeoJSON geometry with coordinates to 3 decimals (about 100 m), or null if nothing is left. Islands and holes
	 * smaller than {@code minArea} (square degrees: a couple of pixels at the flat map's deepest zoom) are left out,
	 * except the region's largest part: Canada's Arctic islands alone were thousands of specks.
	 */
	private static Object geoJson(Geometry g, double minArea) {
		double largest = 0;
		for (int i = 0; i < g.getNumGeometries(); i++) {
			largest = Math.max(largest, g.getGeometryN(i).getArea());
		}
		List<Object> polygons = new ArrayList<>();
		for (int i = 0; i < g.getNumGeometries(); i++) {
			if (g.getGeometryN(i) instanceof Polygon p && !p.isEmpty() && (p.getArea() >= minArea || p.getArea() == largest)) {
				List<Object> rings = new ArrayList<>();
				rings.add(ring(p.getExteriorRing()));
				for (int h = 0; h < p.getNumInteriorRing(); h++) {
					LineString hole = p.getInteriorRingN(h);
					if (hole.getFactory().createPolygon(hole.getCoordinates()).getArea() >= minArea) {
						rings.add(ring(hole));
					}
				}
				polygons.add(rings);
			}
		}
		if (polygons.isEmpty()) {
			return null;
		}
		return polygons.size() == 1 ? Map.of("type", "Polygon", "coordinates", polygons.get(0))
				: Map.of("type", "MultiPolygon", "coordinates", polygons);
	}

	private static List<double[]> ring(LineString ring) {
		List<double[]> out = new ArrayList<>();
		double[] last = null;
		for (Coordinate c : ring.getCoordinates()) {
			double[] xy = { Math.round(c.x * 1000) / 1000.0, Math.round(c.y * 1000) / 1000.0 };
			if (last == null || last[0] != xy[0] || last[1] != xy[1]) {
				out.add(xy);
				last = xy;
			}
		}
		return out;
	}

	private static String capitalise(String text) {
		return text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
	}
}
