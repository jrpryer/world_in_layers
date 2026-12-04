package io.github.jrpryer.worldinlayers.divisions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.io.WKBReader;
import org.locationtech.jts.linearref.LengthIndexedLine;
import org.locationtech.jts.operation.distance.IndexedFacetDistance;

/**
 * Which states, provinces and regions have a disputed border, and who with ({@code static/data/disputed-borders.json}),
 * for a note on the card of a picked region. Overture marks each border line it considers disputed (47 of them in
 * the 2026-11 release; the globe draws them dashed); this finds the regions each one runs along or through, by
 * points every ~1 km along the line: a region counts when at least {@link #MIN_KM} km of the line lies on or inside
 * it, so a line merely ending at its corner doesn't.
 *
 * <p>A region's dispute is with what lies alongside it on the same stretch of line: for a border between countries,
 * the regions across it in other countries (or the country, where the data has none of its regions there, e.g.
 * Palestine); for one between two regions of the same country, the region across. A disputed patch is often two
 * lines, one each side's claim, and a region on a line with nothing across it takes what's along the other line of
 * the patch (Uttarakhand's line runs along no-man's-land, the other along Xizang). Every pairing is listed both
 * ways. Aksai Chin, for instance: Ladakh's card says "with Aksai Chin, Xinjiang and Xizang (China)", and Xinjiang's
 * "with Ladakh (India)". Where nothing is found across (Cyprus's Green Line: Northern Cyprus isn't one of the app's
 * countries), the card just says part of the border is disputed. Only regions in {@code subdivisions.json}
 * (MakeFlatShapes) are listed, so the codes match the map's.
 *
 * <p>Settings: {@code out} (the work folder), {@code subdivisions} (read), {@code disputes} (the file written).
 */
public final class FindDisputedBorders {

	/** Degrees between the points sampled along a line (~1 km). */
	private static final double STEP = 0.01;

	/** How close to a region's outline a point must be to count as on it (degrees, ~0.5 km). */
	private static final double NEAR = 0.005;

	/** The least length of a line on or inside a region for the region to count as one of its sides. */
	private static final double MIN_KM = 3;

	private FindDisputedBorders() {
	}

	private record Line(String subtype, Geometry shape) {
	}

	/** A region on the map, or a whole country (code null) for where the data has no regions across a line. */
	private record Area(String code, String name, String iso, PreparedGeometry inside, IndexedFacetDistance outline,
			Geometry shape) {

		String key() {
			return code != null ? code : "country:" + iso;
		}
	}

	public static void main(String[] args) throws Exception {
		Path work = Path.of(System.getProperty("out", "tools/divisions/work")).toAbsolutePath();
		Path subdivisions = Path.of(System.getProperty("subdivisions", "src/main/resources/static/data/subdivisions.json"))
			.toAbsolutePath();
		Path target = Path.of(System.getProperty("disputes", "src/main/resources/static/data/disputed-borders.json"))
			.toAbsolutePath();
		Map<String, BuildDivisionTiles.Info> info = BuildDivisionTiles.readInfo(work.resolve("divisions.json"));
		AppCountries countries = new AppCountries(BuildDivisionTiles.appCountriesFile());
		Set<String> onTheMap = new HashSet<>();
		for (JsonNode feature : new ObjectMapper().readTree(subdivisions.toFile()).path("features")) {
			onTheMap.add(feature.path("properties").path("code").asText());
		}

		List<Line> lines = new ArrayList<>();
		List<Area> areas = new ArrayList<>();
		String boundaryFile = work.resolve("boundaries.parquet").toString().replace('\\', '/');
		String areaFile = work.resolve("areas.parquet").toString().replace('\\', '/');
		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
				Statement sql = connection.createStatement()) {
			sql.execute("INSTALL spatial");
			sql.execute("LOAD spatial");
			WKBReader wkb = new WKBReader();
			try (ResultSet r = sql.executeQuery("SELECT subtype, ST_AsWKB(geometry) FROM read_parquet('%s') WHERE is_disputed"
				.formatted(boundaryFile))) {
				while (r.next()) {
					lines.add(new Line(r.getString(1), wkb.read(r.getBytes(2))));
				}
			}
			// only the regions and countries near a disputed line: the rest of the world's shapes stay on disk
			String query = """
					WITH disputed AS MATERIALIZED (
					  SELECT ST_Envelope(ST_Buffer(ST_Envelope(geometry), %2$s)) AS box FROM read_parquet('%1$s') WHERE is_disputed)
					SELECT subtype, division_id, country, region, name, ST_AsWKB(geometry)
					FROM read_parquet('%3$s') a
					WHERE EXISTS (SELECT 1 FROM disputed d WHERE ST_Intersects(ST_Envelope(a.geometry), d.box))"""
				.formatted(boundaryFile, NEAR * 2, areaFile);
			try (ResultSet r = sql.executeQuery(query)) {
				while (r.next()) {
					boolean region = "region".equals(r.getString(1));
					String id = r.getString(2);
					String code = region ? (r.getString(4) != null ? r.getString(4) : id) : null;
					if (region && !onTheMap.contains(code)) {
						continue;
					}
					Geometry shape = wkb.read(r.getBytes(6));
					String iso = countries.codeFor(r.getString(3), () -> shape);
					if (iso == null) {
						continue;
					}
					BuildDivisionTiles.Info about = info.getOrDefault(id, new BuildDivisionTiles.Info(null, null, null));
					String name = !region ? countries.nameOf(iso) : about.nameEn() != null ? about.nameEn() : r.getString(5);
					areas.add(new Area(code, name, iso, PreparedGeometryFactory.prepare(shape), new IndexedFacetDistance(shape),
							shape));
				}
			}
		}
		System.out.printf("%d disputed border lines, %d regions and countries near them%n", lines.size(), areas.size());

