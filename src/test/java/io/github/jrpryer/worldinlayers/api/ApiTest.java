package io.github.jrpryer.worldinlayers.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Starts the whole app (real layers plus one stand-in layer) and calls the API like the browser would.
 * Nothing here requests earthquake data, so the tests never contact USGS.
 */
@SpringBootTest
@ActiveProfiles("test")
class ApiTest {

	/** A stand-in layer with one option, proving a layer plugs in by just being a bean. */
	@TestConfiguration
	static class StandInLayer {
		@Bean
		DataLayer standInLayer() {
			return new DataLayer() {
				@Override
				public LayerDescriptor descriptor() {
					return new LayerDescriptor("test-layer", "Test layer", "Stand-in layer for tests.",
							"Testing", LayerKind.REGION_SHADING, TimeSupport.PRESENT_ONLY, "Test data",
							List.of(new LayerOption("variant", "Variant", "a",
									List.of(new LayerOption.Choice("a", "A"), new LayerOption.Choice("b", "B")))));
				}

				@Override
				public FeatureCollection features(LayerQuery query) {
					return FeatureCollection.of(List.of(Feature.region("FR", Map.of("value", 0.98, "variant", query.option("variant")))));
				}

				@Override
				public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
					return Optional.of(new CountrySection("test-layer", "Test section",
							List.of(new Row("Variant", query.option("variant"))), "Test data"));
				}
			};
		}
	}

	@Autowired
	private WebApplicationContext context;

	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.webAppContextSetup(context).build();
	}

	// ---------------------------------------------------------------- the Update button

	@Test
	void updateButtonHasASiteWideCooldown() throws Exception {
		// news collection and exchange rates are switched off in tests, so this never touches the internet
		mvc.perform(post("/api/refresh"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.nextUpdateAt").exists());
		mvc.perform(post("/api/refresh"))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("next update is available in")))
				.andExpect(jsonPath("$.nextUpdateAt").exists());
		mvc.perform(get("/api/status"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.nextUpdateAt").exists())
				.andExpect(jsonPath("$.cooldownMinutes").value(15));
	}

	// ---------------------------------------------------------------- admin tools are absent

	@Test
	void flagsAreOnlyServedForWikidataIdsAndNeverFetchedInTests() throws Exception {
		// France is on the flag list, but tests run with flags.offline=true, so nothing is fetched
		mvc.perform(get("/api/flags/Q142")).andExpect(status().isNotFound());
		mvc.perform(get("/api/flags/not-an-id")).andExpect(status().isNotFound());
	}

	@Test
	void adminToolsDoNotExistInThePublicApp() throws Exception {
		mvc.perform(get("/admin/api/stories")).andExpect(status().isNotFound());
		mvc.perform(post("/admin/api/stories/1/hidden").contentType(APPLICATION_JSON).content("{\"hidden\":true}"))
				.andExpect(status().isNotFound());
		mvc.perform(post("/admin/api/hidden").contentType(APPLICATION_JSON)
				.content("{\"layerId\":\"languages\",\"itemId\":\"*\"}")).andExpect(status().isNotFound());
		mvc.perform(post("/admin/api/classify").contentType(APPLICATION_JSON)
				.content("{\"title\":\"x\",\"homeCountry\":\"US\"}")).andExpect(status().isNotFound());
		mvc.perform(get("/admin/index.html")).andExpect(status().isNotFound());
		mvc.perform(get("/admin/classifier.html")).andExpect(status().isNotFound());
		mvc.perform(get("/classifier.html")).andExpect(status().isNotFound());
	}

	// ---------------------------------------------------------------- layers

	@Test
	void listsEveryRegisteredLayer() throws Exception {
		mvc.perform(get("/api/layers"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id").value(hasItems("test-layer", "languages", "earthquakes",
						"news-impact", "currency-value", "currency-areas")))
				.andExpect(jsonPath("$[?(@.id == 'languages')].time").value(hasItem("PRESENT_ONLY")))
				.andExpect(jsonPath("$[?(@.id == 'currency-areas')].time").value(hasItem("FULL_TIMELINE")))
				.andExpect(jsonPath("$[?(@.id == 'earthquakes')].kind").value(hasItem("POINTS")))
				.andExpect(jsonPath("$[?(@.id == 'earthquakes')].attribution").value(hasItem("U.S. Geological Survey (USGS)")));
	}

	@Test
	void servesLayerDataAsGeoJsonWithOptions() throws Exception {
		mvc.perform(get("/api/layers/test-layer"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.type").value("FeatureCollection"))
				.andExpect(jsonPath("$.features[0].properties.region").value("FR"))
				.andExpect(jsonPath("$.features[0].properties.variant").value("a"));
		mvc.perform(get("/api/layers/test-layer").param("variant", "b"))
				.andExpect(jsonPath("$.features[0].properties.variant").value("b"));
		mvc.perform(get("/api/layers/test-layer").param("variant", "nope"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void languagesLayerServesRealData() throws Exception {
		mvc.perform(get("/api/layers/languages").param("language", "es"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.features[*].properties.region").value(hasItems("MX", "ES", "US")))
				.andExpect(jsonPath("$.legend.unit").value("%"));
	}

	@Test
	void unknownLayerIsNotFound() throws Exception {
		mvc.perform(get("/api/layers/no-such-layer")).andExpect(status().isNotFound());
	}

	@Test
	void aLayersListIsServedPageByPage() throws Exception {
		mvc.perform(get("/api/layers/news-impact/feed").param("measure", "crisis"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items").isArray());
		mvc.perform(get("/api/layers/news-impact/feed").param("after", "yesterday")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/layers/news-impact/feed").param("measure", "nope")).andExpect(status().isBadRequest());
		// narrowed to one country (the list's "From" filter)
		mvc.perform(get("/api/layers/news-impact/feed").param("region", "ua"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.heading").value(org.hamcrest.Matchers.containsString("Ukraine")));
		mvc.perform(get("/api/layers/news-impact/feed").param("region", "Ukraine")).andExpect(status().isBadRequest());
		// a layer without a list
		mvc.perform(get("/api/layers/test-layer/feed")).andExpect(status().isNotFound());
	}

	@Test
	void presentOnlyLayerRejectsAPastDate() throws Exception {
		mvc.perform(get("/api/layers/languages").param("at", "1950")).andExpect(status().isBadRequest());
	}

	@Test
	void badTimelinePositionIsRejected() throws Exception {
		mvc.perform(get("/api/layers/test-layer").param("at", "last-week")).andExpect(status().isBadRequest());
	}

	// ---------------------------------------------------------------- country panel

	@Test
	void countryDetailGathersLeadersAndLayerSections() throws Exception {
		mvc.perform(get("/api/countries/fr").param("test-layer.variant", "b"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.iso").value("FR"))
				.andExpect(jsonPath("$.name").value("France"))
				.andExpect(jsonPath("$.leaders").value(not(empty())))
				.andExpect(jsonPath("$.sections[*].layerId").value(hasItems("test-layer", "languages", "news-impact", "currency-areas")))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'test-layer')].rows[0].value").value(hasItem("b")))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'currency-areas')].rows[0].label").value(hasItem("Euro (EUR)")));
	}

	@Test
	void countryDetailGivesTheFormOfGovernmentAndLeadersParties() throws Exception {
		mvc.perform(get("/api/countries/CN"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.government.type").value("communist party-led state"))
				.andExpect(jsonPath("$.leaders[*].party").value(hasItem("Chinese Communist Party")));
		// a Commonwealth realm: its monarch has no party
		mvc.perform(get("/api/countries/GB"))
				.andExpect(jsonPath("$.government.type").value("parliamentary constitutional monarchy; a Commonwealth realm"))
				.andExpect(jsonPath("$.leaders[?(@.name == 'Charles III')].party").value(hasItem(nullValue())));
	}

	@Test
	void countryDetailInThePastKeepsOnlyHistoricalData() throws Exception {
		// 1980: no leaders, languages or news (present-day / last-12-months layers), but currency and population
		// history, and that year's eruptions (Piton de la Fournaise, on France's Réunion)
		mvc.perform(get("/api/countries/FR").param("at", "1980"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.leaders").value(empty()))
				.andExpect(jsonPath("$.government").doesNotExist())
				.andExpect(jsonPath("$.sections[*].layerId").value(containsInAnyOrder("currency-areas", "population", "volcanoes")))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'currency-areas')].title").value(hasItem("Currencies in 1980")))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'currency-areas')].rows[0].label").value(hasItem("French Franc (FRF)")))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'population')].rows[0].label").value(hasItem("In 1980")));
	}

	@Test
	void countryDetailWorksForTerritoriesAndRejectsBadCodes() throws Exception {
		mvc.perform(get("/api/countries/GL"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.sections[*].layerId").value(hasItem("languages")));
		mvc.perform(get("/api/countries/F1")).andExpect(status().isBadRequest());
	}

	// ---------------------------------------------------------------- dated flights and trips

	@Test
	void aTripTypedFromABookingIsTimedWithTheAirportsClocks() throws Exception {
		// tests have no schedule key and never look anything up: the airports and times are the visitor's
		mvc.perform(get("/api/trips").param("legs", "LX317@2026-12-20~frLHR~toZRH~dt0715~at1000~agB07,LX38@2026-12-20~frZRH~toSFO~dt1300~at1610~dgA62"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.schedules").value(false))
				.andExpect(jsonPath("$.lookupsLeft").doesNotExist())
				.andExpect(jsonPath("$.budgetWarning").doesNotExist())
				.andExpect(jsonPath("$.legs.length()").value(2))
				.andExpect(jsonPath("$.legs[0].source").value("booking"))
				.andExpect(jsonPath("$.legs[0].from.timeZone").value("Europe/London"))
				.andExpect(jsonPath("$.legs[0].minutes").value(105))
				.andExpect(jsonPath("$.legs[1].zoneChange").value(-540))
				.andExpect(jsonPath("$.connections[0].airport").value("ZRH"))
				.andExpect(jsonPath("$.connections[0].minutes").value(180))
				.andExpect(jsonPath("$.connections[0].level").value("ok"))
				.andExpect(jsonPath("$.connections[0].arrivalGate").value("B07"))
				.andExpect(jsonPath("$.connections[0].departureGate").value("A62"));
	}

	@Test
	void aBadTripLinkIsRefusedWithTheReason() throws Exception {
		mvc.perform(get("/api/trips").param("legs", "LX317@2026-13-40"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("Not a date: 2026-13-40"));
		mvc.perform(get("/api/trips").param("legs", "LX317@2026-12-20~dt9999")).andExpect(status().isBadRequest());
	}

	@Test
	void gateWalksAreNeverFetchedInTests() throws Exception {
		mvc.perform(get("/api/airports/ZRH/walk").param("from", "B07").param("to", "A62"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.airport").value("ZRH"))
				.andExpect(jsonPath("$.walk").doesNotExist())
				.andExpect(jsonPath("$.problem").value(org.hamcrest.Matchers.containsString("aren't available here")))
				.andExpect(jsonPath("$.source").value(org.hamcrest.Matchers.containsString("OpenStreetMap")));
		mvc.perform(get("/api/airports/ZRH/walk").param("from", "B07;DROP").param("to", "A62")).andExpect(status().isBadRequest());
		mvc.perform(get("/api/airports/QQQQ/walk").param("from", "B07").param("to", "A62")).andExpect(status().isNotFound());
	}

	@Test
	void healthCheckIsUp() throws Exception {
		mvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}
}
