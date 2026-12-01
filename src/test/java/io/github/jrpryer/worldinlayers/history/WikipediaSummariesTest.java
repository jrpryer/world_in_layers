package io.github.jrpryer.worldinlayers.history;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WikipediaSummariesTest {

	private static final Clock NOW = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

	private static final String WIKIDATA = """
			{"entities":{"Q15180":{"sitelinks":{"enwiki":{"site":"enwiki","title":"Soviet Union"}}}}}""";
	private static final String WIKIPEDIA = """
			{"title":"Soviet Union","description":"Country in Eurasia (1922–1991)",
			 "extract":"The Union of Soviet Socialist Republics was a transcontinental country that spanned much of Eurasia from 1922 until 1991.",
			 "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Soviet_Union"}}}""";

	@Test
	void findsTheArticleThroughWikidataAndKeepsIt() {
		List<URI> asked = new ArrayList<>();
		HttpFetcher fetcher = uri -> {
			asked.add(uri);
			return (uri.getHost().equals("www.wikidata.org") ? WIKIDATA : WIKIPEDIA).getBytes(StandardCharsets.UTF_8);
		};
		WikipediaSummaries summaries = new WikipediaSummaries(fetcher, false, NOW);

		assertThat(summaries.summary("Q15180")).hasValueSatisfying(s -> {
			assertThat(s.title()).isEqualTo("Soviet Union");
			assertThat(s.description()).isEqualTo("Country in Eurasia (1922–1991)");
			assertThat(s.extract()).startsWith("The Union of Soviet Socialist Republics");
			assertThat(s.url()).isEqualTo("https://en.wikipedia.org/wiki/Soviet_Union");
		});
		summaries.summary("Q15180");
		assertThat(asked).hasSize(2); // once to Wikidata, once to Wikipedia, then from memory
		assertThat(asked.get(1).toString()).isEqualTo("https://en.wikipedia.org/api/rest_v1/page/summary/Soviet_Union");
	}

	@Test
	void anythingButAWikidataIdIsRefusedWithoutAsking() {
		WikipediaSummaries summaries = new WikipediaSummaries(uri -> {
			throw new AssertionError("must not fetch");
		}, false, NOW);
		assertThat(summaries.summary("../etc")).isEmpty();
	}

	@Test
	void aFailureIsNotRetriedStraightAway() {
		List<URI> asked = new ArrayList<>();
		WikipediaSummaries summaries = new WikipediaSummaries(uri -> {
			asked.add(uri);
			throw new IOException("www.wikidata.org answered HTTP 503");
		}, false, NOW);
		assertThat(summaries.summary("Q15180")).isEmpty();
		assertThat(summaries.summary("Q15180")).isEmpty();
		assertThat(asked).hasSize(1);
	}
}
