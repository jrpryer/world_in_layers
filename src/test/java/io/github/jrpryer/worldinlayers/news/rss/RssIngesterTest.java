package io.github.jrpryer.worldinlayers.news.rss;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.news.IncomingStory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Parses canned feeds; never touches the network. */
class RssIngesterTest {

	private static final Instant NOW = Instant.parse("2026-11-30T18:00:00Z");
	private static final RssIngester.Feed FEED = new RssIngester.Feed("Test News", "https://example.org/rss", "en", "IN");

	private static final String RSS = """
			<?xml version="1.0" encoding="UTF-8"?>
			<rss version="2.0"><channel><title>Test</title>
			  <item>
			    <title>Floods hit &amp; displace thousands in Kerala</title>
			    <link>https://example.org/kerala-floods</link>
			    <description><![CDATA[<p>Heavy <b>monsoon</b> rains&nbsp;continue.</p>]]></description>
			    <pubDate>Mon, 30 Nov 2026 15:00:00 GMT</pubDate>
			  </item>
			  <item>
			    <title>Old story</title>
			    <link>https://example.org/old</link>
			    <pubDate>Mon, 02 Nov 2026 15:00:00 GMT</pubDate>
			  </item>
			  <item><title>No link</title></item>
			</channel></rss>
			""";

	private static final String ATOM = """
			<?xml version="1.0" encoding="UTF-8"?>
			<feed xmlns="http://www.w3.org/2005/Atom"><title>Test</title><id>t</id><updated>2026-11-30T12:00:00Z</updated>
			  <entry>
			    <title>UN Security Council meets on ceasefire</title>
			    <link href="https://example.org/un-ceasefire"/>
			    <id>1</id><updated>2026-11-30T12:00:00Z</updated>
			    <summary>Diplomats gathered in New York.</summary>
			  </entry>
			</feed>
			""";

	private final RssIngester ingester = new RssIngester(List.of(FEED), uri -> RSS.getBytes(StandardCharsets.UTF_8));

	@Test
	void readsRssItemsAndCleansTheirText() throws Exception {
		List<IncomingStory> stories = ingester.parse(RSS.getBytes(StandardCharsets.UTF_8), FEED, NOW);

		assertThat(stories).singleElement().satisfies(s -> {
			assertThat(s.title()).isEqualTo("Floods hit & displace thousands in Kerala");
			assertThat(s.summary()).isEqualTo("Heavy monsoon rains continue.");
			assertThat(s.url()).isEqualTo("https://example.org/kerala-floods");
			assertThat(s.publishedAt()).isEqualTo(Instant.parse("2026-11-30T15:00:00Z"));
			assertThat(s.countryHint()).isEqualTo("IN"); // the feed's own country, used only if no country is named
			assertThat(s.hintIsStrong()).isFalse();
			assertThat(s.origin()).isEqualTo("rss");
		});
	}

	@Test
	void readsAtomFeedsToo() throws Exception {
		assertThat(ingester.parse(ATOM.getBytes(StandardCharsets.UTF_8), FEED, NOW))
				.extracting(IncomingStory::title).containsExactly("UN Security Council meets on ceasefire");
	}

	@Test
	void oneBrokenFeedDoesNotStopTheOthers() {
		RssIngester.Feed broken = new RssIngester.Feed("Broken", "https://broken.example/rss", "en", null);
		RssIngester mixed = new RssIngester(List.of(broken, FEED),
				uri -> (uri.getHost().startsWith("broken") ? "<html>not a feed" : RSS).getBytes(StandardCharsets.UTF_8));
		assertThat(mixed.fetchAll(NOW)).hasSize(1);
	}

	@Test
	void theShippedFeedListLoads() {
		List<RssIngester.Feed> feeds = new RssIngester().feeds();
		assertThat(feeds).hasSizeGreaterThan(10);
		assertThat(feeds).allSatisfy(f -> assertThat(f.url()).startsWith("https://"));
		assertThat(Map.of("in", feeds.stream().filter(f -> "IN".equals(f.country())).count())).containsEntry("in", 1L);
	}
}
