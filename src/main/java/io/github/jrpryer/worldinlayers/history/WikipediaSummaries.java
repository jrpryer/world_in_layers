package io.github.jrpryer.worldinlayers.history;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A short introduction to a country, historical state or event, for the country panel: the first lines of
 * its English Wikipedia article (CC BY-SA), found through its Wikidata id.
 *
 * <p>Each summary is fetched once and kept in memory, so visitors' browsers never contact Wikipedia and
 * Wikipedia sees one request per article rather than one per visitor.
 */
@Service
public class WikipediaSummaries {

	private static final Logger log = LoggerFactory.getLogger(WikipediaSummaries.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final int MAX_CACHED = 3000;
	private static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(15);

	/** @param url the article, for "Read more" */
	public record Summary(String id, String title, String description, String extract, String url) {
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private final Map<String, Optional<Summary>> cache = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Optional<Summary>> eldest) {
			return size() > MAX_CACHED;
		}
	});
	private final Map<String, Instant> failedUntil = new ConcurrentHashMap<>();

	/** @param offline never contact Wikipedia ({@code summaries.offline=true}, as the tests do) */
	@Autowired
	public WikipediaSummaries(@Value("${summaries.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(15)), offline, Clock.systemUTC());
	}

	WikipediaSummaries(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** The summary for a Wikidata id such as "Q15180", or empty if it has no English article or can't be fetched now. */
	public Optional<Summary> summary(String wikidataId) {
		if (!wikidataId.matches("Q\\d+")) {
			return Optional.empty();
		}
		Optional<Summary> cached = cache.get(wikidataId);
		if (cached != null) {
			return cached;
		}
		Instant now = clock.instant();
		Instant retry = failedUntil.get(wikidataId);
		if (offline || (retry != null && retry.isAfter(now))) {
			return Optional.empty();
		}
		try {
			JsonNode entity = JSON.readTree(fetcher.get(URI.create("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=" + wikidataId
					+ "&props=sitelinks&sitefilter=enwiki&format=json")));
			String title = entity.path("entities").path(wikidataId).path("sitelinks").path("enwiki").path("title").asString("");
			Optional<Summary> result = Optional.empty();
			if (!title.isEmpty()) {
				JsonNode page = JSON.readTree(fetcher.get(URI.create("https://en.wikipedia.org/api/rest_v1/page/summary/"
						+ URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8).replace("+", "%20"))));
				result = Optional.of(new Summary(wikidataId, page.path("title").asString(title), page.path("description").asString(""),
						page.path("extract").asString(""), page.path("content_urls").path("desktop").path("page").asString(
								"https://en.wikipedia.org/wiki/" + title.replace(' ', '_'))));
			}
			cache.put(wikidataId, result);
			failedUntil.remove(wikidataId);
			return result;
		}
		catch (IOException | RuntimeException e) {
			log.info("Wikipedia summary for {} unavailable: {}", wikidataId, e.getMessage());
			failedUntil.put(wikidataId, now.plus(RETRY_AFTER_FAILURE));
			return Optional.empty();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
	}
}
