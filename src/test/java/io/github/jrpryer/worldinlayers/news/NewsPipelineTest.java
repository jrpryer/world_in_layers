package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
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

	@Autowired
	private StoryRepository stories;

	@Autowired
	private StoryRetention retention;

	@BeforeEach
	void emptyStories() {
		jdbc.sql("DELETE FROM story").update();
		jdbc.sql("DELETE FROM story_count").update();
	}

	/** A story stored as it is, past the classifier and the ingestion's age check. */
	private void stored(String url, String country, String tier, boolean crisis, Instant published) {
		jdbc.sql("""
				INSERT INTO story (url, title, source_name, home_country, published_at, tier_auto, is_crisis, origin, title_from_url)
				VALUES (:url, :title, 'Test News', :country, :published, :tier, :crisis, 'gdelt', false)
				""")
				.param("url", url).param("title", "Story " + url).param("country", country)
				.param("published", published.atOffset(ZoneOffset.UTC)).param("tier", tier).param("crisis", crisis)
				.update();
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

		var first = layer.feed(measure("all"), null, null, 2).orElseThrow();
		assertThat(first.items()).extracting(i -> i.url()).containsExactly("https://t.example/k1", "https://t.example/i1");
		assertThat(first.items().get(1)).satisfies(i -> {
			assertThat(i.region()).isEqualTo("IN");
			assertThat(i.place()).isEqualTo("India");
			assertThat(i.meta()).startsWith("Test News · 2 h ago");
		});
		var second = layer.feed(measure("all"), null, first.next(), 2).orElseThrow();
		assertThat(second.items()).extracting(i -> i.url()).containsExactly("https://t.example/k2");
		assertThat(second.next()).isNull();

		// a country the admin has hidden isn't listed
		assertThat(layer.feed(measure("all").withHidden(Set.of("KE")), null, null, 10).orElseThrow().items())
				.extracting(i -> i.region()).containsExactly("IN");

		// the list's "From" filter: one country's stories, newest first, with a heading for what's in it
		var kenya = layer.feed(measure("all"), "KE", null, 1).orElseThrow();
		assertThat(kenya.heading()).isEqualTo("2 stories about Kenya, newest first");
		assertThat(kenya.items()).extracting(i -> i.url()).containsExactly("https://t.example/k1");
		var kenyaMore = layer.feed(measure("all"), "KE", kenya.next(), 1).orElseThrow();
		assertThat(kenyaMore.items()).extracting(i -> i.url()).containsExactly("https://t.example/k2");
		assertThat(kenyaMore.heading()).isNull(); // only the first page says
		assertThat(layer.feed(measure("global"), "KE", null, 10).orElseThrow().heading())
				.isEqualTo("1 Global-impact story about Kenya, newest first");
		assertThat(layer.feed(measure("all"), "FR", null, 10).orElseThrow()).satisfies(f -> {
			assertThat(f.items()).isEmpty();
			assertThat(f.heading()).isEqualTo("No stories about France in the last 72 hours");
		});
		// the whole list's heading is the summary's
		assertThat(first.heading()).isNull();
	}

	@Test
	void countryPanelListsTheStoriesWithLinks() {
		Instant now = Instant.now();
		ingestion.store(List.of(rss("https://t.example/a", "Kenyan runners win in Berlin", null, null, now.minus(30, ChronoUnit.MINUTES))));
		assertThat(layer.countrySection("KE", measure("all"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("News in the last 72 hours");
			assertThat(section.rows()).singleElement().satisfies(row -> {
				assertThat(row.label()).isEqualTo("Kenyan runners win in Berlin");
				assertThat(row.url()).isEqualTo("https://t.example/a");
				assertThat(row.value()).startsWith("Test News · 30 min ago");
			});
		});
		assertThat(layer.countrySection("FR", measure("global"))).hasValueSatisfying(section ->
				assertThat(section.rows()).singleElement().satisfies(row ->
						assertThat(row.label()).isEqualTo("No Global-impact stories collected in the last 72 hours")));
	}

	@Test
	void thePanelFollowsTheShowFilterNewestFirst() {
		Instant now = Instant.now();
		for (int i = 1; i <= 12; i++) {
			// alternately Global and Regional, the newest first; only every third a crisis
			stored("https://t.example/s" + i, "KE", i % 2 == 1 ? "GLOBAL" : "REGIONAL", i % 3 == 0, now.minus(i, ChronoUnit.HOURS));
		}

		assertThat(layer.countrySection("KE", measure("all"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("News in the last 72 hours (newest 10 of 12)");
			assertThat(section.more()).isEqualTo(2); // the card offers the rest in the layer's list
			assertThat(section.rows()).hasSize(10).first().satisfies(r -> assertThat(r.url()).isEqualTo("https://t.example/s1"));
		});
		assertThat(layer.countrySection("KE", measure("global"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("Global-impact news in the last 72 hours");
			assertThat(section.more()).isZero();
			assertThat(section.rows()).extracting(r -> r.url()).containsExactly("https://t.example/s1", "https://t.example/s3",
					"https://t.example/s5", "https://t.example/s7", "https://t.example/s9", "https://t.example/s11");
		});
		assertThat(layer.countrySection("KE", measure("crisis"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("Crisis news in the last 72 hours");
			assertThat(section.rows()).extracting(r -> r.url()).containsExactly("https://t.example/s3", "https://t.example/s6",
					"https://t.example/s9", "https://t.example/s12");
		});
	}

	@Test
	void oldStoriesAreDeletedButStillCounted() {
		Instant cutoff = retention.cutoff();
		Instant old = cutoff.minus(2, ChronoUnit.DAYS);
		YearMonth oldMonth = YearMonth.from(old.atZone(ZoneOffset.UTC));
		stored("https://t.example/old-ke-1", "KE", "GLOBAL", false, old);
		stored("https://t.example/old-ke-2", "KE", "GLOBAL", true, old.plus(1, ChronoUnit.HOURS));
		stored("https://t.example/old-fr", "FR", "REGIONAL", false, old);
		stored("https://t.example/new-ke", "KE", "GLOBAL", false, Instant.now().minus(1, ChronoUnit.HOURS));
		jdbc.sql("UPDATE story SET hidden = true WHERE url = 'https://t.example/old-fr'").update();
		LayerQuery month = new LayerQuery(oldMonth, null, Map.of("measure", "global"));
		var before = layer.features(month).features();

		assertThat(stories.prune(cutoff)).isEqualTo(3);

		// the month's counts are as they were (the hidden story was never counted, and still isn't)
		assertThat(layer.features(month).features()).isEqualTo(before);
		assertThat(layer.features(new LayerQuery(oldMonth, null, Map.of("measure", "crisis"))).features())
				.singleElement().satisfies(f -> assertThat(f.properties()).containsEntry("region", "KE").containsEntry("value", 1));
		assertThat(jdbc.sql("SELECT url FROM story").query(String.class).list()).containsExactly("https://t.example/new-ke");
		// pruning again changes nothing
		assertThat(stories.prune(cutoff)).isZero();
		assertThat(layer.features(month).features()).isEqualTo(before);

		// the stories' headlines are gone, and the list and panel say so (the old month is never this one: it is
		// more than 31 days ago)
		FeatureCollection summary = layer.features(month);
		assertThat(summary.summary().feed()).isNull();
		assertThat(summary.summary().title()).isEqualTo("2 Global-impact stories. Headlines are kept for " + retention.days()
				+ " days, so none are left to list.");
		assertThat(layer.feed(month, null, null, 10).orElseThrow().items()).isEmpty();
		assertThat(layer.countrySection("KE", month)).hasValueSatisfying(section ->
				assertThat(section.rows()).last().satisfies(r ->
						assertThat(r.label()).isEqualTo("Headlines are kept for " + retention.days() + " days: older stories are only counted on the map.")));

		// what GDELT asks before fetching headlines: which of a file's articles are new
		assertThat(stories.unstored(Set.of("https://t.example/new-ke", "https://t.example/old-ke-1"))).containsExactly("https://t.example/old-ke-1");
		assertThat(stories.unstored(Set.of())).isEmpty();

		// a story that old isn't taken in again
		assertThat(ingestion.store(List.of(rss("https://t.example/old-ke-1", "Kenyan central bank raises rates", null, null, old))).stored())
				.isZero();
	}

	@Test
	void withAPlacePickedThePanelOnlyListsStoriesThatMentionIt() {
		Instant now = Instant.now();
		ingestion.store(List.of(
				rss("https://t.example/m", "Floods in Mombasa close the port", "Kenya's coast is hit.", null, now.minus(1, ChronoUnit.HOURS)),
				rss("https://t.example/n", "Kenyan parliament debates the budget", null, null, now.minus(2, ChronoUnit.HOURS)),
				rss("https://t.example/s", "Kenyan ferry resumes", "Service from Mombasa island restarts.", null, now.minus(3, ChronoUnit.HOURS)),
				rss("https://t.example/x", "Kenyan Mombasans? No: Kenyan Mombasaville fair", null, null, now.minus(4, ChronoUnit.HOURS))));

		assertThat(layer.countrySection("KE", measure("all").withFocus(List.of("Mombasa")))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("News mentioning Mombasa in the last 72 hours");
			// headline or summary, whole words only
			assertThat(section.rows()).extracting(r -> r.url()).containsExactly("https://t.example/m", "https://t.example/s");
		});
		assertThat(layer.countrySection("KE", measure("all").withFocus(List.of("Kisumu")))).hasValueSatisfying(section ->
				assertThat(section.rows()).singleElement().satisfies(r -> assertThat(r.label()).startsWith("No stories mentioning Kisumu")));
		// characters that mean something in a regular expression are taken literally
		assertThat(layer.countrySection("KE", measure("all").withFocus(List.of("Mombasa (")))).hasValueSatisfying(section ->
				assertThat(section.rows()).singleElement().satisfies(r -> assertThat(r.label()).startsWith("No stories mentioning")));
		// back to the whole country: every story
		assertThat(layer.countrySection("KE", measure("all"))).hasValueSatisfying(section ->
				assertThat(section.rows()).hasSize(4));
	}
}
