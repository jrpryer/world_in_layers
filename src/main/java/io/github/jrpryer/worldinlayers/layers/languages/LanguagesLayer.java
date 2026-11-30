package io.github.jrpryer.worldinlayers.layers.languages;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Where a language is spoken today (decision D3): pick a language, and every country is shaded by the
 * share of its population that speaks it. Countries where it is spoken but not official show how a
 * language reaches beyond its "home" borders. Present day only; the timeline is disabled for this layer.
 *
 * <p>Data: Unicode CLDR territory info, prepared by {@code scripts/PrepareMapData.java}.
 */
@Component
public class LanguagesLayer implements DataLayer {

	static final String DATA_FILE = "data/territory-languages.yml";
	static final String DEFAULT_LANGUAGE = "en";
	/** Languages with fewer speakers than this are left out of the drop-down to keep it usable. */
	static final long MIN_SPEAKERS_FOR_CHOICE = 1_000_000;
	/** Languages with at least this many speakers are listed first in the drop-down, biggest first. */
	static final long MAJOR_LANGUAGE_SPEAKERS = 100_000_000;
	static final String MAJOR_GROUP = "Over 100 million speakers";
	static final String OTHER_GROUP = "Other languages (A–Z)";
	static final int TOP_COUNTRIES = 6;
	static final String SOURCE = "Unicode CLDR";

	record Spoken(String code, double percent, String status) {
	}

	record Territory(String iso, long population, List<Spoken> languages) {
	}

	/** Worldwide totals for one language, summed from CLDR's per-country shares. */
	record Totals(long speakers, int territories, int official) {
	}

	private final Map<String, String> names;
	private final Map<String, String> territoryNames = new HashMap<>();
	private final Map<String, Territory> territories;
	private final Map<String, Totals> totals = new HashMap<>();
	private final LayerDescriptor descriptor;

	public LanguagesLayer() {
		this(LanguagesLayer.class.getClassLoader().getResourceAsStream(DATA_FILE));
	}

