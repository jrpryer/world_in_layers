package io.github.jrpryer.worldinlayers.flags;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
 * Flag images for the country panel: countries, states and provinces, the regions they sit in, and cities.
 *
 * <p>{@code static/data/flags.json} (built from Wikidata by {@code scripts/PrepareMapData.java flags}) names
 * the Wikimedia Commons file of each flag. The first time a flag is asked for, this fetches a small PNG of it
 * from Commons and keeps it in memory. Visitors' browsers only ever talk to this app, and Commons sees one
 * request per flag rather than one per visitor. Flags on Commons are almost all public domain.
 *
 * <p>Only ids listed in flags.json are fetched, so this can't be used to pull arbitrary files through the app.
 */
@Service
public class FlagImages {

	private static final Logger log = LoggerFactory.getLogger(FlagImages.class);
	private static final String LIST = "static/data/flags.json";
	/** One of Wikimedia's standard thumbnail widths; sharp at the panel's sizes on high-density screens. */
	static final int WIDTH = 120;
	private static final int MAX_CACHED = 5000; // ~2-6 KB each
	private static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(15);

	/** A flag image and its media type (image/png for almost all). */
	public record Image(byte[] bytes, String contentType) {
	}

	private final Map<String, String> files;
	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private final Map<String, Image> cache = java.util.Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
			return size() > MAX_CACHED;
		}
	});
	private final Map<String, Instant> failedUntil = new ConcurrentHashMap<>();

	/** @param offline never contact Wikimedia ({@code flags.offline=true}, as the tests do) */
	@Autowired
	public FlagImages(@Value("${flags.offline:false}") boolean offline) {
		this(loadList(), HttpFetcher.standard(Duration.ofSeconds(15)), offline, Clock.systemUTC());
	}

	FlagImages(Map<String, String> files, HttpFetcher fetcher, boolean offline, Clock clock) {
		this.files = files;
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** The flag for a Wikidata id such as "Q1439" (Texas), or empty if there's none or it can't be fetched now. */
	public Optional<Image> image(String wikidataId) {
		String file = files.get(wikidataId);
		if (file == null) {
			return Optional.empty();
		}
		Image cached = cache.get(wikidataId);
		if (cached != null) {
			return Optional.of(cached);
		}
		Instant now = clock.instant();
		Instant retry = failedUntil.get(wikidataId);
		if (offline || (retry != null && retry.isAfter(now))) {
			return Optional.empty();
		}
		try {
			byte[] bytes = fetcher.get(thumbnailUri(file));
			String type = imageType(bytes);
			if (type == null) {
				throw new IOException("not an image");
			}
			Image image = new Image(bytes, type);
			cache.put(wikidataId, image);
			failedUntil.remove(wikidataId);
			return Optional.of(image);
		}
		catch (IOException e) {
			log.info("Flag {} ({}) unavailable: {}", wikidataId, file, e.getMessage());
			failedUntil.put(wikidataId, now.plus(RETRY_AFTER_FAILURE));
			return Optional.empty();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
	}

	/** Commons redirects this to a PNG thumbnail of the file (SVG flags are drawn to PNG at that width). */
	static URI thumbnailUri(String file) {
		String name = URLEncoder.encode(file.replace(' ', '_'), StandardCharsets.UTF_8);
		return URI.create("https://commons.wikimedia.org/wiki/Special:FilePath/" + name + "?width=" + WIDTH);
	}

	/** The media type from the file's first bytes, or null if it isn't an image we expect. */
	static String imageType(byte[] b) {
		if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
			return "image/png";
		}
		if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
			return "image/jpeg";
		}
		if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
			return "image/gif";
		}
		if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
			return "image/webp";
		}
		return null;
	}

	static Map<String, String> loadList() {
		try (InputStream in = FlagImages.class.getClassLoader().getResourceAsStream(LIST)) {
			if (in == null) {
				log.warn("{} is missing, so no flags will be shown (run scripts/PrepareMapData.java flags)", LIST);
				return Map.of();
			}
			JsonNode flags = JsonMapper.builder().build().readTree(in).path("flags");
			Map<String, String> files = new java.util.HashMap<>();
			flags.properties().forEach(e -> files.put(e.getKey(), e.getValue().asString()));
			return Map.copyOf(files);
		}
		catch (IOException e) {
			log.warn("Couldn't read {}: {}", LIST, e.getMessage());
			return Map.of();
		}
	}
}
