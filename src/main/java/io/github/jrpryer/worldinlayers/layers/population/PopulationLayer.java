package io.github.jrpryer.worldinlayers.layers.population;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Population: how many people live in each country, every year from 1960, from the World Bank's World
 * Development Indicators (SP.POP.TOTL, CC BY 4.0), bundled as data/population.json by
 * {@code scripts/PrepareMapData.java population}.
 *
 * <p>Follows the full timeline. Before 1960 there are no figures; the present, the last 12 months and years
 * the World Bank hasn't published yet all show the newest year it has. Counts run from a few thousand to
 * over a billion, so the colour scale is logarithmic.
 */
@Component
public class PopulationLayer implements DataLayer {

	static final String DATA_FILE = "data/population.json";
	static final String SOURCE = "World Bank, World Development Indicators (CC BY 4.0)";
	static final int TOP_COUNTRIES = 10;
	private static final long MISSING = -1;

	/** One country's figures, a value per year from {@code firstYear} ({@link #MISSING} where there's none). */
	record Country(String name, long[] values) {
	}

	/** The bundled figures. */
	record Data(int firstYear, int lastYear, long[] world, Map<String, Country> countries) {

		long value(String iso, int year) {
			Country c = countries.get(iso);
			return c == null ? MISSING : at(c.values(), year);
		}

		long worldTotal(int year) {
			return at(world, year);
		}

		private long at(long[] values, int year) {
			int i = year - firstYear;
			return i >= 0 && i < values.length ? values[i] : MISSING;
		}
	}

	private final Data data;
	private final LayerDescriptor descriptor;

	public PopulationLayer() {
		this(load());
	}

	PopulationLayer(Data data) {
		this.data = data;
		this.descriptor = new LayerDescriptor("population", "Population",
				"How many people live in each country, every year from " + data.firstYear() + ". Move the timeline to watch it change; "
						+ "before " + data.firstYear() + " there are no figures.",
				"People & culture", LayerKind.REGION_SHADING, TimeSupport.FULL_TIMELINE, SOURCE, List.of());
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	/** The year whose figures a timeline position shows, or empty before the figures start. */
	Optional<Integer> yearFor(LayerQuery query) {
		int year = query.year() != null ? query.year().getValue()
				: query.month() != null ? query.month().getYear()
				: data.lastYear();
		if (year < data.firstYear()) {
			return Optional.empty();
		}
		return Optional.of(Math.min(year, data.lastYear())); // not published yet: the newest year there is
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Optional<Integer> chosen = yearFor(query);
		if (chosen.isEmpty()) {
			return FeatureCollection.of(List.of(), null,
					new Summary("World Bank population figures start in " + data.firstYear(), List.of()));
		}
		int year = chosen.get();
		List<Feature> features = new ArrayList<>();
		record Count(String iso, long people) {
		}
		List<Count> counts = new ArrayList<>();
		data.countries().forEach((iso, country) -> {
			long people = data.value(iso, year);
			if (people > 0) {
				Map<String, Object> props = new LinkedHashMap<>();
				props.put("value", people);
				props.put("label", "Population: " + compact(people) + " (" + year + ")");
				props.put("year", year);
				features.add(Feature.region(iso, props));
				counts.add(new Count(iso, people));
			}
		});
		long min = counts.stream().mapToLong(Count::people).min().orElse(1);
		long max = counts.stream().mapToLong(Count::people).max().orElse(1);

		List<Row> rows = new ArrayList<>();
		long world = data.worldTotal(year);
		if (world > 0) {
			rows.add(new Row("World", compact(world)));
		}
		counts.stream()
				.sorted(Comparator.comparingLong(Count::people).reversed())
				.limit(TOP_COUNTRIES)
				.forEach(c -> rows.add(new Row(data.countries().get(c.iso()).name(), compact(c.people()), null, c.iso())));
		Summary summary = new Summary("Most populous countries in " + year, rows);
		return FeatureCollection.of(features, Legend.log("People in " + year, "", min, max), summary);
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		Country country = data.countries().get(iso);
		long newest = data.value(iso, data.lastYear());
		if (country == null || newest <= 0) {
			return Optional.empty();
		}
		List<Row> rows = new ArrayList<>();
		Optional<Integer> chosen = yearFor(query);
		if (chosen.isPresent() && chosen.get() != data.lastYear()) {
			// looking at the past: that year first, then today for comparison
			long then = data.value(iso, chosen.get());
			if (then > 0) {
				rows.add(new Row("In " + chosen.get(), exact(then)));
			}
		}
		rows.add(new Row("In " + data.lastYear() + " (latest)", exact(newest)));
		long first = data.value(iso, data.firstYear());
		if (first > 0) {
			rows.add(new Row("In " + data.firstYear(), exact(first)));
			rows.add(new Row("Change since " + data.firstYear(), change(first, newest)));
		}
		long world = data.worldTotal(data.lastYear());
		if (world > 0) {
			rows.add(new Row("Share of the world", share(newest, world)));
		}
		return Optional.of(new CountrySection(descriptor.id(), "Population", rows, SOURCE));
	}

	/** 8.22 billion, 68.7 million, 613 thousand, 950 */
	static String compact(long n) {
		if (n >= 1_000_000_000L) {
			return String.format(Locale.ENGLISH, "%.2f billion", n / 1e9);
		}
		if (n >= 1_000_000L) {
			return String.format(Locale.ENGLISH, "%.1f million", n / 1e6);
		}
		if (n >= 1_000L) {
			return Math.round(n / 1e3) + " thousand";
		}
		return String.valueOf(n);
	}

	/** "68.7 million (68,720,337)" */
	static String exact(long n) {
		return n >= 1_000_000L ? compact(n) + " (" + String.format(Locale.ENGLISH, "%,d", n) + ")" : String.format(Locale.ENGLISH, "%,d", n);
	}

	/** "+45%", "−12%", "×3.4" (for growth of 100% or more, a multiple reads better) */
	static String change(long from, long to) {
		double ratio = (double) to / from;
		if (ratio >= 2) {
			return "×" + String.format(Locale.ENGLISH, "%.1f", ratio).replace(".0", "");
		}
		long percent = Math.round((ratio - 1) * 100);
		return (percent >= 0 ? "+" : "−") + Math.abs(percent) + "%";
	}

	/** "0.84%", "17.8%" */
	static String share(long part, long whole) {
		double percent = 100.0 * part / whole;
		return String.format(Locale.ENGLISH, percent < 1 ? "%.2f%%" : "%.1f%%", percent);
	}

	static Data load() {
		try (InputStream in = PopulationLayer.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java population)");
			}
			JsonNode root = JsonMapper.builder().build().readTree(in);
			int first = root.path("firstYear").asInt();
			int last = root.path("lastYear").asInt();
			Map<String, Country> countries = new LinkedHashMap<>();
			root.path("countries").properties().forEach(e ->
					countries.put(e.getKey(), new Country(e.getValue().path("name").asString(), values(e.getValue().path("values")))));
			return new Data(first, last, values(root.path("world")), Map.copyOf(countries));
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}

	private static long[] values(JsonNode array) {
		long[] values = new long[array.size()];
		for (int i = 0; i < values.length; i++) {
			JsonNode v = array.get(i);
			values[i] = v == null || v.isNull() ? MISSING : v.asLong();
		}
		return values;
	}
}
