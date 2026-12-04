package io.github.jrpryer.worldinlayers.news.gdelt;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

	/** One Knowledge Graph row: the article's address, and its title and publication time in the extras column. */
	private static String gkgRow(String url, String title, String published) {
		String[] c = new String[GkgPages.COLUMNS];
		Arrays.fill(c, "");
		c[GkgPages.DOCUMENT_IDENTIFIER] = url;
		c[GkgPages.EXTRAS_XML] = "<PAGE_LINKS>https://elsewhere.example/a</PAGE_LINKS>"
				+ (published == null ? "" : "<PAGE_PRECISEPUBTIMESTAMP>" + published + "</PAGE_PRECISEPUBTIMESTAMP>")
				+ "<PAGE_TITLE>" + title + "</PAGE_TITLE>";
		return String.join("\t", c);
	}

	private static Map<String, GkgPages.Page> pages(Set<String> wanted, String... rows) throws IOException {
		return GkgPages.read(new BufferedReader(new StringReader(String.join("\n", rows))), wanted,
				Instant.parse("2026-11-30T18:30:00Z"));
	}

	private static final String TALKS = "https://news.example/2026/11/30/london-hosts-climate-finance-talks/";
	private static final String NO_SLUG = "https://www.other.example/news/44720";

	@Test
	void takesHeadlinesAndTimesFromTheKnowledgeGraph() throws Exception {
		String tsv = String.join("\n",
				row("04", 2, "UK", "51.5", "-0.12", TALKS),
				row("04", 5, "ET", "9.0", "38.7", NO_SLUG),
				row("04", 1, "GM", "52.5", "13.4", "https://news.example/2026/11/30/berlin-opens-new-rail-link/"));
		Map<String, GkgPages.Page> pages = pages(GdeltIngester.urls(tsv),
				gkgRow(TALKS, "London hosts climate finance talks &#x2014; with 40 countries | News Example", "20261130170500"),
				// an address with no headline in it is kept now that its page has a title; this page's time is
				// after GDELT saw it, so GDELT's time is used
				gkgRow(NO_SLUG, "Aid reaches Tigray after weeks of delay", "20261201090000"));

		List<IncomingStory> stories = ingester.parse(tsv, pages);

		assertThat(stories).extracting(IncomingStory::title).containsExactly(
				"London hosts climate finance talks — with 40 countries", "Aid reaches Tigray after weeks of delay",
				"Berlin Opens New Rail Link");
		assertThat(stories).extracting(IncomingStory::titleFromUrl).containsExactly(false, false, true);
		assertThat(stories.get(0).publishedAt()).isEqualTo(Instant.parse("2026-11-30T17:05:00Z"));
		assertThat(stories.get(1).publishedAt()).isEqualTo(Instant.parse("2026-11-30T18:30:00Z"));
		assertThat(stories.get(2).publishedAt()).isEqualTo(Instant.parse("2026-11-30T18:30:00Z"));
	}

	@Test
	void tidiesPageTitles() {
		// HTML codes decoded, even encoded twice; runs of spaces closed up
		assertThat(GkgPages.clean("Six arrested &#x2014; Sam George  assures Parliament", "www.myjoyonline.com"))
				.isEqualTo("Six arrested — Sam George assures Parliament");
		assertThat(GkgPages.clean("Floods &amp;amp; landslides", "a.example")).isEqualTo("Floods & landslides");
		// the site's own name comes off the end or the start, however the address spells it
		assertThat(GkgPages.clean("Storm closes roads | The Maitland Mercury", "www.maitlandmercury.com.au")).isEqualTo("Storm closes roads");
		assertThat(GkgPages.clean("Typhoon nears Taipei - Focus Taiwan", "focustaiwan.tw")).isEqualTo("Typhoon nears Taipei");
		assertThat(GkgPages.clean("Best airports in Australia 2026: why these smaller hubs won | Harden Murrumburrah Express",
				"www.hardenexpress.com.au")).isEqualTo("Best airports in Australia 2026: why these smaller hubs won");
		assertThat(GkgPages.clean("PYMNTS | Supplier Hacks Leave CFOs Waiting", "www.pymnts.com")).isEqualTo("Supplier Hacks Leave CFOs Waiting");
		// a dash that is part of the headline stays, and so does a section name
		assertThat(GkgPages.clean("Ukraine - Coordination Meeting minutes, Mykolaiv", "reliefweb.int"))
				.isEqualTo("Ukraine - Coordination Meeting minutes, Mykolaiv");
		assertThat(GkgPages.clean("Waterford | What a Victorian wipeout could mean | Camden Haven Courier", "www.camdencourier.com.au"))
				.isEqualTo("Waterford | What a Victorian wipeout could mean");
		// nothing but the site's name isn't a headline
		assertThat(GkgPages.clean("Deadline", "deadline.com")).isEmpty();
		assertThat(GkgPages.clean("Brandon Sun", "www.brandonsun.com")).isEmpty();
	}

	@Test
	void leavesOutTitlesThatArentHeadlines() throws Exception {
		String a = "https://www.chinadaily.com.cn/a/202612/04/WS1.html";
		String b = "https://www.chinadaily.com.cn/a/202612/04/WS2.html";
		String c = "https://deadline.com/2026/12/some-article/";
		String d = "https://www.newarkadvertiser.co.uk/news/food-charities/";
		String e = "https://www.bracknellnews.co.uk/news/food-charities/";
		String shared = "'People really need us' &#x2013; food charities see demand surge";
		Map<String, GkgPages.Page> found = pages(Set.of(a, b, c, d, e),
				// one title for two of a site's articles: the site's, not theirs
				gkgRow(a, "China Daily Website - Connecting China Connecting the World", null),
				gkgRow(b, "China Daily Website - Connecting China Connecting the World", null),
				gkgRow(c, "Deadline", null),
				// the same story on two papers' sites is a real headline
				gkgRow(d, shared, null),
				gkgRow(e, shared, null));

		assertThat(found).containsOnlyKeys(d, e);
		assertThat(found.get(d).title()).isEqualTo("'People really need us' – food charities see demand surge");
		assertThat(found.get(d).published()).isNull();
	}

	@Test
	void fetchesBothFilesAndFallsBackToWebAddressesWithoutTheKnowledgeGraph() throws Exception {
		String events = row("04", 2, "UK", "51.5", "-0.12", TALKS);
		byte[] eventsZip = zip(events);
		byte[] gkgZip = zip(gkgRow(TALKS, "London hosts climate finance talks", "20261130180000"));

		GdeltIngester both = new GdeltIngester(LISTS, uri -> uri.toString().contains(".gkg.") ? gkgZip : eventsZip);
		assertThat(both.fetchFile("20261130183000")).singleElement()
				.satisfies(s -> assertThat(s.title()).isEqualTo("London hosts climate finance talks"))
				.satisfies(s -> assertThat(s.titleFromUrl()).isFalse());

		GdeltIngester eventsOnly = new GdeltIngester(LISTS, uri -> {
			if (uri.toString().contains(".gkg.")) {
				throw new IOException("data.gdeltproject.org answered HTTP 404");
			}
			return eventsZip;
		});
		assertThat(eventsOnly.fetchFile("20261130183000")).singleElement()
				.satisfies(s -> assertThat(s.title()).isEqualTo("London Hosts Climate Finance Talks"))
				.satisfies(s -> assertThat(s.titleFromUrl()).isTrue());

		// every article already stored (a restart going over files it has): the Knowledge Graph isn't downloaded
		List<String> asked = new java.util.ArrayList<>();
		GdeltIngester counting = new GdeltIngester(LISTS, uri -> {
			asked.add(uri.toString());
			return uri.toString().contains(".gkg.") ? gkgZip : eventsZip;
		});
		counting.fetchFile("20261130183000", urls -> Set.of());
		assertThat(asked).singleElement().satisfies(u -> assertThat(u).endsWith(".export.CSV.zip"));
	}

	private static byte[] zip(String text) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream out = new ZipOutputStream(bytes)) {
			out.putNextEntry(new ZipEntry("file.csv"));
			out.write(text.getBytes(StandardCharsets.UTF_8));
		}
		return bytes.toByteArray();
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
