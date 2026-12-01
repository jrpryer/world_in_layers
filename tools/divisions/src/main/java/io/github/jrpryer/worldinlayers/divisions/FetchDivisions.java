package io.github.jrpryer.worldinlayers.divisions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Fetches the countries and regions (states, provinces...) of an Overture Maps release from its public bucket:
 * only the rows and columns the map needs, read with DuckDB straight from the GeoParquet files (no account, no
 * full download kept). Writes, into the work folder:
 *
 * <ul>
 * <li>{@code areas.parquet}: each country, dependency and region clipped to land (Overture's {@code is_land}
 * areas, whose coastline is OpenStreetMap's), with its division id, codes and name;</li>
 * <li>{@code boundaries.parquet}: the land borders between countries and between regions (no coastlines);</li>
 * <li>{@code divisions.json}: one line per country, dependency and region with its Wikidata id, names and local
 * type ("state", "province"...), for cards, flags and search.</li>
 * </ul>
 *
 * Settings (system properties): {@code release} (default below), {@code out} (default tools/divisions/work),
 * {@code areaFiles} (a file-name pattern within division_area, default all; e.g. {@code part-00000-*} for a trial
 * run on one file, about a fifth of the world).
 *
 * <p>Data: Overture Maps Foundation, divisions theme, ODbL (derived from OpenStreetMap). Attribution: "©
 * OpenStreetMap contributors, Overture Maps Foundation".
 */
public final class FetchDivisions {

	static final String DEFAULT_RELEASE = "2026-11-18.0";

	private FetchDivisions() {
	}

	public static void main(String[] args) throws Exception {
		String release = System.getProperty("release", DEFAULT_RELEASE);
		Path out = Path.of(System.getProperty("out", "tools/divisions/work")).toAbsolutePath();
		String areaFiles = System.getProperty("areaFiles", "*");
		Files.createDirectories(out);
		String base = "s3://overturemaps-us-west-2/release/" + release + "/theme=divisions/type=";
		String dir = out.toString().replace('\\', '/');

		try (Connection connection = DriverManager.getConnection("jdbc:duckdb:");
				Statement sql = connection.createStatement()) {
			for (String setup : new String[] { "INSTALL httpfs", "LOAD httpfs", "INSTALL spatial", "LOAD spatial",
					"SET s3_region = 'us-west-2'", "SET enable_progress_bar = false" }) {
				sql.execute(setup);
			}

			copy(sql, "divisions.json", """
					COPY (
					  SELECT id, subtype, country, region, wikidata, names.primary AS name,
					         names.common['en'] AS name_en, local_type, parent_division_id
					  FROM read_parquet('%sdivision/*.parquet')
					  WHERE subtype IN ('country', 'dependency', 'region')
					) TO '%s/divisions.json' (FORMAT json)""".formatted(base, dir));

			copy(sql, "boundaries.parquet", """
					COPY (
					  SELECT subtype, country, region, is_disputed, geometry
					  FROM read_parquet('%sdivision_boundary/*.parquet')
					  WHERE subtype IN ('country', 'region') AND is_land
					) TO '%s/boundaries.parquet' (FORMAT parquet, COMPRESSION zstd)""".formatted(base, dir));

			copy(sql, "areas.parquet", """
					COPY (
					  SELECT division_id, subtype, country, region, names.primary AS name, geometry
					  FROM read_parquet('%sdivision_area/%s.parquet')
					  WHERE subtype IN ('country', 'dependency', 'region') AND is_land
					) TO '%s/areas.parquet' (FORMAT parquet, COMPRESSION zstd)""".formatted(base, areaFiles, dir));

			try (ResultSet r = sql.executeQuery("SELECT subtype, count(*) FROM read_parquet('%s/areas.parquet') GROUP BY 1 ORDER BY 1"
					.formatted(dir))) {
				while (r.next()) {
					System.out.printf("  areas: %s %d%n", r.getString(1), r.getLong(2));
				}
			}
		}
	}

	private static void copy(Statement sql, String file, String query) throws Exception {
		long start = System.nanoTime();
		System.out.printf("Fetching %s...%n", file);
		sql.execute(query);
		System.out.printf("  done in %d s%n", (System.nanoTime() - start) / 1_000_000_000L);
	}
}
