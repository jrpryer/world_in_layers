package io.github.jrpryer.worldinlayers.layers.hazards;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Geometry;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Active fires: fire and hot-spot detections from NASA's MODIS satellites over the last 7 days, from FIRMS
 * (Fire Information for Resource Management System), which publishes them as an open file (no key).
 *
 * <p>A week holds tens of thousands of detections, far too many to draw one by one, so they're grouped into
 * 1° squares (about 100 km): a point per square, sized by how many detections it had. Present day only:
 * NASA's archive needs an account, so past years aren't shown yet.
 */
@Component
public class WildfiresLayer implements DataLayer {

	static final URI WEEK = URI.create("https://firms.modaps.eosdis.nasa.gov/data/active_fire/modis-c6.1/csv/MODIS_C6_1_Global_7d.csv");
	static final Duration REFRESH = Duration.ofHours(3);
	static final String SOURCE = "NASA FIRMS (MODIS)";
	/** Detections below this confidence (0-100) are left out: they are often sun glint or hot ground, not fire. */
	static final int MIN_CONFIDENCE = 50;
	static final double CELL_DEGREES = 1.0;
	static final int TOP = 6;

	/** One 1° square: how many detections, where they centre, their combined fire power and the latest one. */
	record Cell(double lon, double lat, int detections, double powerMw, Instant latest) {
	}

	private final HttpFetcher fetcher;
	private final Clock clock;
	private final boolean offline;
	private List<Cell> cells;
	private Instant fetchedAt = Instant.EPOCH;
	private final LayerDescriptor descriptor = new LayerDescriptor("wildfires", "Active fires",
			"Fires detected by NASA's MODIS satellites in the last 7 days, grouped into squares about 100 km across; bigger "
					+ "circles had more detections. Present day only: past years need NASA's archive, which isn't connected yet.",
			"Hazards", LayerKind.POINTS, TimeSupport.PRESENT_ONLY, SOURCE, List.of());

