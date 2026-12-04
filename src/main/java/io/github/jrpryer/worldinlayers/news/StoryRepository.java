package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.classify.Classification;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Reads and writes the {@code story} table (db/migration/V1 to V3) and its daily counts, {@code story_count} (V4). */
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

	/** A story with the country it's about, for the list of every story. */
	public record CountryStory(StoryRow story, String country) {
	}

	/** Where a page of {@link #newest} starts: after this story, in newest-first order. */
	public record Position(Instant publishedAt, long id) {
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

	/** Those of {@code urls} that aren't stored yet. */
	public Set<String> unstored(Set<String> urls) {
		if (urls.isEmpty()) {
			return Set.of();
		}
		Set<String> unstored = new HashSet<>(urls);
		jdbc.sql("SELECT url FROM story WHERE url = ANY(:urls)")
				.param("urls", urls.toArray(String[]::new))
				.query(String.class)
				.list()
				.forEach(unstored::remove);
		return unstored;
	}

	/**
	 * Number of matching stories per home country, published in [from, to): the stories still stored, plus the daily
	 * counts of those already deleted ({@link #prune}) for the days that start in [from, to).
	 */
	public Map<String, Integer> countsByCountry(Instant from, Instant to, Measure measure) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT home_country, sum(n) AS n FROM (
				  SELECT home_country, count(*) AS n FROM story
				  WHERE home_country IS NOT NULL AND NOT hidden AND published_at >= :from AND published_at < :to AND %1$s
				  GROUP BY home_country
				  UNION ALL
				  SELECT home_country, sum(n) AS n FROM story_count
				  WHERE day >= :fromDay AND day < :toDay AND %1$s
				  GROUP BY home_country
				) c
				GROUP BY home_country ORDER BY n DESC
				""".formatted(measure.condition))
				.param("from", utc(from))
				.param("to", utc(to))
				.param("fromDay", firstDayFrom(from))
				.param("toDay", firstDayFrom(to))
				.query((rs, i) -> counts.put(rs.getString("home_country").strip(), rs.getInt("n")))
				.list();
		return counts;
	}

	/**
	 * How many matching stories published in [from, to) are still stored, with their headlines: what
	 * {@link #newest} lists. Stories without a country, or in one of {@code skip}, are left out.
	 *
	 * @param country only this country's (ISO code), or null for all
	 */
	public int storedCount(Instant from, Instant to, Measure measure, Set<String> skip, String country) {
		String skipped = skip.isEmpty() ? "" : "AND home_country NOT IN (:skip)";
		String only = country == null ? "" : "AND home_country = :country";
		var sql = jdbc.sql("""
				SELECT count(*) FROM story
				WHERE home_country IS NOT NULL AND NOT hidden AND published_at >= :from AND published_at < :to AND %s %s %s
				""".formatted(measure.condition, skipped, only));
		if (!skip.isEmpty()) {
			sql = sql.param("skip", skip);
		}
		if (country != null) {
			sql = sql.param("country", country);
		}
		return sql.param("from", utc(from)).param("to", utc(to)).query(Integer.class).single();
	}

	/** One country's newest stories, and how many match in all. */
	public record CountryStories(List<StoryRow> stories, int total) {
	}

	/**
	 * One country's matching stories published in [from, to), newest first, like the layer's list. With
	 * {@code names}, only those that mention a place inside the country (any of the names, as whole words, in the
	 * headline or summary, ignoring case).
	 */
	public CountryStories recentForCountry(String iso, Instant from, Instant to, Measure measure, int limit, List<String> names) {
		String mentions = names.isEmpty() ? "" : "AND (title ~* :pattern OR coalesce(summary, '') ~* :pattern)";
		var sql = jdbc.sql("""
				SELECT id, title, url, source_name, published_at, tier, is_crisis, title_from_url, origin,
				       count(*) OVER () AS total
				FROM story
				WHERE home_country = :iso AND NOT hidden AND published_at >= :from AND published_at < :to AND %s
				%s
				ORDER BY published_at DESC, id DESC
				LIMIT :limit
				""".formatted(measure.condition, mentions));
		if (!names.isEmpty()) {
			sql = sql.param("pattern", wholeWords(names));
		}
		int[] total = { 0 };
		List<StoryRow> rows = sql
				.param("iso", iso)
				.param("from", utc(from))
				.param("to", utc(to))
				.param("limit", limit)
				.query((rs, i) -> {
					total[0] = rs.getInt("total");
					return new StoryRow(rs.getLong("id"), rs.getString("title"), rs.getString("url"),
							rs.getString("source_name"), rs.getObject("published_at", OffsetDateTime.class).toInstant(),
							rs.getString("tier"), rs.getBoolean("is_crisis"), rs.getBoolean("title_from_url"), rs.getString("origin"));
				})
				.list();
		return new CountryStories(rows, total[0]);
	}

	/**
	 * Deletes the stories published before {@code cutoff}, adding them to the daily counts first, in one statement,
	 * so the map's counts for those days stay as they were (decision D35). Hidden stories and stories without a
	 * country go without being counted, as they never were.
	 *
	 * @return how many stories were deleted
	 */
	public int prune(Instant cutoff) {
		return jdbc.sql("""
				WITH gone AS (
				  DELETE FROM story WHERE published_at < :cutoff
				  RETURNING published_at, home_country, tier, is_crisis, hidden
				), counted AS (
				  INSERT INTO story_count (day, home_country, tier, is_crisis, n)
				  SELECT CAST(published_at AT TIME ZONE 'UTC' AS date), home_country, tier, is_crisis, count(*)
				  FROM gone WHERE home_country IS NOT NULL AND NOT hidden
				  GROUP BY 1, 2, 3, 4
				  ON CONFLICT (day, home_country, tier, is_crisis) DO UPDATE SET n = story_count.n + EXCLUDED.n
				)
				SELECT count(*) FROM gone
				""")
				.param("cutoff", utc(cutoff))
				.query(Integer.class)
				.single();
	}

	/** The first UTC day that starts at or after {@code instant}. */
	private static LocalDate firstDayFrom(Instant instant) {
		LocalDate day = LocalDate.ofInstant(instant, ZoneOffset.UTC);
		return day.atStartOfDay(ZoneOffset.UTC).toInstant().equals(instant) ? day : day.plusDays(1);
	}

	/**
	 * Matching stories published in [from, to), newest first, whatever their country: the stories the counts of
	 * {@link #countsByCountry} are made of. Stories without a country, or in one of {@code skip}, are left out.
	 *
	 * @param country only this country's stories (ISO code), or null for all
	 * @param after   where the page starts (the last story of the previous page); null for the first page
	 */
	public List<CountryStory> newest(Instant from, Instant to, Measure measure, String country, Position after, Set<String> skip,
			int limit) {
		String page = after == null ? "" : "AND (published_at, id) < (:afterAt, :afterId)";
		String skipped = skip.isEmpty() ? "" : "AND home_country NOT IN (:skip)";
		String only = country == null ? "" : "AND home_country = :country";
		var sql = jdbc.sql("""
				SELECT id, title, url, source_name, published_at, tier, is_crisis, title_from_url, origin, home_country FROM story
				WHERE home_country IS NOT NULL AND NOT hidden AND published_at >= :from AND published_at < :to AND %s
				%s %s %s
				ORDER BY published_at DESC, id DESC
				LIMIT :limit
				""".formatted(measure.condition, page, skipped, only));
		if (after != null) {
			sql = sql.param("afterAt", utc(after.publishedAt())).param("afterId", after.id());
		}
		if (!skip.isEmpty()) {
			sql = sql.param("skip", skip);
		}
		if (country != null) {
			sql = sql.param("country", country);
		}
		return sql
				.param("from", utc(from))
				.param("to", utc(to))
				.param("limit", limit)
				.query((rs, i) -> new CountryStory(new StoryRow(rs.getLong("id"), rs.getString("title"), rs.getString("url"),
						rs.getString("source_name"), rs.getObject("published_at", OffsetDateTime.class).toInstant(),
						rs.getString("tier"), rs.getBoolean("is_crisis"), rs.getBoolean("title_from_url"), rs.getString("origin")),
						rs.getString("home_country").strip()))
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

	// ------------------------------------------------------------------ admin (QA) only

	/** What the admin story list can filter on. Null fields mean "any". */
	public record StoryFilter(String text, String country, String tier, String status, String origin, Long beforeId, int limit) {

		/** status: "visible", "hidden", "overridden" or null for all. */
		public StoryFilter {
			limit = Math.max(1, Math.min(limit, 200));
		}
	}

	/** A story with everything the QA screen shows. {@code hits} is the classifier's reasoning. */
	public record AdminStory(long id, String title, String url, String summary, String sourceName, String origin,
			String homeCountry, Instant publishedAt, String tierAuto, String tierOverride, String tier, boolean crisis,
			boolean titleFromUrl, boolean hidden, String hiddenNote, String overrideBy, Object hits) {
	}

	public List<AdminStory> search(StoryFilter f) {
		StringBuilder where = new StringBuilder("WHERE true");
		Map<String, Object> params = new LinkedHashMap<>();
		if (f.text() != null && !f.text().isBlank()) {
			where.append(" AND (title ILIKE :text OR url ILIKE :text OR source_name ILIKE :text)");
			params.put("text", "%" + f.text().strip().replace("%", "\\%").replace("_", "\\_") + "%");
		}
		if (f.country() != null && !f.country().isBlank()) {
			where.append(" AND home_country = :country");
			params.put("country", f.country().strip().toUpperCase(java.util.Locale.ROOT));
		}
		if (f.tier() != null && !f.tier().isBlank()) {
			where.append(" AND tier = :tier");
			params.put("tier", f.tier().strip().toUpperCase(java.util.Locale.ROOT));
		}
		if (f.origin() != null && !f.origin().isBlank()) {
			where.append(" AND origin = :origin");
			params.put("origin", f.origin().strip().toLowerCase(java.util.Locale.ROOT));
		}
		if ("visible".equals(f.status())) {
			where.append(" AND NOT hidden");
		}
		else if ("hidden".equals(f.status())) {
			where.append(" AND hidden");
		}
		else if ("overridden".equals(f.status())) {
			where.append(" AND tier_override IS NOT NULL");
		}
		if (f.beforeId() != null) {
			where.append(" AND id < :before");
			params.put("before", f.beforeId());
		}
		var statement = jdbc.sql("""
				SELECT id, title, url, summary, source_name, origin, home_country, published_at, tier_auto, tier_override, tier,
				       is_crisis, title_from_url, hidden, hidden_note, override_by, classifier_hits::text AS hits
				FROM story
				""" + where + " ORDER BY id DESC LIMIT :limit");
		for (var p : params.entrySet()) {
			statement = statement.param(p.getKey(), p.getValue());
		}
		return statement.param("limit", f.limit())
				.query((rs, i) -> new AdminStory(rs.getLong("id"), rs.getString("title"), rs.getString("url"),
						rs.getString("summary"), rs.getString("source_name"), rs.getString("origin"),
						rs.getString("home_country") == null ? null : rs.getString("home_country").strip(),
						rs.getObject("published_at", OffsetDateTime.class).toInstant(), rs.getString("tier_auto"),
						rs.getString("tier_override"), rs.getString("tier"), rs.getBoolean("is_crisis"),
						rs.getBoolean("title_from_url"), rs.getBoolean("hidden"), rs.getString("hidden_note"),
						rs.getString("override_by"), JSON.readValue(rs.getString("hits"), List.class)))
				.list();
	}

	/**
	 * Promote (GLOBAL) or demote (REGIONAL) a story; {@code tier == null} clears the override so the
	 * classifier's answer applies again.
	 *
	 * @return false if there is no such story
	 */
	public boolean setOverride(long id, String tier, String by, String note) {
		return jdbc.sql("""
				UPDATE story SET tier_override = :tier,
				                 override_by   = CASE WHEN CAST(:tier AS text) IS NULL THEN NULL ELSE :by END,
				                 override_at   = CASE WHEN CAST(:tier AS text) IS NULL THEN NULL ELSE now() END,
				                 override_note = CASE WHEN CAST(:tier AS text) IS NULL THEN NULL ELSE :note END
				WHERE id = :id
				""")
				.param("tier", tier).param("by", by).param("note", note).param("id", id)
				.update() == 1;
	}

	/** Hide a story from everything (it stays stored, so it is never collected again), or show it again. */
	public boolean setHidden(long id, boolean hidden, String note) {
		return jdbc.sql("""
				UPDATE story SET hidden = :hidden,
				                 hidden_at   = CASE WHEN :hidden THEN now() ELSE NULL END,
				                 hidden_note = CASE WHEN :hidden THEN :note ELSE NULL END
				WHERE id = :id
				""")
				.param("hidden", hidden).param("note", note).param("id", id)
				.update() == 1;
	}

	/**
	 * A PostgreSQL regular expression matching any of the names as whole words: {@code \m(Paris|St\. Louis)\M}.
	 * Characters with a meaning in regular expressions are escaped, so a name can't change the pattern.
	 */
	static String wholeWords(List<String> names) {
		StringBuilder pattern = new StringBuilder("\\m(");
		for (int i = 0; i < names.size(); i++) {
			if (i > 0) {
				pattern.append('|');
			}
			for (char c : names.get(i).toCharArray()) {
				if ("\\.^$*+?()[]{}|".indexOf(c) >= 0) {
					pattern.append('\\');
				}
				pattern.append(c);
			}
		}
		return pattern.append(")\\M").toString();
	}

	private static OffsetDateTime utc(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}
}
