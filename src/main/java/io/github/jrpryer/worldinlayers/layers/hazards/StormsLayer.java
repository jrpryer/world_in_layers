package io.github.jrpryer.worldinlayers.layers.hazards;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Geometry;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tropical storms: the tracks of hurricanes, typhoons and cyclones from NOAA's IBTrACS (v04r01, public domain).
 *
 * <p>Storms since 1900 are bundled as data/storms.json by {@code scripts/PrepareMapData.java storms}. The
 * newest ones come from IBTrACS' "last 3 years" file, fetched at most every 12 hours (NOAA updates it about
 * weekly), so the present season keeps up without re-running the script. A line per storm active during the
 * timeline's year or month (or the last 12 months), thicker for stronger peak winds.
 */
@Component
public class StormsLayer implements DataLayer {

	private static final Logger log = LoggerFactory.getLogger(StormsLayer.class);
	static final String DATA_FILE = "data/storms.json";
	static final URI RECENT = URI.create("https://www.ncei.noaa.gov/data/international-best-track-archive-for-climate-stewardship-ibtracs/"
			+ "v04r01/access/csv/ibtracs.last3years.list.v04r01.csv");
	static final Duration REFRESH = Duration.ofHours(12);
	static final String SOURCE = "NOAA NCEI IBTrACS (public domain)";
	static final int TOP = 6;

	/** One storm: peak wind in knots, peak Saffir-Simpson category (-5 to 5; 1-5 for hurricane strength). */
	record Storm(String sid, String name, int season, String basin, LocalDateTime start, LocalDateTime end, int wind, int category,
			List<double[]> track) {
	}

	private final Map<String, Storm> bundled;
	private final HttpFetcher fetcher;
	private final Clock clock;
	private final boolean offline;
	private Map<String, Storm> recent = Map.of();
	private Instant recentAt = Instant.EPOCH;
	private final LayerDescriptor descriptor = new LayerDescriptor("storms", "Tropical storms",
			"Tracks of hurricanes, typhoons and cyclones at the time the timeline shows; thicker lines had stronger winds. "
					+ "Back to 1900; now means the last 12 months.",
			"Hazards", LayerKind.LINES, TimeSupport.FULL_TIMELINE, SOURCE, List.of());

	/** @param offline never fetch the newest storms ({@code hazards.offline=true}, as the tests do) */
	@Autowired
	public StormsLayer(@Value("${hazards.offline:false}") boolean offline) {
		this(load(), HttpFetcher.standard(Duration.ofMinutes(2)), Clock.systemUTC(), offline);
	}