		// Each line's sides: the regions and countries with at least MIN_KM of it on or inside them. And which of
		// them lie along the same stretch of it (at the same points): the West Bank's outline is one line, and Haifa
		// District shares a stretch of it with Palestine, but none with Jordan, which shares the Jordan River part.
		GeometryFactory factory = new GeometryFactory();
		List<List<Area>> sides = new ArrayList<>();
		List<Map<Area, Map<Area, Integer>>> alongside = new ArrayList<>(); // per line: area -> area -> points in common
		for (Line line : lines) {
			Map<Area, Integer> near = new LinkedHashMap<>(); // points on or inside each area
			Map<Area, Map<Area, Integer>> together = new LinkedHashMap<>();
			List<Area> candidates = areas.stream()
				.filter((area) -> area.shape().getEnvelopeInternal().distance(line.shape().getEnvelopeInternal()) <= NEAR)
				.toList();
			for (Coordinate point : samples(line.shape())) {
				Point p = factory.createPoint(point);
				List<Area> here = candidates.stream()
					.filter((area) -> area.inside().intersects(p) || area.outline().isWithinDistance(p, NEAR))
					.toList();
				for (Area a : here) {
					near.merge(a, 1, Integer::sum);
					for (Area b : here) {
						if (b != a) {
							together.computeIfAbsent(a, (k) -> new LinkedHashMap<>()).merge(b, 1, Integer::sum);
						}
					}
				}
			}
			sides.add(near.entrySet().stream().filter((e) -> km(e.getValue()) >= MIN_KM).map(Map.Entry::getKey).toList());
			alongside.add(together);
		}

		// A disputed patch is often two lines (each side's claim) whose ends meet, and each line may touch only one
		// side, so a region's dispute is with what lies alongside it on its line, and with what's along a line that
		// closes a patch with it (both ends on it).
		Map<String, Map<String, Area>> disputesWith = new TreeMap<>(); // region code -> what it's disputed with, by key
		for (int i = 0; i < lines.size(); i++) {
			List<Area> partners = new ArrayList<>();
			for (int j = 0; j < lines.size(); j++) {
				Geometry a = lines.get(i).shape();
				Geometry b = lines.get(j).shape();
				if (j != i && (endsOn(b, a) || endsOn(a, b))) {
					partners.addAll(sides.get(j));
				}
			}
			boolean betweenCountries = "country".equals(lines.get(i).subtype());
			for (Area region : sides.get(i)) {
				if (region.code() == null) {
					continue;
				}
				List<Area> across = new ArrayList<>();
				alongside.get(i).getOrDefault(region, Map.of()).forEach((other, points) -> {
					if (km(points) >= MIN_KM && (!betweenCountries || !Objects.equals(other.iso(), region.iso()))) {
						across.add(other);
					}
				});
				if (across.isEmpty()) {
					// nothing across its own line (one side's claim line of a patch): what's along the other one.
					// Not otherwise: the West Bank's outline is closed by the Jordan River's line, with Jordan across it
					across.addAll(partners);
				}
				Map<String, Area> with = disputesWith.computeIfAbsent(region.code(), (k) -> new LinkedHashMap<>());
				for (Area other : across) {
					boolean otherCountry = !Objects.equals(other.iso(), region.iso());
					if (other.code() != null && !other.code().equals(region.code()) && (!betweenCountries || otherCountry)) {
						with.put(other.key(), other);
					}
					// a country across the line, where the data has no regions of it there (e.g. Palestine)
					if (other.code() == null && betweenCountries && otherCountry) {
						with.put(other.key(), other);
					}
				}
			}
		}

