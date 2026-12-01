package io.github.jrpryer.worldinlayers.tiles;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenStreetMap vector tiles and map fonts for the globe's close-up, fetched by the server from OpenFreeMap
 * (free, no key; data © OpenStreetMap contributors, ODbL) and kept in memory. Visitors' browsers only talk to
 * this server, as with the flags and Wikipedia summaries: nothing for a blocker or a flaky first request to
 * break, and OpenFreeMap sees one request per tile rather than one per visitor.
 *
 * <p>OpenFreeMap publishes a new planet build every week or so under a dated path; the current one is read
 * from its TileJSON (rechecked hourly).
 */
@Service
public class MapTiles {

	private static final Logger log = LoggerFactory.getLogger(MapTiles.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	static final String TILEJSON = "https://tiles.openfreemap.org/planet";
	static final String FONTS = "https://tiles.openfreemap.org/fonts/";
	public static final int MAX_ZOOM = 14;
	/** Memory for cached tiles and fonts, by their size: enough for a few busy areas, small beside the heap. */
	static final long CACHE_BYTES = 64L * 1024 * 1024;

	/** A tile or font answer; an empty body is an empty tile (open sea, say). */
	public record Blob(byte[] body) {
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private volatile String template;
	private volatile Instant templateUntil = Instant.MIN;
	private final LinkedHashMap<String, Blob> cache = new LinkedHashMap<>(512, 0.75f, true);
	private long cachedBytes;

	/** @param offline never contact OpenFreeMap ({@code tiles.offline=true}) */
	@Autowired
	public MapTiles(@Value("${tiles.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(20)), offline, Clock.systemUTC());
	}

	MapTiles(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** Whether z/x/y names a real tile (0 ≤ x, y < 2^z, up to the deepest zoom OpenFreeMap serves). */
	public static boolean valid(int z, int x, int y) {
		if (z < 0 || z > MAX_ZOOM) {
			return false;
		}
		int n = 1 << z;
		return x >= 0 && x < n && y >= 0 && y < n;
	}

	/** A vector tile, or empty when it can't be had now (the map then just shows less detail there). */
	public Optional<Blob> tile(int z, int x, int y) {
		if (offline || !valid(z, x, y)) {
			return Optional.empty();
		}
		String key = "t/" + z + "/" + x + "/" + y;
		Blob hit = cached(key);
		if (hit != null) {
			return Optional.of(hit);
		}
		Optional<String> url = template().map(t -> t.replace("{z}", String.valueOf(z)).replace("{x}", String.valueOf(x))
				.replace("{y}", String.valueOf(y)));
		return url.flatMap(u -> fetch(key, u));
	}

	/** A range of glyphs ("0-255") of a font stack ("Noto Sans Regular"), for the map's labels. */
	public Optional<Blob> font(String stack, String range) {
		if (offline || !stack.matches("[A-Za-z0-9 ,-]{1,80}") || !range.matches("\\d{1,5}-\\d{1,5}")) {
			return Optional.empty();
		}
		String key = "f/" + stack + "/" + range;
		Blob hit = cached(key);
		if (hit != null) {
			return Optional.of(hit);
		}
		return fetch(key, FONTS + stack.replace(" ", "%20").replace(",", "%2C") + "/" + range + ".pbf");
	}

	private Optional<Blob> fetch(String key, String url) {
		try {
			Blob blob = new Blob(fetcher.get(URI.create(url)));
			remember(key, blob);
			return Optional.of(blob);
		}
		catch (IOException e) {
			if (String.valueOf(e.getMessage()).matches(".*HTTP (204|404)$")) {
				Blob empty = new Blob(new byte[0]); // nothing there: an empty tile, worth remembering too
				remember(key, empty);
				return Optional.of(empty);
			}
			log.info("Map tile {} unavailable: {}", key, e.getMessage());
			return Optional.empty();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
	}

	/** The current planet build's tile URL template, from OpenFreeMap's TileJSON. */
	Optional<String> template() {
		Instant now = clock.instant();
		if (template == null || templateUntil.isBefore(now)) {
			synchronized (this) {
				if (template == null || templateUntil.isBefore(now)) {
					try {
						String t = JSON.readTree(fetcher.get(URI.create(TILEJSON))).path("tiles").path(0).asString("");
						if (t.contains("{z}")) {
							template = t;
						}
						templateUntil = now.plus(Duration.ofHours(1));
					}
					catch (IOException | RuntimeException e) {
						log.info("OpenFreeMap TileJSON unavailable: {}", e.getMessage());
						templateUntil = now.plus(Duration.ofMinutes(1)); // keep the last one; try again soon
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
			}
		}
		return Optional.ofNullable(template);
	}

	private synchronized Blob cached(String key) {
		return cache.get(key);
	}

	private synchronized void remember(String key, Blob blob) {
		Blob old = cache.put(key, blob);
		cachedBytes += blob.body().length - (old == null ? 0 : old.body().length);
		for (Iterator<Map.Entry<String, Blob>> it = cache.entrySet().iterator(); cachedBytes > CACHE_BYTES && it.hasNext();) {
			cachedBytes -= it.next().getValue().body().length;
			it.remove();
		}
	}
}
