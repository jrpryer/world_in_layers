package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.travel.TravelAdvisoriesLayer;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import io.github.jrpryer.worldinlayers.travel.Advisories.Issuer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AdvisoriesTest {

	private static final String US = """
			<rss><channel>
			<item>
			  <title>Iran - Level 4: Do Not Travel</title>
			  <link>https://travel.state.gov/content/tsg_aem/us/en/home/international-travel/travel-advisories/destination.irn.html</link>
			</item>
			<item>
			  <title>Japan - Level 1: Exercise Normal Precautions</title>
			  <link>https://travel.state.gov/x/destination.jpn.html</link>
			</item>
			<item>
			  <title>Burma (Myanmar) - Level 4: Do Not Travel</title>
			  <link>https://travel.state.gov/x/destination.mmr.html</link>
			</item>
			</channel></rss>""";

	private static final String UK_INDEX = """
			{"links":{"children":[
			  {"base_path":"/foreign-travel-advice/iran","details":{"country":{"name":"Iran","slug":"iran"}}},
			  {"base_path":"/foreign-travel-advice/st-kitts-and-nevis","details":{"country":{"name":"St Kitts and Nevis"}}},
			  {"base_path":"/foreign-travel-advice/atlantis","details":{"country":{"name":"Atlantis"}}}]}}""";

	private static final String CA = """
			{"data":{"AF":{"country-iso":"AF","advisory-state":3,"eng":{"url-slug":"afghanistan","advisory-text":"Avoid all travel"}},
			         "JP":{"country-iso":"JP","advisory-state":0,"eng":{"url-slug":"japan","advisory-text":"Take normal security precautions"}}}}""";

	private static final String DE = """
			{"response":{"lastModified":1,"1":{"countryCode":"IR","warning":true},"2":{"countryCode":"JP","warning":false},
			 "3":{"countryCode":"MX","situationPartWarning":true}}}""";

	private final HttpFetcher fake = uri -> {
		String u = uri.toString();
		String body;
		if (u.contains("travel.state.gov")) {
			body = US;
		}
		else if (u.endsWith("/foreign-travel-advice")) {
			body = UK_INDEX;
		}
		else if (u.endsWith("/iran")) {
			body = "{\"details\":{\"alert_status\":[\"avoid_all_travel_to_whole_country\"]}}";
		}
		else if (u.endsWith("/st-kitts-and-nevis")) {
			body = "{\"details\":{\"alert_status\":[]}}";
		}
		else if (u.contains("international.gc.ca")) {
			body = CA;
		}
		else if (u.contains("auswaertiges-amt")) {
			body = DE;
		}
		else {
			throw new IOException("unexpected " + u);
		}
		return body.getBytes(StandardCharsets.UTF_8);
	};

	private Advisories loaded() {
		Advisories advisories = new Advisories(fake, true); // offline: no background thread; refresh by hand
		advisories.refresh();
		return advisories;
	}

	@Test
	void everyGovernmentsAdviceIsOnOneScale() {
		Advisories a = loaded();
		assertThat(a.from(Issuer.US).get("IR").level()).isEqualTo(4);
		assertThat(a.from(Issuer.US).get("IR").text()).isEqualTo("Level 4: Do Not Travel");
		assertThat(a.from(Issuer.US).get("JP").level()).isEqualTo(1);
		assertThat(a.from(Issuer.US).get("MM").level()).isEqualTo(4);
		assertThat(a.from(Issuer.GB).get("IR").level()).isEqualTo(4);
		assertThat(a.from(Issuer.GB).get("KN").level()).isEqualTo(1); // "St Kitts and Nevis" matched by name
		assertThat(a.from(Issuer.GB)).hasSize(2); // Atlantis left out
		assertThat(a.from(Issuer.CA).get("AF").level()).isEqualTo(4);
		assertThat(a.from(Issuer.CA).get("JP").url()).isEqualTo("https://travel.gc.ca/destinations/japan");
		assertThat(a.from(Issuer.DE).get("IR").level()).isEqualTo(4);
		assertThat(a.from(Issuer.DE).get("MX").level()).isEqualTo(2);
	}

	@Test
	void namesFoldTheWayTheSourcesWriteThem() {
		assertThat(Advisories.isoForName("St Kitts and Nevis")).isEqualTo("KN");
		assertThat(Advisories.isoForName("Saint Kitts & Nevis")).isEqualTo("KN");
		assertThat(Advisories.isoForName("The Occupied Palestinian Territories")).isEqualTo("PS");
		assertThat(Advisories.isoForName("Côte d'Ivoire")).isEqualTo("CI");
		assertThat(Advisories.isoForName("The Gambia")).isEqualTo("GM");
		assertThat(Advisories.isoForName("Nowhere")).isNull();
	}

	@Test
	void theLayerShadesByTheChosenGovernmentsAdvice() {
		TravelAdvisoriesLayer layer = new TravelAdvisoriesLayer(loaded(), new TravelFacts(Map.of()));
		FeatureCollection us = layer.features(LayerQuery.present());
		assertThat(us.features()).hasSize(3);
		assertThat(us.legend().categories()).hasSize(4);
		FeatureCollection de = layer.features(new LayerQuery(null, null, Map.of("from", "DE")));
		assertThat(de.features()).extracting(f -> f.properties().get("region")).containsExactlyInAnyOrder("IR", "JP", "MX");
	}

	@Test
	void theCardSaysWhatEachGovernmentAdvisesAndSumsUpItsOwn() {
		TravelAdvisoriesLayer layer = new TravelAdvisoriesLayer(loaded(), new TravelFacts(Map.of()));
		CountrySection iran = layer.countrySection("IR", LayerQuery.present()).orElseThrow();
		assertThat(iran.title()).isEqualTo("Travel info");
		assertThat(iran.rows()).extracting(Row::label)
				.containsExactly("United States: Level 4: Do Not Travel", "United Kingdom: Advise against all travel", "Germany: Travel warning: do not travel");
		CountrySection us = layer.countrySection("US", LayerQuery.present()).orElseThrow();
		List<Row> rows = us.rows();
		assertThat(rows.get(0).label()).isEqualTo("Its own advice, for 3 destinations");
		assertThat(rows.get(0).id()).isEqualTo("US"); // a choice of "Advice from": the card makes it a map filter
		assertThat(rows.get(1).value()).contains("Iran").contains("Myanmar");
		assertThat(layer.countrySection("FR", LayerQuery.present())).isEmpty();
	}

	@Test
	void theCardOpensWithFactsForVisitors() {
		TravelFacts facts = new TravelFacts(Map.of("FR", new TravelFacts.Facts(List.of("C", "E"), 230, "right", List.of("112", "15"), "+33")));
		CountrySection france = new TravelAdvisoriesLayer(loaded(), facts).countrySection("FR", LayerQuery.present()).orElseThrow();
		assertThat(france.rows()).extracting(Row::label, Row::value).containsExactly(
				org.assertj.core.groups.Tuple.tuple("Plugs", "Type C, E · 230 V"),
				org.assertj.core.groups.Tuple.tuple("Traffic lane", "right"),
				org.assertj.core.groups.Tuple.tuple("Emergency numbers", "112, 15"),
				org.assertj.core.groups.Tuple.tuple("Calling code", "+33"));
		assertThat(france.rows().get(1).id()).isEqualTo(TravelAdvisoriesLayer.TRAFFIC_ROW); // the card draws it as lanes
		assertThat(new TravelFacts().of("GB")).map(TravelFacts.Facts::drives).contains("left"); // the bundled file
	}
}
