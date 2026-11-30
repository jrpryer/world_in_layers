package io.github.jrpryer.worldinlayers.news.gdelt;

import java.util.Arrays;
import java.util.List;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.news.IncomingStory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Parses canned GDELT rows; never touches the network. */
class GdeltIngesterTest {

	private static final ReferenceLists LISTS = new ReferenceLists(List.of(), List.of(
			new Country("GB", "United Kingdom", List.of("United Kingdom"), List.of(), List.of("London"), List.of("UK")),
			new Country("DE", "Germany", List.of("Germany"), List.of(), List.of("Berlin"), List.of("GM")),
			new Country("ET", "Ethiopia", List.of("Ethiopia"), List.of(), List.of("Addis Ababa"), List.of("ET"))), List.of());

	private final GdeltIngester ingester = new GdeltIngester(LISTS, uri -> new byte[0]);

	/** One GDELT event row with only the columns the ingester reads filled in. */
	private static String row(String rootCode, int mentions, String fips, String lat, String lon, String url) {
		String[] c = new String[GdeltIngester.COLUMNS];
		Arrays.fill(c, "");
		c[GdeltIngester.EVENT_ROOT_CODE] = rootCode;
		c[GdeltIngester.NUM_MENTIONS] = String.valueOf(mentions);
		c[GdeltIngester.ACTION_COUNTRY] = fips;
		c[GdeltIngester.ACTION_LAT] = lat;
		c[GdeltIngester.ACTION_LON] = lon;
		c[GdeltIngester.DATE_ADDED] = "20261130183000";
		c[GdeltIngester.SOURCE_URL] = url;
		return String.join("\t", c);
	}

	@Test
	void groupsEventsByArticleAndConvertsFipsToIso() throws Exception {
		String tsv = String.join("\n",
				row("04", 2, "UK", "51.5", "-0.12", "https://news.example/2026/11/30/london-hosts-climate-finance-talks/"),
				row("04", 8, "GM", "52.5", "13.4", "https://news.example/2026/11/30/london-hosts-climate-finance-talks/"),
				row("19", 3, "ET", "9.0", "38.7", "https://www.other.example/world/clashes-reported-near-ethiopian-border-town.html"),
				row("04", 5, "ET", "9.0", "38.7", "https://www.other.example/news/44720"));

		List<IncomingStory> stories = ingester.parse(tsv);

		assertThat(stories).hasSize(2); // the last URL has no headline in it, so it is skipped
		IncomingStory talks = stories.get(0);
		assertThat(talks.title()).isEqualTo("London Hosts Climate Finance Talks");
		assertThat(talks.countryHint()).isEqualTo("DE"); // most-mentioned event location wins
		assertThat(talks.hintIsStrong()).isTrue();
		assertThat(talks.countries()).containsExactlyInAnyOrder("GB", "DE");
		assertThat(talks.latitude()).isEqualTo(52.5);
		assertThat(talks.crisisHint()).isFalse();
		assertThat(talks.titleFromUrl()).isTrue();
		assertThat(talks.origin()).isEqualTo("gdelt");

		IncomingStory clashes = stories.get(1);
		assertThat(clashes.title()).isEqualTo("Clashes Reported Near Ethiopian Border Town");
		assertThat(clashes.sourceName()).isEqualTo("other.example");
		assertThat(clashes.crisisHint()).isTrue(); // CAMEO root code 19 = fight
	}

	@Test
	void rebuildsHeadlinesFromWebAddresses() {
		assertThat(UrlTitles.fromUrl("https://www.theglobeandmail.com/canada/article-police-probe-connection-between-oakville-attempted-break-in-and-fatal/"))
				.contains("Police Probe Connection Between Oakville Attempted Break In And Fatal");
		assertThat(UrlTitles.fromUrl("https://example.org/world/2026/11/30/floods_hit_coastal_towns.html")).contains("Floods Hit Coastal Towns");
		assertThat(UrlTitles.fromUrl("https://example.org/story/1234567")).isEmpty();
		assertThat(UrlTitles.fromUrl("https://example.org/a-b")).isEmpty();
	}

	@Test
	void stepsBackThroughFifteenMinuteFiles() {
		assertThat(GdeltIngester.earlierStamp("20261130183000", 1)).isEqualTo("20261130181500");
		assertThat(GdeltIngester.earlierStamp("20261130001500", 2)).isEqualTo("20261129234500");
	}
}
