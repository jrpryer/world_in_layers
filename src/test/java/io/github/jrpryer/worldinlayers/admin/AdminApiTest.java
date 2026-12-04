package io.github.jrpryer.worldinlayers.admin;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import io.github.jrpryer.worldinlayers.news.IncomingStory;
import io.github.jrpryer.worldinlayers.news.NewsIngestion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Admin mode: what the QA tools change, checked through the PUBLIC endpoints (both exist in the admin app,
 * which also serves the map), against the test database.
 */
@SpringBootTest
@ActiveProfiles({ "test", "admin" })
class AdminApiTest {

	@Autowired
	private WebApplicationContext context;

	@Autowired
	private NewsIngestion ingestion;

	@Autowired
	private JdbcClient jdbc;

	private MockMvc mvc;

	@BeforeEach
	void setUp() {
		mvc = MockMvcBuilders.webAppContextSetup(context).build();
		cleanUp();
	}

	@AfterEach
	void cleanUp() {
		jdbc.sql("DELETE FROM story").update();
		jdbc.sql("DELETE FROM hidden_item").update();
	}

	private long storeKenyanStory(String url, String title) {
		ingestion.store(List.of(new IncomingStory(url, title, null, "Test News", "en", Instant.now().minus(1, ChronoUnit.HOURS),
				null, false, null, null, Set.of(), false, "rss", false)));
		return jdbc.sql("SELECT id FROM story WHERE url = :url").param("url", url).query(Long.class).single();
	}

	private void send(String url, String json) throws Exception {
		mvc.perform(post(url).contentType(APPLICATION_JSON).content(json)).andExpect(status().isNoContent());
	}

	// ---------------------------------------------------------------- stories

