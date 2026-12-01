package io.github.jrpryer.worldinlayers.layers.hazards;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Volcanic eruptions: every confirmed eruption since 1880 from the Smithsonian Global Volcanism Program's
 * Volcanoes of the World database (bundled as data/eruptions.json by
 * {@code scripts/PrepareMapData.java eruptions}; free for non-commercial use with credit).
 *
 * <p>A point per eruption going on during the timeline's year or month (or the last 12 months), sized by its
 * Volcanic Explosivity Index (VEI: 0 gentle lava flows, 4 Eyjafjallajökull 2010, 6 Pinatubo 1991). Eruptions
 * the database marks as continuing count as still going today.
 */
@Component
public class VolcanoesLayer implements DataLayer {

	static final String DATA_FILE = "data/eruptions.json";
	static final String SOURCE = "Smithsonian Global Volcanism Program (non-commercial use)";
	static final int TOP = 6;
	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);

	/** One eruption; {@code end} is the last day known (for a continuing eruption, the last report). */
	record Eruption(long volcano, String name, String country, List<String> isos, double lon, double lat, Integer vei,
			LocalDate start, LocalDate end, boolean continuing) {

		LocalDate lastDay(LocalDate today) {
			return continuing ? today : end;
		}
	}

	private final List<Eruption> eruptions;
	private final Clock clock;
	private final LayerDescriptor descriptor = new LayerDescriptor("volcanoes", "Volcanic eruptions",
			"Volcanoes erupting at the time the timeline shows, sized by how explosive the eruption was (Volcanic "
					+ "Explosivity Index: 0 gentle lava flows, 4 Eyjafjallajökull 2010, 6 Pinatubo 1991). Now means the last 12 months.",
			"Hazards", LayerKind.POINTS, TimeSupport.FULL_TIMELINE, SOURCE, List.of());

	@Autowired
	public VolcanoesLayer() {
		this(load(), Clock.systemUTC());
	}

	VolcanoesLayer(List<Eruption> eruptions, Clock clock) {
		this.eruptions = eruptions;
		this.clock = clock;
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	List<Eruption> during(Period period) {
		LocalDate today = LocalDate.now(clock);
		return eruptions.stream().filter(e -> period.overlaps(e.start(), e.lastDay(today))).toList();
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		LocalDate today = LocalDate.now(clock);
		Period period = Period.of(query, today);
		List<Eruption> found = during(period);
		List<Feature> features = new ArrayList<>();
		for (Eruption e : found) {
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", e.vei() == null ? 0 : e.vei());
			props.put("vei", e.vei());
			props.put("marker", "triangle"); // apart from earthquake circles, which share the points colour
			props.put("label", e.name() + " · " + when(e, today) + " · " + vei(e.vei()));
			props.put("url", "https://volcano.si.edu/volcano.cfm?vn=" + e.volcano());
			features.add(Feature.of("eruption-" + e.volcano() + "-" + e.start(), Geometry.point(e.lon(), e.lat()), props));
		}
		List<Row> rows = found.stream()
				.sorted(Comparator.comparing((Eruption e) -> e.vei() == null ? -1 : e.vei()).reversed())
				.limit(TOP)
				.map(e -> new Row(e.name() + (e.country().isEmpty() ? "" : " (" + e.country() + ")"), vei(e.vei()) + " · " + when(e, today)))
				.toList();
		String count = found.size() + (found.size() == 1 ? " eruption " : " eruptions ") + period.description();
		Summary summary = new Summary(found.isEmpty() ? "No eruptions recorded " + period.description() : count + "; the most explosive:", rows);
		return FeatureCollection.of(features, new Legend("Volcanic Explosivity Index (VEI)", "", 0, 6), summary);
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		LocalDate today = LocalDate.now(clock);
		Period period = Period.of(query, today);
		List<Row> rows = during(period).stream()
				.filter(e -> e.isos().contains(iso))
				.sorted(Comparator.comparing(Eruption::start).reversed())
				.limit(8)
				.map(e -> new Row(e.name(), vei(e.vei()) + " · " + when(e, today), "https://volcano.si.edu/volcano.cfm?vn=" + e.volcano()))
				.toList();
		return rows.isEmpty() ? Optional.empty()
				: Optional.of(new CountrySection(descriptor.id(), "Volcanic eruptions " + period.description(), rows, SOURCE));
	}

	/** "Apr 1991", "Apr–Sep 1991", "2021–2023", "since Jan 2026 (continuing)" */
	static String when(Eruption e, LocalDate today) {
		String start = MONTH.format(e.start());
		if (e.continuing()) {
			return "erupting since " + start;
		}
		if (e.end().equals(e.start()) || MONTH.format(e.end()).equals(start)) {
			return start;
		}
		if (e.end().getYear() == e.start().getYear()) {
			return e.start().format(DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)) + "–" + MONTH.format(e.end());
		}
		return start + " – " + MONTH.format(e.end());
	}

	static String vei(Integer vei) {
		return vei == null ? "VEI unknown" : "VEI " + vei;
	}

	static List<Eruption> load() {
		try (InputStream in = VolcanoesLayer.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java eruptions)");
			}
			List<Eruption> list = new ArrayList<>();
			for (JsonNode r : JsonMapper.builder().build().readTree(in).path("eruptions")) {
				List<String> isos = new ArrayList<>();
				r.get(3).forEach(i -> isos.add(i.asString()));
				list.add(new Eruption(r.get(0).asLong(), r.get(1).asString(), r.get(2).asString(), List.copyOf(isos),
						r.get(4).asDouble(), r.get(5).asDouble(), r.get(6).isNull() ? null : r.get(6).asInt(),
						LocalDate.parse(r.get(7).asString()), LocalDate.parse(r.get(8).asString()), r.get(9).asBoolean()));
			}
			return List.copyOf(list);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}
}
