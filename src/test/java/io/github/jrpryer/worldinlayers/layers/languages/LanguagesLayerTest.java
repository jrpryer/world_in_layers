package io.github.jrpryer.worldinlayers.layers.languages;

import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs against the real CLDR data file in src/main/resources/data. */
class LanguagesLayerTest {

	private static final LanguagesLayer LAYER = new LanguagesLayer();

	private static LayerQuery language(String code) {
		return new LayerQuery(null, null, Map.of("language", code));
	}

	@Test
	void listsLanguagesOver100MillionFirstBiggestFirstThenTheRestAlphabetically() {
		LayerOption option = LAYER.descriptor().options().get(0);
		assertThat(option.defaultValue()).isEqualTo("en");
		assertThat(option.choices().size()).isBetween(80, 400);

		List<LayerOption.Choice> major = option.choices().stream().filter(c -> LanguagesLayer.MAJOR_GROUP.equals(c.group())).toList();
		List<LayerOption.Choice> others = option.choices().stream().filter(c -> LanguagesLayer.OTHER_GROUP.equals(c.group())).toList();
		assertThat(major.size() + others.size()).isEqualTo(option.choices().size());
		assertThat(option.choices().subList(0, major.size())).isEqualTo(major); // the big ones come first
		assertThat(major).extracting(LayerOption.Choice::value).contains("en", "zh", "es", "hi", "ar", "sw").doesNotContain("no", "nl");
		assertThat(major.get(0).value()).isEqualTo("en");
		assertThat(major.get(0).label()).startsWith("English · ").contains("billion");
		assertThat(others).extracting(LayerOption.Choice::value).contains("no", "nl");
		List<String> otherNames = others.stream().map(c -> c.label().substring(0, c.label().indexOf(" · "))).toList();
		assertThat(otherNames).isSortedAccordingTo(java.text.Collator.getInstance(java.util.Locale.ENGLISH));
	}

	@Test
	void summarisesTheChosenLanguageWorldwide() {
		FeatureCollection spanish = LAYER.features(language("es"));
		assertThat(spanish.summary().title()).startsWith("Spanish worldwide");
		assertThat(spanish.summary().rows().get(0).label()).isEqualTo("Speakers worldwide");
		assertThat(spanish.summary().rows().get(0).value()).startsWith("≈ ").endsWith(" million");
		assertThat(spanish.summary().rows()).extracting(r -> r.label()).contains("Mexico", "United States");
		assertThat(LanguagesLayer.compact(1_450_000_000L)).isEqualTo("1.5 billion");
		assertThat(LanguagesLayer.compact(493_000_000L)).isEqualTo("493 million");
		assertThat(LanguagesLayer.compact(2_300_000L)).isEqualTo("2.3 million");
	}

	@Test
	void shadesEveryCountryWhereTheLanguageIsSpoken() {
		FeatureCollection spanish = LAYER.features(language("es"));
		assertThat(spanish.features()).anySatisfy(f -> {
			assertThat(f.properties()).containsEntry("region", "MX");
			assertThat((Double) f.properties().get("value")).isGreaterThan(50);
			assertThat(f.properties().get("label").toString()).startsWith("Spanish: ");
		});
		// Spoken well beyond Spain and Latin America, e.g. in the United States
		assertThat(spanish.features()).extracting(f -> f.properties().get("region")).contains("US", "ES", "AR");
		assertThat(spanish.legend().unit()).isEqualTo("%");
	}

	@Test
	void describesACountrysLanguagesForThePanel() {
		assertThat(LAYER.countrySection("MX", language("en"))).hasValueSatisfying(section -> {
			assertThat(section.title()).isEqualTo("Languages spoken");
			assertThat(section.rows().get(0).label()).isEqualTo("Spanish");
			assertThat(section.rows().get(0).value()).contains("official");
		});
		assertThat(LAYER.countrySection("ZZ", language("en"))).isEmpty();
	}

	@Test
	void formatsPercentages() {
		assertThat(LanguagesLayer.percent(83.0)).isEqualTo("83%");
		assertThat(LanguagesLayer.percent(2.9)).isEqualTo("2.9%");
		assertThat(LanguagesLayer.percent(3.0)).isEqualTo("3%");
		assertThat(LanguagesLayer.percent(0.39)).isEqualTo("<1%");
	}
}