		// a dispute has two sides: each region a region's is disputed with lists it back
		Map<String, Area> regionsByCode = new LinkedHashMap<>();
		areas.stream().filter((a) -> a.code() != null).forEach((a) -> regionsByCode.put(a.code(), a));
		for (String code : new ArrayList<>(disputesWith.keySet())) {
			for (Area other : new ArrayList<>(disputesWith.get(code).values())) {
				if (other.code() != null) {
					disputesWith.computeIfAbsent(other.code(), (k) -> new LinkedHashMap<>())
						.putIfAbsent(code, regionsByCode.get(code));
				}
			}
		}

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Overture Maps Foundation divisions " + FetchDivisions.DEFAULT_RELEASE
				+ " (ODbL; © OpenStreetMap contributors): border lines marked disputed, by tools/divisions FindDisputedBorders");
		Map<String, Object> byRegion = new LinkedHashMap<>();
		disputesWith.forEach((code, with) -> {
			List<Map<String, String>> others = new ArrayList<>();
			// a whole country only where none of its regions is listed (they may come from different lines)
			Set<String> withRegionsIn = new HashSet<>();
			with.values().stream().filter((a) -> a.code() != null).forEach((a) -> withRegionsIn.add(a.iso()));
			with.values().stream()
				.filter((other) -> other.code() != null || !withRegionsIn.contains(other.iso()))
				.sorted(java.util.Comparator.comparing((Area a) -> countries.nameOf(a.iso())).thenComparing(Area::name))
				.forEach((other) -> {
					Map<String, String> entry = new LinkedHashMap<>();
					if (other.code() != null) {
						entry.put("code", other.code());
					}
					entry.put("name", other.name());
					entry.put("iso", other.iso());
					entry.put("country", countries.nameOf(other.iso()));
					others.add(entry);
				});
			byRegion.put(code, Map.of("with", others));
		});
		out.put("regions", byRegion);
		Files.writeString(target, new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(out),
				StandardCharsets.UTF_8);
		System.out.printf("Wrote %d regions with a disputed border to %s%n", byRegion.size(), target);
	}

	/** Kilometres of line that a number of sample points stand for (~111 km a degree: enough for a threshold). */
	private static double km(int points) {
		return points * STEP * 111;
	}

	/** Whether a line's ends (a multi-line's outer ends) both lie on another line; a closed loop has none, so no. */
	private static boolean endsOn(Geometry line, Geometry other) {
		Geometry ends = line.getBoundary();
		if (ends.isEmpty()) {
			return false;
		}
		for (int i = 0; i < ends.getNumGeometries(); i++) {
			if (!ends.getGeometryN(i).isWithinDistance(other, NEAR)) {
				return false;
			}
		}
		return true;
	}

	/** Points every {@link #STEP} degrees along a line (or each line of a multi-line), ends included. */
	private static List<Coordinate> samples(Geometry lines) {
		List<Coordinate> points = new ArrayList<>();
		for (int i = 0; i < lines.getNumGeometries(); i++) {
			Geometry part = lines.getGeometryN(i);
			LengthIndexedLine along = new LengthIndexedLine(part);
			double length = part.getLength();
			for (double at = 0; at < length; at += STEP) {
				points.add(along.extractPoint(at));
			}
			points.add(along.extractPoint(length));
		}
		return points;
	}
}
