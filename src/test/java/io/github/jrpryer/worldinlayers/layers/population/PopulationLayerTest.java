package io.github.jrpryer.worldinlayers.layers.population;

import java.time.Year;
import java.time.YearMonth;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.layers.population.PopulationLayer.Country;
import io.github.jrpryer.worldinlayers.layers.population.PopulationLayer.Data;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PopulationLayerTest {

	/** Two countries, 1960-1963; Bigland has no 1961 figure. */
	private static final Data DATA = new Data(1960, 1963,
			new long[] { 3_000_000_000L, 3_070_000_000L, 3_140_000_000L, 3_220_000_000L },
			Map.of("AA", new Country("Bigland", new long[] { 50_000_000, -1, 52_000_000, 120_000_000 }),
					"BB", new Country("Smallia", new long[] { 600_000, 610_000, 620_000, 630_000 })));

	private final PopulationLayer layer = new PopulationLayer(DATA);

	private static LayerQuery year(int y) {
		return new LayerQuery(null, Year.of(y), Map.of());
	}

	@Test
	void followsTheWholeTimelineAsCountryShading() {
		assertThat(layer.descriptor().time()).isEqualTo(TimeSupport.FULL_TIMELINE);
		assertThat(layer.descriptor().group()).isEqualTo("People & culture");
	}

	@Test
	void shadesEachCountryByItsPopulationThatYearOnALogScale() {
		FeatureCollection fc = layer.features(year(1962));
		assertThat(fc.features()).extracting(f -> f.properties().get("region")).containsExactlyInAnyOrder("AA", "BB");
		assertThat(fc.features()).filteredOn(f -> f.properties().get("region").equals("AA")).singleElement()
				.satisfies(f -> assertThat(f.properties()).containsEntry("value", 52_000_000L)
						.containsEntry("label", "Population: 52.0 million (1962)"));
		assertThat(fc.legend().scale()).isEqualTo("log");
		assertThat(fc.legend().min()).isEqualTo(620_000);
		assertThat(fc.summary().title()).isEqualTo("Most populous countries in 1962");
		assertThat(fc.summary().rows()).extracting(r -> r.label()).containsExactly("World", "Bigland", "Smallia");
	}

	@Test
	void aCountryWithoutAFigureForTheYearIsLeftUnshaded() {
		assertThat(layer.features(year(1961)).features()).extracting(f -> f.properties().get("region")).containsExactly("BB");
	}

	@Test
	void beforeTheFiguresStartThereIsNothingToShade() {
		FeatureCollection fc = layer.features(year(1950));
		assertThat(fc.features()).isEmpty();
		assertThat(fc.summary().title()).isEqualTo("World Bank population figures start in 1960");
	}

	@Test
	void thePresentRecentMonthsAndUnpublishedYearsShowTheNewestFigures() {
		assertThat(layer.yearFor(LayerQuery.present())).contains(1963);
		assertThat(layer.yearFor(new LayerQuery(YearMonth.of(1963, 5), null, Map.of()))).contains(1963);
		assertThat(layer.yearFor(year(2020))).contains(1963);
	}

	@Test
	void theCountryCardComparesThenNowAndTheWorld() {
		assertThat(layer.countrySection("AA", year(1962))).hasValueSatisfying(s -> {
			assertThat(s.title()).isEqualTo("Population");
			assertThat(s.rows()).extracting(r -> r.label() + ": " + r.value()).containsExactly(
					"In 1962: 52.0 million (52,000,000)",
					"In 1963 (latest): 120.0 million (120,000,000)",
					"In 1960: 50.0 million (50,000,000)",
					"Change since 1960: ×2.4",
					"Share of the world: 3.7%");
		});
		assertThat(layer.countrySection("ZZ", LayerQuery.present())).isEmpty();
	}

	@Test
	void numbersReadNaturally() {
		assertThat(PopulationLayer.compact(8_215_424_893L)).isEqualTo("8.22 billion");
		assertThat(PopulationLayer.compact(613_000)).isEqualTo("613 thousand");
		assertThat(PopulationLayer.change(100, 145)).isEqualTo("+45%");
		assertThat(PopulationLayer.change(100, 88)).isEqualTo("−12%");
		assertThat(PopulationLayer.share(630_000, 3_220_000_000L)).isEqualTo("0.02%");
	}

	@Test
	void theBundledFiguresRunFrom1960AndIncludeTheWorld() {
		PopulationLayer real = new PopulationLayer();
		assertThat(real.yearFor(year(1960))).contains(1960);
		FeatureCollection fc = real.features(year(1960));
		assertThat(fc.features()).hasSizeGreaterThan(180);
		assertThat(fc.summary().rows().getFirst().label()).isEqualTo("World");
		assertThat(real.countrySection("FR", LayerQuery.present())).isPresent();
	}
}
