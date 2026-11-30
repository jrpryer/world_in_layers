package io.github.jrpryer.worldinlayers;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs against the local world_in_layers_test database: Flyway has applied the schema, PostGIS works,
 * and the story table enforces the QA rules from decision D1.
 */
@SpringBootTest
@ActiveProfiles("test")
class DatabaseTest {

	@Autowired
	private JdbcClient jdbc;

	@BeforeEach
	void emptyStories() {
		jdbc.sql("DELETE FROM story").update();
	}

	private long insertStory(String url, String tierAuto) {
		return jdbc.sql("""
				INSERT INTO story (url, title, home_country, published_at, tier_auto, location)
				VALUES (:url, 'Test story', 'KE', :published, :tier, ST_SetSRID(ST_MakePoint(36.82, -1.29), 4326))
				RETURNING id
				""")
				.param("url", url)
				.param("published", OffsetDateTime.ofInstant(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC))
				.param("tier", tierAuto)
				.query(Long.class).single();
	}

	@Test
	void postgisIsAvailable() {
		String version = jdbc.sql("SELECT postgis_lib_version()").query(String.class).single();
		assertThat(version).startsWith("3.");
	}

	@Test
	void effectiveTierFollowsTheManualOverride() {
		long id = insertStory("https://example.org/a", "REGIONAL");
		assertThat(jdbc.sql("SELECT tier FROM story WHERE id = :id").param("id", id).query(String.class).single())
				.isEqualTo("REGIONAL");

		jdbc.sql("UPDATE story SET tier_override = 'GLOBAL', override_by = 'qa', override_at = now() WHERE id = :id")
				.param("id", id).update();
		// re-running the classifier rewrites only tier_auto; the override still wins
		jdbc.sql("UPDATE story SET tier_auto = 'REGIONAL' WHERE id = :id").param("id", id).update();
		assertThat(jdbc.sql("SELECT tier FROM story WHERE id = :id").param("id", id).query(String.class).single())
				.isEqualTo("GLOBAL");
	}

	@Test
	void rejectsUnknownTiersAndDuplicateUrls() {
		insertStory("https://example.org/b", "GLOBAL");
		assertThatThrownBy(() -> insertStory("https://example.org/b", "GLOBAL")).hasMessageContaining("duplicate key");
		assertThatThrownBy(() -> insertStory("https://example.org/c", "LOCAL")).hasMessageContaining("check constraint");
	}

	@Test
	void storiesCanBeFoundByPlace() {
		insertStory("https://example.org/nairobi", "REGIONAL");
		Integer nearby = jdbc.sql("""
				SELECT count(*) FROM story
				WHERE ST_DWithin(location::geography, ST_SetSRID(ST_MakePoint(36.9, -1.3), 4326)::geography, 20000)
				""").query(Integer.class).single();
		assertThat(nearby).isEqualTo(1);
	}
}