	/** @param offline never contact FIRMS ({@code hazards.offline=true}, as the tests do) */
	@Autowired
	public WildfiresLayer(@Value("${hazards.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofMinutes(1)), Clock.systemUTC(), offline);
	}

	WildfiresLayer(HttpFetcher fetcher, Clock clock, boolean offline) {
		this.fetcher = fetcher;
		this.clock = clock;
		this.offline = offline;
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	/** Fetch again on the next request (the Update button). */
	public synchronized void expire() {
		fetchedAt = Instant.EPOCH;
	}

	synchronized List<Cell> cells() {
		if (offline) {
			throw new LayerUnavailableException("Fire data is switched off (hazards.offline=true)", null);
		}
		Instant now = clock.instant();
		if (cells == null || fetchedAt.plus(REFRESH).isBefore(now)) {
			try {
				cells = group(new String(fetcher.get(WEEK), StandardCharsets.UTF_8));
				fetchedAt = now;
			}
			catch (IOException e) {
				if (cells == null) {
					throw new LayerUnavailableException("NASA FIRMS didn't respond: " + e.getMessage(), e);
				}
				fetchedAt = now; // keep showing the last good week; try again after the next interval
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new LayerUnavailableException("Interrupted while contacting NASA FIRMS", e);
			}
		}
		return cells;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		List<Cell> all = cells();
		List<Feature> features = new ArrayList<>();
		int total = 0;
		for (Cell c : all) {
			total += c.detections();
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", c.detections());
			props.put("marker", "square"); // a square for each square of ground the detections were grouped into
			props.put("label", c.detections() + (c.detections() == 1 ? " fire detection" : " fire detections") + " in the last 7 days near "
					+ place(c.lon(), c.lat()));
			props.put("time", c.latest().toString());
			props.put("url", String.format(Locale.ROOT, "https://firms.modaps.eosdis.nasa.gov/map/#d:7days;@%.2f,%.2f,8.0z", c.lon(), c.lat()));
			features.add(Feature.of(String.format(Locale.ROOT, "fire-%.0f-%.0f", Math.floor(c.lon()), Math.floor(c.lat())),
					Geometry.point(c.lon(), c.lat()), props));
		}
		// a few squares have thousands of detections; the scale tops out at the 95th percentile so the rest stay visible
		int[] counts = all.stream().mapToInt(Cell::detections).sorted().toArray();
		int top = counts.length == 0 ? 1 : Math.max(10, counts[(int) Math.floor(counts.length * 0.95)]);
		List<Row> rows = all.stream()
				.sorted(Comparator.comparingInt(Cell::detections).reversed())
				.limit(TOP)
				.map(c -> new Row("Near " + place(c.lon(), c.lat()), c.detections() + " detections"))
				.toList();
		Summary summary = new Summary(String.format(Locale.ENGLISH, "%,d detections in the last 7 days; the busiest squares:", total), rows);
		return FeatureCollection.of(features, new Legend("Fire detections in a square, last 7 days", "", 1, top), summary);
	}

	/** "34.5°N, 118.2°W" */
	static String place(double lon, double lat) {
		return String.format(Locale.ENGLISH, "%.1f°%s, %.1f°%s", Math.abs(lat), lat >= 0 ? "N" : "S", Math.abs(lon), lon >= 0 ? "E" : "W");
	}

	/**
	 * Reads a FIRMS MODIS CSV (latitude, longitude, ..., acq_date, acq_time, ..., confidence, ..., frp, ...) and
	 * groups confident detections into squares; each point sits at the average position of its detections.
	 */
	static List<Cell> group(String csv) {
		String[] lines = csv.split("\r?\n");
		if (lines.length < 2) {
			return List.of();
		}
		Map<String, Integer> col = new HashMap<>();
		String[] header = lines[0].split(",", -1);
		for (int i = 0; i < header.length; i++) {
			col.put(header[i].strip(), i);
		}
		record Sum(double[] lonLatPower, int[] count, Instant[] latest) {
		}
		Map<Long, Sum> squares = new HashMap<>();
		for (int n = 1; n < lines.length; n++) {
			String[] c = lines[n].split(",", -1);
			if (c.length < header.length) {
				continue;
			}
			try {
				if (Integer.parseInt(c[col.get("confidence")].strip()) < MIN_CONFIDENCE) {
					continue;
				}
				double lat = Double.parseDouble(c[col.get("latitude")]);
				double lon = Double.parseDouble(c[col.get("longitude")]);
				double power = Double.parseDouble(c[col.get("frp")]);
				String hhmm = String.format("%04d", Integer.parseInt(c[col.get("acq_time")].strip()));
				Instant at = LocalDate.parse(c[col.get("acq_date")].strip())
						.atTime(LocalTime.of(Integer.parseInt(hhmm.substring(0, 2)), Integer.parseInt(hhmm.substring(2))))
						.toInstant(ZoneOffset.UTC);
				long key = (long) Math.floor((lat + 90) / CELL_DEGREES) * 1000 + (long) Math.floor((lon + 180) / CELL_DEGREES);
				Sum s = squares.computeIfAbsent(key, k -> new Sum(new double[3], new int[1], new Instant[] { at }));
				s.lonLatPower()[0] += lon;
				s.lonLatPower()[1] += lat;
				s.lonLatPower()[2] += power;
				s.count()[0]++;
				if (at.isAfter(s.latest()[0])) {
					s.latest()[0] = at;
				}
			}
			catch (RuntimeException e) {
				// a malformed row: skip it
			}
		}
		List<Cell> cells = new ArrayList<>();
		for (Sum s : squares.values()) {
			int n = s.count()[0];
			cells.add(new Cell(round(s.lonLatPower()[0] / n), round(s.lonLatPower()[1] / n), n, Math.round(s.lonLatPower()[2]), s.latest()[0]));
		}
		return List.copyOf(cells);
	}

	private static double round(double v) {
		return Math.round(v * 100) / 100.0;
	}
}
