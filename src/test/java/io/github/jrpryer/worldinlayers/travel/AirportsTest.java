package io.github.jrpryer.worldinlayers.travel;

import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.layers.travel.AirportsLayer;
import io.github.jrpryer.worldinlayers.travel.Airports.Airport;
import io.github.jrpryer.worldinlayers.travel.Airports.Runway;
import io.github.jrpryer.worldinlayers.travel.Airports.Size;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AirportsTest {

	private static Airport airport(String icao, String iata, Size size, String iso, int runwayFt) {
		return new Airport(icao, iata, iata + " Airport", size, 0, 0, 10, iso, iso + "-X", iata + " City", null,
				List.of(new Runway("09/27", runwayFt, "asphalt")));
	}

	private final Airports airports = new Airports(List.of(
			airport("KJFK", "JFK", Size.LARGE, "US", 14511),
			airport("KDEN", "DEN", Size.LARGE, "US", 16000),
			airport("KASE", "ASE", Size.MEDIUM, "US", 8006),
			airport("PAKT", "KTN", Size.SMALL, "US", 7500),
			airport("EGLL", "LHR", Size.LARGE, "GB", 12799)));

	private final AirportsLayer layer = new AirportsLayer(airports);

	private static LayerQuery show(String which) {
		return new LayerQuery(null, null, Map.of("show", which));
	}

	@Test
	void findsAnAirportByEitherCodeInAnyCase() {
		assertThat(airports.find("jfk")).map(Airport::icao).contains("KJFK");
		assertThat(airports.find("KJFK")).map(Airport::iata).contains("JFK");
		assertThat(airports.find(" egll ")).map(Airport::iata).contains("LHR");
		assertThat(airports.find("XXX")).isEmpty();
		assertThat(airports.find(null)).isEmpty();
	}

	@Test
	void theBundledFileLoads() {
		Airports bundled = new Airports();
		assertThat(bundled.all()).hasSizeGreaterThan(3000);
		Airport jfk = bundled.find("JFK").orElseThrow();
		assertThat(jfk.size()).isEqualTo(Size.LARGE);
		assertThat(jfk.iso()).isEqualTo("US");
		assertThat(jfk.runways()).isNotEmpty();
	}

	@Test
	void largeAirportsByDefaultAndMoreOnRequest() {
		assertThat(layer.descriptor().kind()).isEqualTo(LayerKind.POINTS);
		assertThat(layer.descriptor().time()).isEqualTo(TimeSupport.PRESENT_ONLY);
		assertThat(layer.descriptor().group()).isEqualTo("Travel");
		assertThat(layer.features(LayerQuery.present()).features()).hasSize(3);
		assertThat(layer.features(show("medium")).features()).hasSize(4);
		FeatureCollection all = layer.features(show("all"));
		assertThat(all.features()).hasSize(5);
		assertThat(all.legend().categories()).extracting(FeatureCollection.Category::label).containsExactly("Small", "Medium", "Large");
		Map<String, Object> jfk = all.features().get(0).properties();
		assertThat(jfk).containsEntry("marker", "diamond").containsEntry("airport", "KJFK").containsEntry("value", 3);
		assertThat(jfk.get("label")).isEqualTo("JFK · JFK Airport · JFK City");
	}

	@Test
	void theCountryCardListsTheBiggestAirportsFirst() {
		CountrySection us = layer.countrySection("US", LayerQuery.present()).orElseThrow();
		assertThat(us.title()).isEqualTo("Airports");
		assertThat(us.rows().get(0).value()).isEqualTo("4 (2 large)");
		assertThat(us.rows().subList(1, us.rows().size())).extracting(r -> r.id()).containsExactly("KDEN", "KJFK", "KASE", "PAKT");
		assertThat(layer.countrySection("FR", LayerQuery.present())).isEmpty();
	}
}