	@Test
	void promoteDemoteAndClearChangeTheTierThePublicMapCounts() throws Exception {
		long id = storeKenyanStory("https://t.example/bikes", "Kenyan city council approves bike lanes");
		mvc.perform(get("/api/layers/news-impact").param("measure", "global")).andExpect(jsonPath("$.features").value(empty()));

		send("/admin/api/stories/" + id + "/tier", "{\"tier\":\"GLOBAL\",\"note\":\"test\"}");
		mvc.perform(get("/api/layers/news-impact").param("measure", "global"))
				.andExpect(jsonPath("$.features[0].properties.region").value("KE"));
		mvc.perform(get("/admin/api/stories").param("status", "overridden"))
				.andExpect(jsonPath("$[0].tierAuto").value("REGIONAL"))
				.andExpect(jsonPath("$[0].tier").value("GLOBAL"))
				.andExpect(jsonPath("$[0].overrideBy").value("admin"));

		send("/admin/api/stories/" + id + "/tier", "{\"tier\":\"REGIONAL\"}");
		mvc.perform(get("/admin/api/stories")).andExpect(jsonPath("$[0].tierOverride").value("REGIONAL"));

		send("/admin/api/stories/" + id + "/tier", "{\"tier\":null}");
		mvc.perform(get("/admin/api/stories")).andExpect(jsonPath("$[0].tierOverride").doesNotExist());
		mvc.perform(post("/admin/api/stories/" + id + "/tier").contentType(APPLICATION_JSON).content("{\"tier\":\"LOCAL\"}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void aHiddenStoryVanishesEverywhereAndIsNeverCollectedAgain() throws Exception {
		long id = storeKenyanStory("https://t.example/rates", "Kenyan central bank raises interest rates");
		mvc.perform(get("/api/countries/KE")).andExpect(jsonPath("$.sections[?(@.layerId == 'news-impact')].rows[0].label")
				.value(hasItem("Kenyan central bank raises interest rates")));

		send("/admin/api/stories/" + id + "/hidden", "{\"hidden\":true,\"note\":\"duplicate\"}");
		mvc.perform(get("/api/layers/news-impact").param("measure", "all")).andExpect(jsonPath("$.features").value(empty()));
		mvc.perform(get("/api/countries/KE")).andExpect(jsonPath("$.sections[?(@.layerId == 'news-impact')].rows[0].label")
				.value(hasItem(org.hamcrest.Matchers.startsWith("No Global-impact stories collected"))));

		// the ingesters skip URLs already stored, so the hidden row keeps the story out (and once the row is deleted
		// for its age, the ingestion passes the story over for the same reason)
		storeKenyanStory("https://t.example/rates", "Kenyan central bank raises interest rates");
		mvc.perform(get("/api/layers/news-impact").param("measure", "all")).andExpect(jsonPath("$.features").value(empty()));
		mvc.perform(get("/admin/api/stories").param("status", "hidden"))
				.andExpect(jsonPath("$[0].hiddenNote").value("duplicate"));

		send("/admin/api/stories/" + id + "/hidden", "{\"hidden\":false}");
		mvc.perform(get("/api/layers/news-impact").param("measure", "all"))
				.andExpect(jsonPath("$.features[0].properties.region").value("KE"));
	}

	// ---------------------------------------------------------------- layers, items, leaders

	@Test
	void hidingAWholeLayerRemovesItFromThePublicMap() throws Exception {
		send("/admin/api/hidden", "{\"layerId\":\"languages\",\"itemId\":\"*\",\"label\":\"Languages\"}");
		mvc.perform(get("/api/layers")).andExpect(jsonPath("$[*].id").value(not(hasItem("languages"))));
		mvc.perform(get("/api/layers/languages")).andExpect(status().isNotFound());
		mvc.perform(get("/api/countries/MX")).andExpect(jsonPath("$.sections[*].layerId").value(not(hasItem("languages"))));
		mvc.perform(get("/admin/api/layers")).andExpect(jsonPath("$[?(@.layer.id == 'languages')].hidden").value(hasItem(true)));

		mvc.perform(delete("/admin/api/hidden").param("layerId", "languages").param("itemId", "*")).andExpect(status().isNoContent());
		mvc.perform(get("/api/layers/languages")).andExpect(status().isOk());
	}

	@Test
	void hidingItemsRemovesFeaturesAndRows() throws Exception {
		// a country in one layer
		send("/admin/api/hidden", "{\"layerId\":\"languages\",\"itemId\":\"MX\",\"note\":\"bad figure\"}");
		mvc.perform(get("/api/layers/languages").param("language", "es"))
				.andExpect(jsonPath("$.features[*].properties.region").value(not(hasItem("MX"))))
				.andExpect(jsonPath("$.features[*].properties.region").value(hasItem("ES")));
		mvc.perform(get("/api/countries/MX")).andExpect(jsonPath("$.sections[*].layerId").value(not(hasItem("languages"))));

		// a row (by id) in a country panel section
		send("/admin/api/hidden", "{\"layerId\":\"languages\",\"itemId\":\"en\"}");
		mvc.perform(get("/api/countries/KE"))
				.andExpect(jsonPath("$.sections[?(@.layerId == 'languages')].rows[*].label").value(not(hasItem("English"))));
		mvc.perform(get("/api/layers/languages").param("language", "en")).andExpect(jsonPath("$.features").value(empty()));

		// the admin view still lists hidden items, marked
		mvc.perform(get("/admin/api/layers/languages/items").param("language", "es"))
				.andExpect(jsonPath("$.items[?(@.id == 'MX')].hidden").value(hasItem(true)))
				.andExpect(jsonPath("$.hidden[*].itemId").value(hasItem("MX")));
	}

	@Test
	void hidingALeaderRemovesThemFromTheCountryPanel() throws Exception {
		String wikidata = jdbcFreeLeaderOf("FR");
		send("/admin/api/hidden", "{\"layerId\":\"leaders\",\"itemId\":\"" + wikidata + "\"}");
		mvc.perform(get("/api/countries/FR")).andExpect(jsonPath("$.leaders[*].wikidata").value(not(hasItem(wikidata))));
		mvc.perform(get("/admin/api/leaders")).andExpect(jsonPath("$[?(@.wikidata == '" + wikidata + "')].hidden").value(hasItem(true)));
	}

	private String jdbcFreeLeaderOf(String iso) throws Exception {
		String body = mvc.perform(get("/api/countries/" + iso)).andReturn().getResponse().getContentAsString();
		return com.jayway.jsonpath.JsonPath.read(body, "$.leaders[0].wikidata");
	}

	@Test
	void unknownLayersCannotBeHidden() throws Exception {
		mvc.perform(post("/admin/api/hidden").contentType(APPLICATION_JSON).content("{\"layerId\":\"nope\",\"itemId\":\"x\"}"))
				.andExpect(status().isBadRequest());
	}

	// ---------------------------------------------------------------- the page and the classifier

	@Test
	void adminPagesAndClassifierAreServed() throws Exception {
		mvc.perform(get("/admin/index.html")).andExpect(status().isOk());
		mvc.perform(get("/admin/classifier.html")).andExpect(status().isOk());
		mvc.perform(post("/admin/api/classify").contentType(APPLICATION_JSON)
						.content("{\"title\":\"Central bank raises interest rates\",\"homeCountry\":\"br\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.tier").value("GLOBAL"))
				.andExpect(jsonPath("$.hits[*].list").value(hasItem("finance")));
		mvc.perform(post("/admin/api/classify").contentType(APPLICATION_JSON).content("{\"title\":\"Anything\",\"homeCountry\":\"XX\"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(post("/admin/api/classify").contentType(APPLICATION_JSON).content("{\"title\":\" \",\"homeCountry\":\"US\"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(get("/admin/api/countries")).andExpect(jsonPath("$.length()").value(greaterThan(180)));
		mvc.perform(get("/admin/api/classifier/lists")).andExpect(jsonPath("$[*].id").value(hasItem("other_country")));
	}

	// ---------------------------------------------------------------- safety

	@Test
	void adminModeOnlyStartsOnThisComputer() {
		assertThatNoException().isThrownBy(() -> AdminSafetyCheck.check("127.0.0.1", false));
		assertThatNoException().isThrownBy(() -> AdminSafetyCheck.check("localhost", false));
		assertThatIllegalStateException().isThrownBy(() -> AdminSafetyCheck.check("", false));
		assertThatIllegalStateException().isThrownBy(() -> AdminSafetyCheck.check("0.0.0.0", false));
		assertThatNoException().isThrownBy(() -> AdminSafetyCheck.check("0.0.0.0", true));
		assertThat(context.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
	}
}
