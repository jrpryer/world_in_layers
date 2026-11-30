package io.github.jrpryer.worldinlayers.layers.languages;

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
	void offersMajorLanguagesWithEnglishAsDefault() {
		LayerOption option = LAYER.descriptor().options().get(0);
		assertThat(option.defaultValue()).isEqualTo("en");
		assertThat(option.choices()).extracting(LayerOption.Choice::label)
				.contains("English", "Spanish", "Swahili", "Norwegian", "Chinese");
		assertThat(option.choices().size()).isBetween(80, 400);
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
