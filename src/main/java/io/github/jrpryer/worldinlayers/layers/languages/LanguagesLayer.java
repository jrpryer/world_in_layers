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
	static final String SOURCE = "Unicode CLDR";

	record Spoken(String code, double percent, String status) {
	}

	record Territory(String iso, long population, List<Spoken> languages) {
	}

	private final Map<String, String> names;
	private final Map<String, Territory> territories;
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

		territories = new LinkedHashMap<>();
		Map<String, Long> speakers = new HashMap<>();
		((Map<String, Object>) root.get("territories")).forEach((iso, value) -> {
			Map<String, Object> t = (Map<String, Object>) value;
			long population = ((Number) t.get("population")).longValue();
			List<Spoken> spoken = new ArrayList<>();
			for (Object item : (List<Object>) t.get("languages")) {
				Map<String, Object> l = (Map<String, Object>) item;
				String code = l.get("code").toString();
				double percent = ((Number) l.get("percent")).doubleValue();
				spoken.add(new Spoken(code, percent, l.get("status") == null ? null : l.get("status").toString()));
				speakers.merge(code, Math.round(population * percent / 100), Long::sum);
			}
			territories.put(iso, new Territory(iso, population, List.copyOf(spoken)));
		});

		Collator collator = Collator.getInstance(Locale.ENGLISH);
		List<LayerOption.Choice> choices = speakers.entrySet().stream()
				.filter(e -> e.getValue() >= MIN_SPEAKERS_FOR_CHOICE)
				.map(e -> new LayerOption.Choice(e.getKey(), name(e.getKey())))
				.sorted(Comparator.comparing(LayerOption.Choice::label, collator))
				.toList();

		descriptor = new LayerDescriptor("languages", "Languages",
				"Share of each country's population that speaks the chosen language today. "
						+ "Shading where a language is not official shows it spreading beyond its home borders.",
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
		for (Territory t : territories.values()) {
			for (Spoken s : t.languages()) {
				if (s.code().equals(language)) {
					Map<String, Object> props = new LinkedHashMap<>();
					props.put("value", s.percent());
					props.put("label", languageName + ": " + percent(s.percent()) + " of population" + statusSuffix(s.status()));
					props.put("status", s.status());
					features.add(Feature.region(t.iso(), props));
				}
			}
		}
		return FeatureCollection.of(features, new Legend("Share of population that speaks " + languageName, "%", 0, 100));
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
				.map(s -> new Row(name(s.code()), percent(s.percent()) + statusSuffix(s.status())))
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