	StormsLayer(Map<String, Storm> bundled, HttpFetcher fetcher, Clock clock, boolean offline) {
		this.bundled = bundled;
		this.fetcher = fetcher;
		this.clock = clock;
		this.offline = offline;
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	/** Fetch the newest storms again on the next request (the Update button). */
	public synchronized void expire() {
		recentAt = Instant.EPOCH;
	}

	/** Bundled storms, with the newest file's versions of recent ones (it has later fixes and revisions). */
	synchronized Map<String, Storm> storms() {
		Instant now = clock.instant();
		if (!offline && recentAt.plus(REFRESH).isBefore(now)) {
			recentAt = now; // also after a failure: don't retry on every request
			try {
				recent = parseCsv(new String(fetcher.get(RECENT), StandardCharsets.UTF_8));
			}
			catch (IOException e) {
				log.warn("Couldn't fetch the newest storms from IBTrACS; showing the bundled ones: {}", e.getMessage());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if (recent.isEmpty()) {
			return bundled;
		}
		Map<String, Storm> all = new HashMap<>(bundled);
		all.putAll(recent);
		return all;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Period period = Period.of(query, LocalDate.now(clock));
		List<Storm> found = storms().values().stream()
				.filter(s -> period.overlaps(s.start().toLocalDate(), s.end().toLocalDate()))
				.sorted(Comparator.comparing(Storm::start))
				.toList();
		List<Feature> features = new ArrayList<>();
		for (Storm s : found) {
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", s.wind());
			props.put("label", title(s) + " · " + strength(s) + " · " + dates(s));
			props.put("url", "https://ncics.org/ibtracs/index.php?name=v04r01-" + s.sid());
			features.add(Feature.of(s.sid(), Geometry.multiLine(split(s.track())), props));
		}
		List<Row> rows = found.stream()
				.sorted(Comparator.comparingInt(Storm::wind).reversed())
				.limit(TOP)
				.map(s -> new Row(title(s), strength(s) + " · " + dates(s), "https://ncics.org/ibtracs/index.php?name=v04r01-" + s.sid()))
				.toList();
		String count = found.size() + (found.size() == 1 ? " tropical storm " : " tropical storms ") + period.description();
		Summary summary = new Summary(found.isEmpty() ? "No tropical storms recorded " + period.description() : count + "; the strongest:", rows);
		return FeatureCollection.of(features, new Legend("Peak wind", " kt", 35, 160), summary);
	}

	/** "Hurricane Katrina", "Typhoon Haiyan", "Cyclone Idai", "Tropical storm Alberto", "Unnamed storm" */
	static String title(Storm s) {
		String kind;
		if (s.wind() >= 64) {
			kind = switch (s.basin()) {
				case "NA", "EP" -> "Hurricane";
				case "WP" -> "Typhoon";
				default -> "Cyclone";
			};
		}
		else {
			kind = s.wind() >= 34 ? "Tropical storm" : "Tropical depression";
		}
		if (s.name() == null) {
			return "Unnamed " + kind.toLowerCase(Locale.ENGLISH) + " (" + s.season() + ")";
		}
		String name = s.name().charAt(0) + s.name().substring(1).toLowerCase(Locale.ENGLISH);
		return kind + " " + name + " (" + s.season() + ")";
	}

	/** "Category 5 · 150 kt" or "45 kt" */
	static String strength(Storm s) {
		String wind = s.wind() > 0 ? s.wind() + " kt peak wind" : "wind not recorded";
		return s.category() >= 1 ? "Category " + s.category() + " · " + wind : wind;
	}

	/** "23–31 Aug 2005", "28 Sep – 6 Oct 2016", "29 Dec 2019 – 4 Jan 2020" */
	static String dates(Storm s) {
		LocalDate a = s.start().toLocalDate();
		LocalDate b = s.end().toLocalDate();
		DateTimeFormatter full = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
		if (a.getYear() != b.getYear()) {
			return full.format(a) + " – " + full.format(b);
		}
		if (a.getMonth() != b.getMonth()) {
			return DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).format(a) + " – " + full.format(b);
		}
		return a.equals(b) ? full.format(b) : a.getDayOfMonth() + "–" + full.format(b);
	}

	/** A track as lines, broken where it crosses the 180th meridian so it doesn't streak across the whole map. */
	static List<List<List<Double>>> split(List<double[]> track) {
		List<List<List<Double>>> lines = new ArrayList<>();
		List<List<Double>> line = new ArrayList<>();
		double[] previous = null;
		for (double[] p : track) {
			if (previous != null && Math.abs(p[0] - previous[0]) > 180) {
				if (line.size() > 1) {
					lines.add(line);
				}
				line = new ArrayList<>();
			}
			line.add(List.of(p[0], p[1]));
			previous = p;
		}
		if (line.size() > 1) {
			lines.add(line);
		}
		return lines;
	}

	/**
	 * Reads an IBTrACS "list" CSV: a header row, a units row, then one row per fix. Keeps each storm's own
	 * track (see {@link #isMainTrack}) at its six-hourly fixes, as the bundled file does.
	 */
	static Map<String, Storm> parseCsv(String text) {
		String[] lines = text.split("\r?\n");
		if (lines.length < 3) {
			return Map.of();
		}
		Map<String, Integer> col = new HashMap<>();
		String[] header = lines[0].split(",", -1);
		for (int i = 0; i < header.length; i++) {
			col.put(header[i].strip(), i);
		}
		record Building(String name, int season, String basin, LocalDateTime start, List<double[]> track, int[] windAndCategory, LocalDateTime[] end) {
		}
		Map<String, Building> building = new LinkedHashMap<>();
		Set<String> synoptic = Set.of("00", "06", "12", "18");
		for (int n = 2; n < lines.length; n++) {
			String[] cells = lines[n].split(",", -1);
			if (cells.length < header.length || !isMainTrack(cells[col.get("TRACK_TYPE")])) {
				continue;
			}
			String time = cells[col.get("ISO_TIME")].strip();
			if (time.length() < 19 || !synoptic.contains(time.substring(11, 13)) || !time.endsWith(":00:00")) {
				continue;
			}
			LocalDateTime at = LocalDateTime.parse(time.substring(0, 16).replace(' ', 'T'));
			String sid = cells[col.get("SID")].strip();
			Building b = building.computeIfAbsent(sid, k -> {
				String name = cells[col.get("NAME")].strip();
				return new Building(name.isEmpty() || name.equals("NOT_NAMED") || name.equals("UNNAMED") ? null : name,
						number(cells[col.get("SEASON")], 0), cells[col.get("BASIN")].strip(), at, new ArrayList<>(),
						new int[] { 0, -5 }, new LocalDateTime[] { at });
			});
			b.end()[0] = at;
			b.windAndCategory()[0] = Math.max(b.windAndCategory()[0],
					Math.max(number(cells[col.get("USA_WIND")], 0), number(cells[col.get("WMO_WIND")], 0)));
			b.windAndCategory()[1] = Math.max(b.windAndCategory()[1], number(cells[col.get("USA_SSHS")], -5));
			double lon = Double.parseDouble(cells[col.get("LON")].strip());
			b.track().add(new double[] { lon > 180 ? lon - 360 : lon, Double.parseDouble(cells[col.get("LAT")].strip()) });
		}
		Map<String, Storm> storms = new LinkedHashMap<>();
		building.forEach((sid, b) -> storms.put(sid, new Storm(sid, b.name(), b.season(), b.basin(), b.start(), b.end()[0],
				b.windAndCategory()[0], b.windAndCategory()[1], List.copyOf(b.track()))));
		return storms;
	}

	/**
	 * A storm's own track: "main" once NOAA has finished it, "PROVISIONAL" or "US-PROVISIONAL" for recent
	 * storms still being worked on. Spurs ("..._spur") are alternative branches of a track and are left out.
	 */
	static boolean isMainTrack(String type) {
		String t = type.strip().toLowerCase(Locale.ROOT);
		return !t.isEmpty() && !t.contains("spur");
	}

	private static int number(String cell, int otherwise) {
		String v = cell.strip();
		if (v.isEmpty()) {
			return otherwise;
		}
		try {
			return (int) Math.round(Double.parseDouble(v));
		}
		catch (NumberFormatException e) {
			return otherwise;
		}
	}

	static Map<String, Storm> load() {
		try (InputStream in = StormsLayer.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java storms)");
			}
			Map<String, Storm> storms = new LinkedHashMap<>();
			for (JsonNode r : JsonMapper.builder().build().readTree(in).path("storms")) {
				List<double[]> track = new ArrayList<>();
				r.get(8).forEach(p -> track.add(new double[] { p.get(0).asDouble(), p.get(1).asDouble() }));
				storms.put(r.get(0).asString(), new Storm(r.get(0).asString(), r.get(1).isNull() ? null : r.get(1).asString(),
						r.get(2).asInt(), r.get(3).asString(), LocalDateTime.parse(r.get(4).asString()), LocalDateTime.parse(r.get(5).asString()),
						r.get(6).asInt(), r.get(7).asInt(), List.copyOf(track)));
			}
			return Map.copyOf(storms);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}
}