	@SuppressWarnings("unchecked")
	LanguagesLayer(InputStream data) {
		if (data == null) {
			throw new IllegalStateException(DATA_FILE + " is missing; run: java scripts/PrepareMapData.java languages");
		}
		Map<String, Object> root;
		try (data) {
			root = new Yaml(new SafeConstructor(new LoaderOptions())).load(data);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		names = new HashMap<>();
		((Map<String, Object>) root.get("languages")).forEach((code, name) -> names.put(code, name.toString()));

		Object namesNode = root.get("territoryNames");
		if (namesNode instanceof Map<?, ?> map) {
			map.forEach((iso, name) -> territoryNames.put(iso.toString(), name.toString()));
		}

		territories = new LinkedHashMap<>();
		((Map<String, Object>) root.get("territories")).forEach((iso, value) -> {
			Map<String, Object> t = (Map<String, Object>) value;
			long population = ((Number) t.get("population")).longValue();
			List<Spoken> spoken = new ArrayList<>();
			for (Object item : (List<Object>) t.get("languages")) {
				Map<String, Object> l = (Map<String, Object>) item;
				String code = l.get("code").toString();
				double percent = ((Number) l.get("percent")).doubleValue();
				String status = l.get("status") == null ? null : l.get("status").toString();
				spoken.add(new Spoken(code, percent, status));
				Totals before = totals.getOrDefault(code, new Totals(0, 0, 0));
				totals.put(code, new Totals(before.speakers() + Math.round(population * percent / 100),
						before.territories() + 1, before.official() + (isOfficial(status) ? 1 : 0)));
			}
			territories.put(iso, new Territory(iso, population, List.copyOf(spoken)));
		});

		// Drop-down: the world's biggest languages first (most speakers first), then everything else A-Z.
		Collator collator = Collator.getInstance(Locale.ENGLISH);
		List<LayerOption.Choice> major = totals.entrySet().stream()
				.filter(e -> e.getValue().speakers() >= MAJOR_LANGUAGE_SPEAKERS)
				.sorted(Map.Entry.<String, Totals>comparingByValue(Comparator.comparingLong(Totals::speakers)).reversed())
				.map(e -> new LayerOption.Choice(e.getKey(), name(e.getKey()) + " · " + compact(e.getValue().speakers()), MAJOR_GROUP))
				.toList();
		List<LayerOption.Choice> others = totals.entrySet().stream()
				.filter(e -> e.getValue().speakers() >= MIN_SPEAKERS_FOR_CHOICE && e.getValue().speakers() < MAJOR_LANGUAGE_SPEAKERS)
				.map(e -> new LayerOption.Choice(e.getKey(), name(e.getKey()) + " · " + compact(e.getValue().speakers()), OTHER_GROUP))
				.sorted(Comparator.comparing(LayerOption.Choice::label, collator))
				.toList();
		List<LayerOption.Choice> choices = new ArrayList<>(major);
		choices.addAll(others);

		descriptor = new LayerDescriptor("languages", "Languages",
				"Share of each country's population that speaks the chosen language today, with the language's estimated "
						+ "speakers worldwide. Shading where a language is not official shows it spreading beyond its home borders.",
				"People & culture", LayerKind.REGION_SHADING, TimeSupport.PRESENT_ONLY, SOURCE,
				List.of(new LayerOption("language", "Language", DEFAULT_LANGUAGE, choices)));
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		String language = query.option("language");
		String languageName = name(language);
		List<Feature> features = new ArrayList<>();
		record Where(String iso, long speakers, double percent, String status) {
		}
		List<Where> where = new ArrayList<>();
		for (Territory t : query.isHidden(language) ? List.<Territory>of() : territories.values()) {
			for (Spoken s : t.languages()) {
				if (s.code().equals(language)) {
					long speakers = Math.round(t.population() * s.percent() / 100);
					Map<String, Object> props = new LinkedHashMap<>();
					props.put("value", s.percent());
					props.put("label", languageName + ": " + percent(s.percent()) + " of population (≈ " + compact(speakers)
							+ " people)" + statusSuffix(s.status()));
					props.put("status", s.status());
					props.put("speakers", speakers);
					features.add(Feature.region(t.iso(), props));
					where.add(new Where(t.iso(), speakers, s.percent(), s.status()));
				}
			}
		}

		// What the layer panel shows about the chosen language
		Totals total = totals.getOrDefault(language, new Totals(0, 0, 0));
		List<Row> rows = new ArrayList<>();
		rows.add(new Row("Speakers worldwide", "≈ " + compact(total.speakers())));
		rows.add(new Row("Spoken in", total.territories() + (total.territories() == 1 ? " country or territory" : " countries and territories")));
		rows.add(new Row("Official in", String.valueOf(total.official())));
		where.stream()
				.sorted(Comparator.comparingLong(Where::speakers).reversed())
				.limit(TOP_COUNTRIES)
				.forEach(w -> rows.add(new Row(territoryName(w.iso()), "≈ " + compact(w.speakers()) + " · " + percent(w.percent()), null, w.iso())));
		Summary summary = new Summary(languageName + " worldwide (first and second language, CLDR estimate)", rows);

		return FeatureCollection.of(features, new Legend("Share of population that speaks " + languageName, "%", 0, 100), summary);
	}

	String territoryName(String iso) {
		return territoryNames.getOrDefault(iso, iso);
	}

	static boolean isOfficial(String status) {
		return status != null && (status.equals("official") || status.equals("de_facto_official"));
	}

	/** 1.4 billion, 490 million, 750 thousand, 900 */
	static String compact(long n) {
		if (n >= 1_000_000_000L) {
			return String.format(Locale.ENGLISH, "%.1f billion", n / 1e9).replace(".0 ", " ");
		}
		if (n >= 1_000_000L) {
			return (n >= 10_000_000L ? String.valueOf(Math.round(n / 1e6)) : String.format(Locale.ENGLISH, "%.1f", n / 1e6).replace(".0", "")) + " million";
		}
		if (n >= 1_000L) {
			return Math.round(n / 1e3) + " thousand";
		}
		return String.valueOf(n);
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		Territory t = territories.get(iso);
		if (t == null || t.languages().isEmpty()) {
			return Optional.empty();
		}
		List<Row> rows = t.languages().stream()
				.sorted(Comparator.comparingDouble(Spoken::percent).reversed())
				.filter(s -> s.percent() >= 1 || s.status() != null)
				.limit(8)
				.map(s -> new Row(name(s.code()), percent(s.percent()) + statusSuffix(s.status()), null, s.code()))
				.toList();
		return Optional.of(new CountrySection(descriptor.id(), "Languages spoken", rows, SOURCE));
	}

	String name(String code) {
		return names.getOrDefault(code, code);
	}

	static String percent(double p) {
		if (p < 1) {
			return "<1%";
		}
		return (p >= 10 ? String.valueOf(Math.round(p)) : String.format(Locale.ROOT, "%.1f", p).replace(".0", "")) + "%";
	}

	static String statusSuffix(String status) {
		if (status == null) {
			return "";
		}
		return switch (status) {
			case "official" -> " · official";
			case "de_facto_official" -> " · de facto official";
			case "official_regional" -> " · official in some regions";
			case "official_minority" -> " · official minority language";
			default -> "";
		};
	}
}
