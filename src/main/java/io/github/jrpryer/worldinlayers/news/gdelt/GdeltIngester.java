package io.github.jrpryer.worldinlayers.news.gdelt;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipInputStream;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.news.IncomingStory;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Collects stories from the GDELT 2.0 event files, published every 15 minutes
 * (https://www.gdeltproject.org/data.html). Each file lists ~1,000 news events from ~200 English-language
 * articles worldwide, with where each event happened. There is no request limit on these files (unlike
 * GDELT's search API), so they are a dependable second source next to the RSS feeds.
 *
 * <p>Per article: the home country is where its most-mentioned event happened (GDELT reads the whole
 * article, so this beats guessing from a headline); the headline is rebuilt from the URL; and the story is
 * marked a crisis when any event is an assault, fight or mass violence (CAMEO root codes 18-20).
 */
@Component
public class GdeltIngester {

	static final String LAST_UPDATE = "https://data.gdeltproject.org/gdeltv2/lastupdate.txt";
	static final String FILE_URL = "https://data.gdeltproject.org/gdeltv2/%s.export.CSV.zip";
	static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

	// GDELT 2.0 event table columns (0-based)
	static final int NUM_MENTIONS = 31;
	static final int EVENT_ROOT_CODE = 28;
	static final int ACTION_COUNTRY = 53;
	static final int ACTION_LAT = 56;
	static final int ACTION_LON = 57;
	static final int DATE_ADDED = 59;
	static final int SOURCE_URL = 60;
	static final int COLUMNS = 61;

	private static final Set<String> VIOLENT_ROOT_CODES = Set.of("18", "19", "20");

	private final Map<String, String> fipsToIso = new HashMap<>();
	private final HttpFetcher fetcher;

	@Autowired
	public GdeltIngester(ReferenceLists lists) {
		this(lists, HttpFetcher.standard(Duration.ofSeconds(30)));
	}

	GdeltIngester(ReferenceLists lists, HttpFetcher fetcher) {
		for (Country c : lists.countries()) {
			for (String fips : c.fips()) {
				fipsToIso.put(fips, c.iso());
			}
		}
		this.fetcher = fetcher;
	}

	/** The timestamp of the newest file GDELT has published, e.g. "20261130183000". */
	public String latestStamp() throws IOException, InterruptedException {
		String index = fetcher.getString(URI.create(LAST_UPDATE));
		for (String line : index.split("\n")) {
			int at = line.indexOf(".export.CSV.zip");
			if (at > 14) {
				return line.substring(at - 14, at);
			}
		}
		throw new IOException("GDELT's lastupdate.txt listed no export file");
	}

	/** The stamp of the file published {@code steps} × 15 minutes before {@code stamp}. */
	public static String earlierStamp(String stamp, int steps) {
		return LocalDateTime.parse(stamp, STAMP).minusMinutes(15L * steps).format(STAMP);
	}

	/** Downloads and parses one 15-minute file. */
	public List<IncomingStory> fetchFile(String stamp) throws IOException, InterruptedException {
		byte[] zip = fetcher.get(URI.create(FILE_URL.formatted(stamp)));
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
			if (in.getNextEntry() == null) {
				throw new IOException("empty GDELT file " + stamp);
			}
			return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
	}

	private record Event(String country, double lat, double lon, int mentions, boolean violent, Instant added) {
	}

	List<IncomingStory> parse(String tsv) throws IOException {
		Map<String, List<Event>> byUrl = new LinkedHashMap<>();
		try (BufferedReader lines = new BufferedReader(new InputStreamReader(
				new ByteArrayInputStream(tsv.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8))) {
			String line;
			while ((line = lines.readLine()) != null) {
				String[] c = line.split("\t", -1);
				if (c.length < COLUMNS || !c[SOURCE_URL].startsWith("http")) {
					continue;
				}
				String iso = fipsToIso.get(c[ACTION_COUNTRY]);
				byUrl.computeIfAbsent(c[SOURCE_URL], k -> new ArrayList<>()).add(new Event(iso,
						number(c[ACTION_LAT]), number(c[ACTION_LON]), (int) number(c[NUM_MENTIONS]),
						VIOLENT_ROOT_CODES.contains(c[EVENT_ROOT_CODE]), added(c[DATE_ADDED])));
			}
		}

		List<IncomingStory> stories = new ArrayList<>();
		byUrl.forEach((url, events) -> {
			Optional<String> title = UrlTitles.fromUrl(url);
			if (title.isEmpty()) {
				return;
			}
			Map<String, Integer> mentionsByCountry = new HashMap<>();
			Set<String> countries = new LinkedHashSet<>();
			for (Event e : events) {
				if (e.country() != null) {
					mentionsByCountry.merge(e.country(), Math.max(1, e.mentions()), Integer::sum);
					countries.add(e.country());
				}
			}
			String home = mentionsByCountry.entrySet().stream()
					.max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
			Event where = events.stream().filter(e -> home != null && home.equals(e.country())
					&& !Double.isNaN(e.lat())).findFirst().orElse(null);
			Instant added = events.stream().map(Event::added).filter(a -> a != null).findFirst().orElse(Instant.now());
			boolean violent = events.stream().anyMatch(Event::violent);
			stories.add(new IncomingStory(url, title.get(), null, domain(url), "en", added, home, true,
					where == null ? null : where.lat(), where == null ? null : where.lon(),
					countries, violent, "gdelt", true));
		});
		return stories;
	}

	static String domain(String url) {
		try {
			String host = URI.create(url).getHost();
			return host == null ? null : host.startsWith("www.") ? host.substring(4) : host;
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static double number(String s) {
		try {
			return s.isEmpty() ? Double.NaN : Double.parseDouble(s);
		}
		catch (NumberFormatException e) {
			return Double.NaN;
		}
	}

	private static Instant added(String stamp) {
		try {
			return LocalDateTime.parse(stamp, STAMP).toInstant(ZoneOffset.UTC);
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}
}
