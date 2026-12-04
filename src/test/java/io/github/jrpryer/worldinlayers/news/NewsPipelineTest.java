package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.news.NewsImpactLayer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** Stories go in through NewsIngestion and come out of the News impact layer (test database). */
@SpringBootTest
@ActiveProfiles("test")
class NewsPipelineTest {

	@Autowired
	private NewsIngestion ingestion;

	@Autowired
	private NewsImpactLayer layer;

	@Autowired
	private JdbcClient jdbc;

	@BeforeEach
	void emptyStories() {
		jdbc.sql("DELETE FROM story").update();
	}

	private static IncomingStory rss(String url, String title, String summary, String feedCountry, Instant published) {
		return new IncomingStory(url, title, summary, "Test News", "en", published, feedCountry, false, null, null, Set.of(),
				false, "rss", false);
	}

	private static LayerQuery measure(String measure) {
		return new LayerQuery(null, null, Map.of("measure", measure));
	}

	@Test
	void storiesAreLocatedClassifiedFlaggedAndCounted() {
		Instant now = Instant.now();
		NewsIngestion.Result result = ingestion.store(List.of(
				rss("https://t.example/1", "Kenyan central bank raises interest rates", null, null, now.minus(1, ChronoUnit.HOURS)),
				rss("https://t.example/2", "Floods displace thousands in Nairobi", "Rescue teams are out.", null, now.minus(2, ChronoUnit.HOURS)),
				rss("https://t.example/3", "City council approves new bike lanes", null, "IN", now.minus(3, ChronoUnit.HOURS)),
				rss("https://t.example/1", "Duplicate URL is ignored", null, null, now),
				rss("https://t.example/old", "Kenyan story from last month", null, null, now.minus(10, ChronoUnit.DAYS))));
		assertThat(result.seen()).isEqualTo(5);
		assertThat(result.stored()).isEqualTo(4);

		// Global: the finance terms; Kenya is the story's own country, so it doesn't count as "other"
		FeatureCollection global = layer.features(measure("global"));
		assertThat(global.features()).singleElement().satisfies(f -> {
			assertThat(f.properties()).containsEntry("region", "KE").containsEntry("value", 1);
		});
		assertThat(global.legend().scale()).isEqualTo("log");

		// Crisis: "Floods" and "displace" (crisis terms), located by the capital, Nairobi
		assertThat(layer.features(measure("crisis")).features()).extracting(f -> f.properties().get("region")).containsExactly("KE");

		// All: the bike-lane story names no country, so the feed's own country (IN) is used
		FeatureCollection all = layer.features(measure("all"));
		assertThat(all.features()).extracting(f -> f.properties().get("region")).containsExactlyInAnyOrder("KE", "IN");
		assertThat(all.summary().lead()).satisfies(lead -> {
			assertThat(lead.label()).isEqualTo("Most coverage in the last 72 hours:");
			assertThat(lead.value()).isEqualTo("Kenya (2)");
			assertThat(lead.id()).isEqualTo("KE");
		});
		assertThat(all.summary().feed()).isEqualTo("3 stories, newest first");
	}

	@Test
	void theLayerListsEveryStoryNewestFirstPageByPage() {
		Instant now = Instant.now();
		ingestion.store(List.of(
				rss("https://t.example/k1", "Kenyan central bank raises interest rates", null, null, now.minus(1, ChronoUnit.HOURS)),
				rss("https://t.example/i1", "City council approves new bike lanes", null, "IN", now.minus(2, ChronoUnit.HOURS)),
				rss("https://t.example/k2", "Kenyan runners win in Berlin", null, null, now.minus(3, ChronoUnit.HOURS)),
				rss("https://t.example/old", "Kenyan story from last month", null, null, now.minus(10, ChronoUnit.DAYS))));

		var first = layer.feed(measure("all"), null, 2).orElseThrow();
		assertThat(first.items()).extracting(i -> i.url()).containsExactly("https://t.example/k1", "https://t.example/i1");
		assertThat(first.items().get(1)).satisfies(i -> {
			assertThat(i.region()).isEqualTo("IN");
			assertThat(i.place()).isEqualTo("India");
			assertThat(i.meta()).startsWith("Test News · 2 h ago");
		});
		var second = layer.feed(measure("all"), first.next(), 2).orElseThrow();
		assertThat(second.items()).extracting(i -> i.url()).containsExactly("https://t.example/k2");
		assertThat(second.next()).isNull();

		// a country the admin has hidden isn't listed
		assertThat(layer.feed(measure("all").withHidden(Set.of("KE")), null, 10).orElseThrow().items())
				.extracting(i -> i.region()).containsExactly("IN");
	}

	@Test
	void countryPanelListsTheStoriesWithLinks() {
		Instant now = Instant.now();
		ingestion.store(List.of(rss("https://t.example/a", "Kenyan runners win in Berlin", null, null, now.minus(30, ChronoUnit.MINUTES))));
		assertThat(layer.countrySection("KE", measure("global"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("News in the last 72 hours");
			assertThat(section.rows()).singleElement().satisfies(row -> {
				assertThat(row.label()).isEqualTo("Kenyan runners win in Berlin");
				assertThat(row.url()).isEqualTo("https://t.example/a");
				assertThat(row.value()).startsWith("Test News · 30 min ago");
			});
		});
		assertThat(layer.countrySection("FR", measure("global"))).hasValueSatisfying(section ->
				assertThat(section.rows().get(0).label()).startsWith("No stories collected"));
	}

	@Test
	void withAPlacePickedThePanelOnlyListsStoriesThatMentionIt() {
		Instant now = Instant.now();
		ingestion.store(List.of(
				rss("https://t.example/m", "Floods in Mombasa close the port", "Kenya's coast is hit.", null, now.minus(1, ChronoUnit.HOURS)),
				rss("https://t.example/n", "Kenyan parliament debates the budget", null, null, now.minus(2, ChronoUnit.HOURS)),
				rss("https://t.example/s", "Kenyan ferry resumes", "Service from Mombasa island restarts.", null, now.minus(3, ChronoUnit.HOURS)),
				rss("https://t.example/x", "Kenyan Mombasans? No: Kenyan Mombasaville fair", null, null, now.minus(4, ChronoUnit.HOURS))));

		assertThat(layer.countrySection("KE", measure("global").withFocus(List.of("Mombasa")))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("News mentioning Mombasa in the last 72 hours");
			// headline or summary, whole words only
			assertThat(section.rows()).extracting(r -> r.url()).containsExactly("https://t.example/m", "https://t.example/s");
		});
		assertThat(layer.countrySection("KE", measure("global").withFocus(List.of("Kisumu")))).hasValueSatisfying(section ->
				assertThat(section.rows()).singleElement().satisfies(r -> assertThat(r.label()).startsWith("No stories mentioning Kisumu")));
		// characters that mean something in a regular expression are taken literally
		assertThat(layer.countrySection("KE", measure("global").withFocus(List.of("Mombasa (")))).hasValueSatisfying(section ->
				assertThat(section.rows()).singleElement().satisfies(r -> assertThat(r.label()).startsWith("No stories mentioning")));
		// back to the whole country: every story
		assertThat(layer.countrySection("KE", measure("global"))).hasValueSatisfying(section ->
				assertThat(section.rows()).hasSize(4));
	}
}
