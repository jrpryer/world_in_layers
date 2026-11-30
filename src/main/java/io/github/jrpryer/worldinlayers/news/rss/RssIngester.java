package io.github.jrpryer.worldinlayers.news.rss;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import io.github.jrpryer.worldinlayers.news.IncomingStory;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Collects stories from the outlet feeds listed in src/main/resources/news/rss-feeds.yml.
 * One feed failing never stops the others.
 */
@Component
public class RssIngester {

	static final String FEEDS_FILE = "news/rss-feeds.yml";
	static final Duration MAX_AGE = Duration.ofDays(7);
	static final int MAX_SUMMARY = 600;

	private static final Logger log = LoggerFactory.getLogger(RssIngester.class);
	private static final Pattern TAGS = Pattern.compile("<[^>]*>");
	private static final Pattern SPACES = Pattern.compile("\\s+");

	/** One configured feed. */
	public record Feed(String name, String url, String language, String country) {
	}

	private final List<Feed> feeds;
	private final HttpFetcher fetcher;

	public RssIngester() {
		this(loadFeeds(RssIngester.class.getClassLoader().getResourceAsStream(FEEDS_FILE)), HttpFetcher.standard(Duration.ofSeconds(20)));
	}

	RssIngester(List<Feed> feeds, HttpFetcher fetcher) {
		this.feeds = List.copyOf(feeds);
		this.fetcher = fetcher;
	}

	public List<Feed> feeds() {
		return feeds;
	}

	/** Fetches every feed; stories older than a week are skipped. */
	public List<IncomingStory> fetchAll(Instant now) {
		List<IncomingStory> stories = new ArrayList<>();
		for (Feed feed : feeds) {
			try {
				List<IncomingStory> fromFeed = parse(fetcher.get(URI.create(feed.url())), feed, now);
				stories.addAll(fromFeed);
			}
			catch (IOException | RuntimeException e) {
				log.warn("RSS feed '{}' failed: {}", feed.name(), e.getMessage());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		return stories;
	}

	List<IncomingStory> parse(byte[] body, Feed feed, Instant now) throws IOException {
		SyndFeed syndFeed;
		try {
			syndFeed = new SyndFeedInput().build(new XmlReader(new ByteArrayInputStream(body)));
		}
		catch (com.rometools.rome.io.FeedException e) {
			throw new IOException("not a readable feed: " + e.getMessage(), e);
		}
		List<IncomingStory> stories = new ArrayList<>();
		for (SyndEntry entry : syndFeed.getEntries()) {
			String url = entry.getLink() != null ? entry.getLink().strip() : null;
			String title = clean(entry.getTitle());
			if (url == null || url.isEmpty() || title.isEmpty() || !url.startsWith("http")) {
				continue;
			}
			Instant published = firstNonNull(entry.getPublishedDate(), entry.getUpdatedDate(), now);
			if (published.isBefore(now.minus(MAX_AGE))) {
				continue;
			}
			if (published.isAfter(now)) {
				published = now; // some feeds date items slightly in the future
			}
			String summary = entry.getDescription() != null ? clean(entry.getDescription().getValue()) : "";
			if (summary.length() > MAX_SUMMARY) {
				summary = summary.substring(0, MAX_SUMMARY - 1).strip() + "…";
			}
			stories.add(new IncomingStory(url, title, summary.isEmpty() ? null : summary, feed.name(), feed.language(),
					published, feed.country(), false, null, null, null, false, "rss", false));
		}
		return stories;
	}

	/** Strips HTML tags, decodes entities (named and numeric) and collapses whitespace. */
	static String clean(String html) {
		if (html == null) {
			return "";
		}
		String text = TAGS.matcher(html).replaceAll(" ")
				.replace("&nbsp;", " ").replace("&quot;", "\"").replace("&apos;", "'")
				.replace("&lt;", "<").replace("&gt;", ">");
		text = NUMERIC_ENTITY.matcher(text).replaceAll(m -> {
			int codePoint = m.group(1) != null ? Integer.parseInt(m.group(1), 16) : Integer.parseInt(m.group(2));
			return java.util.regex.Matcher.quoteReplacement(codePoint == 160 ? " " : Character.toString(codePoint));
		});
		text = text.replace("&amp;", "&"); // last, so "&amp;lt;" stays "&lt;"
		return SPACES.matcher(text).replaceAll(" ").strip();
	}

	private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(?:x([0-9a-fA-F]{1,6})|([0-9]{1,7}));");

	private static Instant firstNonNull(Date a, Date b, Instant fallback) {
		return a != null ? a.toInstant() : b != null ? b.toInstant() : fallback;
	}

	@SuppressWarnings("unchecked")
	static List<Feed> loadFeeds(InputStream in) {
		Map<String, Object> root;
		try (in) {
			root = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		List<Feed> feeds = new ArrayList<>();
		for (Object item : (List<Object>) root.get("feeds")) {
			Map<String, Object> f = (Map<String, Object>) item;
			Object language = f.getOrDefault("language", "en");
			Object country = f.get("country");
			feeds.add(new Feed(f.get("name").toString(), f.get("url").toString(), language.toString(),
					country == null ? null : country.toString()));
		}
		return feeds;
	}
}
