package io.github.jrpryer.worldinlayers.layers.earthquakes;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Geometry;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Major earthquakes from the USGS catalogue, live for the present and back to 1900 on the timeline.
 * The magnitude threshold rises with the time span so each view shows the events that matter:
 * M4.5+ for the last 30 days, M5+ for a month, M6+ for a year.
 *
 * <p>Results are cached in memory: the present for 10 minutes, the current month/year for an hour,
 * anything older for a week (the past rarely changes).
 */
@Component
public class EarthquakesLayer implements DataLayer {

	static final String USGS_QUERY = "https://earthquake.usgs.gov/fdsnws/event/1/query";
	static final String SOURCE = "U.S. Geological Survey (USGS)";
	static final int MAX_EVENTS = 2000;
	static final int MAX_CACHE_ENTRIES = 500;

	/** Downloads a URL's body. Swapped for a fake in tests so they never touch the network. */
	@FunctionalInterface
	interface Fetcher {
		String get(URI uri) throws IOException, InterruptedException;
	}

	/** The time span and threshold for one timeline position. */
	record Window(String key, Instant start, Instant end, double minMagnitude, String description, Duration cacheFor) {
	}

	private record Cached(FeatureCollection data, Instant expires) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record UsgsResponse(List<UsgsFeature> features) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record UsgsFeature(String id, UsgsProperties properties, UsgsGeometry geometry) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record UsgsProperties(Double mag, String place, Long time, String url, String title) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record UsgsGeometry(List<Double> coordinates) {
	}

	private static final LayerDescriptor DESCRIPTOR = new LayerDescriptor("earthquakes", "Major earthquakes",
			"Earthquakes from the USGS catalogue. Marker size shows magnitude. The threshold rises with the time span: "
					+ "M4.5+ for the last 30 days, M5+ per month, M6+ per year. Records before the 1970s are less complete.",
			"Hazards", LayerKind.POINTS, TimeSupport.FULL_TIMELINE, SOURCE, List.of());

	private final JsonMapper json = JsonMapper.builder().build();
	private final Map<String, Cached> cache = new ConcurrentHashMap<>();
	private final Fetcher fetcher;
	private final Clock clock;

	public EarthquakesLayer() {
		this(httpFetcher(), Clock.systemUTC());
	}

	EarthquakesLayer(Fetcher fetcher, Clock clock) {
		this.fetcher = fetcher;
		this.clock = clock;
	}

	@Override
	public LayerDescriptor descriptor() {
		return DESCRIPTOR;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Instant now = clock.instant();
		Window window = window(query, now);
		Cached cached = cache.get(window.key());
		if (cached != null && cached.expires().isAfter(now)) {
			return cached.data();
		}
		FeatureCollection data = parse(download(window), window);
		if (cache.size() >= MAX_CACHE_ENTRIES) {
			cache.values().removeIf(c -> !c.expires().isAfter(now));
		}
		cache.put(window.key(), new Cached(data, now.plus(window.cacheFor())));
		return data;
	}

	/**
	 * Forgets cached results that can still change (the present, this month, this year), so the next request
	 * asks USGS again. Older months and years are kept: they don't change.
	 */
	public void clearRecent() {
		Instant now = clock.instant();
		YearMonth thisMonth = YearMonth.from(now.atZone(ZoneOffset.UTC));
		cache.keySet().removeIf(key -> key.equals("present") || key.equals(thisMonth.toString())
				|| key.equals(String.valueOf(thisMonth.getYear())));
	}

	Window window(LayerQuery query, Instant now) {
		YearMonth thisMonth = YearMonth.from(now.atZone(ZoneOffset.UTC));
		if (query.month() != null) {
			YearMonth m = query.month();
			Instant start = m.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
			Instant end = min(m.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC), now);
			String name = m.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + m.getYear();
			return new Window(m.toString(), start, end, 5.0, "M5+ in " + name,
					m.equals(thisMonth) ? Duration.ofHours(1) : Duration.ofDays(7));
		}
		if (query.year() != null) {
			Year y = query.year();
			Instant start = y.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
			Instant end = min(y.plusYears(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC), now);
			return new Window(y.toString(), start, end, 6.0, "M6+ in " + y,
					y.getValue() == thisMonth.getYear() ? Duration.ofHours(1) : Duration.ofDays(7));
		}
		return new Window("present", now.minus(30, ChronoUnit.DAYS), now, 4.5, "M4.5+ in the last 30 days", Duration.ofMinutes(10));
	}

	URI url(Window window) {
		DateTimeFormatter f = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
		String start = LocalDateTime.ofInstant(window.start().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC).format(f);
		String end = LocalDateTime.ofInstant(window.end().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC).format(f);
		return URI.create(USGS_QUERY + "?format=geojson&eventtype=earthquake&orderby=magnitude"
				+ "&limit=" + MAX_EVENTS + "&minmagnitude=" + window.minMagnitude()
				+ "&starttime=" + start + "&endtime=" + end);
	}

	private String download(Window window) {
		try {
			return fetcher.get(url(window));
		}
		catch (IOException e) {
			throw new LayerUnavailableException("The USGS earthquake service didn't respond: " + e.getMessage(), e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new LayerUnavailableException("Interrupted while contacting USGS", e);
		}
	}

	FeatureCollection parse(String body, Window window) {
		UsgsResponse response;
		try {
			response = json.readValue(body, UsgsResponse.class);
		}
		catch (JacksonException e) {
			throw new LayerUnavailableException("USGS sent a response that couldn't be read", e);
		}
		List<Feature> features = new ArrayList<>();
		double strongest = window.minMagnitude();
		for (UsgsFeature f : response.features() == null ? List.<UsgsFeature>of() : response.features()) {
			UsgsProperties p = f.properties();
			if (p == null || p.mag() == null || f.geometry() == null || f.geometry().coordinates() == null
					|| f.geometry().coordinates().size() < 2) {
				continue;
			}
			List<Double> c = f.geometry().coordinates();
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", p.mag());
			props.put("label", p.title() != null ? p.title() : "M " + p.mag() + " - " + p.place());
			if (p.time() != null) {
				props.put("time", Instant.ofEpochMilli(p.time()).toString());
			}
			if (c.size() > 2 && c.get(2) != null) {
				props.put("depthKm", c.get(2));
			}
			props.put("url", p.url());
			features.add(Feature.of(f.id(), Geometry.point(c.get(0), c.get(1)), props));
			strongest = Math.max(strongest, p.mag());
		}
		Legend legend = new Legend("Earthquake magnitude, " + window.description(), "", window.minMagnitude(),
				Math.max(strongest, window.minMagnitude() + 1));
		return FeatureCollection.of(features, legend);
	}

	private static Instant min(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

	static Fetcher httpFetcher() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		return uri -> {
			HttpRequest request = HttpRequest.newBuilder(uri)
					.header("User-Agent", "map-layer-fetcher/0.1 (Java HttpClient)")
					.timeout(Duration.ofSeconds(30))
					.GET().build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() != 200) {
				throw new IOException("HTTP " + response.statusCode());
			}
			return response.body();
		};
	}
}
