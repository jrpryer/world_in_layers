package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.classify.Classification;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Reads and writes the {@code story} table (db/migration/V1, V2). */
@Repository
public class StoryRepository {

	/** Which stories a count or list includes. */
	public enum Measure {
		/** Stories whose effective tier is GLOBAL (manual overrides included). */
		GLOBAL("tier = 'GLOBAL'"),
		/** Stories flagged as disasters or crises. */
		CRISIS("is_crisis"),
		/** Every story. */
		ALL("true");

		private final String condition;

		Measure(String condition) {
			this.condition = condition;
		}
	}

	/** A stored story, as the map shows it. */
	public record StoryRow(long id, String title, String url, String sourceName, Instant publishedAt, String tier,
			boolean crisis, boolean titleFromUrl, String origin) {
	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcClient jdbc;

	public StoryRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Stores a story unless one with the same URL already exists.
	 *
	 * @return true if it was new
	 */
	public boolean insert(IncomingStory story, String homeCountry, Classification classification, boolean crisis) {
		return jdbc.sql("""
				INSERT INTO story (url, title, summary, source_name, language, home_country, location, published_at,
				                   is_crisis, tier_auto, classifier_hits, origin, title_from_url, countries)
				VALUES (:url, :title, :summary, :source, :language, :home,
				        CASE WHEN CAST(:lon AS double precision) IS NULL THEN NULL
				             ELSE ST_SetSRID(ST_MakePoint(CAST(:lon AS double precision), CAST(:lat AS double precision)), 4326) END,
				        :published, :crisis, :tier, CAST(:hits AS jsonb), :origin, :fromUrl, :countries)
				ON CONFLICT (url) DO NOTHING
				""")
				.param("url", story.url())
				.param("title", story.title())
				.param("summary", story.summary())
				.param("source", story.sourceName())
				.param("language", story.language())
				.param("home", homeCountry)
				.param("lon", story.longitude())
				.param("lat", story.latitude())
				.param("published", utc(story.publishedAt()))
				.param("crisis", crisis)
				.param("tier", classification.tier().name())
				.param("hits", JSON.writeValueAsString(classification.hits()))
				.param("origin", story.origin())
				.param("fromUrl", story.titleFromUrl())
				.param("countries", story.countries().toArray(String[]::new))
				.update() == 1;
	}

	/** Number of matching stories per home country, published in [from, to). */
	public Map<String, Integer> countsByCountry(Instant from, Instant to, Measure measure) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		jdbc.sql("SELECT home_country, count(*) AS n FROM story WHERE home_country IS NOT NULL"
						+ " AND published_at >= :from AND published_at < :to AND " + measure.condition
						+ " GROUP BY home_country ORDER BY n DESC")
				.param("from", utc(from))
				.param("to", utc(to))
				.query((rs, i) -> counts.put(rs.getString("home_country").strip(), rs.getInt("n")))
				.list();
		return counts;
	}

	/**
	 * The newest stories about one country, published in [from, to). Outlet headlines (RSS) come before
	 * titles rebuilt from web addresses (GDELT), because they read better.
	 */
	public List<StoryRow> recentForCountry(String iso, Instant from, Instant to, int limit) {
		return jdbc.sql("""
				SELECT id, title, url, source_name, published_at, tier, is_crisis, title_from_url, origin FROM story
				WHERE home_country = :iso AND published_at >= :from AND published_at < :to
				ORDER BY title_from_url, published_at DESC
				LIMIT :limit
				""")
				.param("iso", iso)
				.param("from", utc(from))
				.param("to", utc(to))
				.param("limit", limit)
				.query((rs, i) -> new StoryRow(rs.getLong("id"), rs.getString("title"), rs.getString("url"),
						rs.getString("source_name"), rs.getObject("published_at", OffsetDateTime.class).toInstant(),
						rs.getString("tier"), rs.getBoolean("is_crisis"), rs.getBoolean("title_from_url"), rs.getString("origin")))
				.list();
	}

	/** Total stories by origin, for the ingestion log. */
	public Map<String, Integer> totalsByOrigin() {
		Map<String, Integer> totals = new LinkedHashMap<>();
		jdbc.sql("SELECT origin, count(*) AS n FROM story GROUP BY origin ORDER BY origin")
				.query((rs, i) -> totals.put(rs.getString("origin"), rs.getInt("n")))
				.list();
		return totals;
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}
}
