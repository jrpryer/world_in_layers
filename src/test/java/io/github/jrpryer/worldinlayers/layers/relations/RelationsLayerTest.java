package io.github.jrpryer.worldinlayers.layers.relations;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.relations.RelationsLayer.Conflict;
import io.github.jrpryer.worldinlayers.layers.relations.RelationsLayer.Data;
import io.github.jrpryer.worldinlayers.layers.relations.RelationsLayer.Group;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RelationsLayerTest {

	private final RelationsLayer layer = new RelationsLayer(new Data(
			List.of(new Group("Q7184", "NATO", "military", Set.of("US", "GB", "FR")),
					new Group("Q1764511", "G7", "political", Set.of("US", "GB", "FR", "JP")),
					new Group("Q458", "European Union", "economic", Set.of("FR", "DE"))),
			List.of(new Conflict("Q51557538", "China–United States trade war", 2018, "trade war", Set.of("US", "CN")),
					new Conflict("Q110999040", "full-scale Russo-Ukrainian war", 2022, "war", Set.of("RU", "UA", "BY")))));

	private static Map<String, Object> props(FeatureCollection fc, String iso) {
		return fc.features().stream().filter(f -> iso.equals(f.properties().get("region"))).findFirst().orElseThrow().properties();
	}

	@Test
	void theStrongestTieShadesEachCountry() {
		FeatureCollection us = layer.features(LayerQuery.present());
		assertThat(props(us, "GB").get("value")).isEqualTo(RelationsLayer.ALLY); // NATO beats the G7
		assertThat(props(us, "GB").get("label").toString()).contains("NATO").contains("G7");
		assertThat(props(us, "JP").get("value")).isEqualTo(RelationsLayer.SAME_GROUP);
		assertThat(props(us, "CN").get("value")).isEqualTo(RelationsLayer.TRADE_WAR);
		assertThat(us.features()).noneMatch(f -> "US".equals(f.properties().get("region")));
		FeatureCollection russia = layer.features(new LayerQuery(null, null, Map.of("with", "RU")));
		assertThat(props(russia, "UA").get("value")).isEqualTo(RelationsLayer.SAME_CONFLICT);
	}

	@Test
	void theCardListsGroupsAndConflictsAndOffersTheMap() {
		CountrySection france = layer.countrySection("FR", LayerQuery.present()).orElseThrow();
		assertThat(france.title()).isEqualTo("Relations");
		assertThat(france.rows()).extracting(Row::label).containsExactly("Military alliances", "Economic blocs", "Groups", "Its ties with other countries");
		assertThat(france.rows().getLast().id()).isEqualTo("FR"); // a choice of "Relations of": a map filter in the card
		CountrySection ukraine = layer.countrySection("UA", LayerQuery.present()).orElseThrow();
		assertThat(ukraine.rows().get(0).value()).isEqualTo("Ongoing conflict since 2022 · also involves Belarus, Russia");
		assertThat(layer.countrySection("ZZ", LayerQuery.present())).isEmpty();
	}

	@Test
	void theBundledFileLoads() {
		RelationsLayer real = new RelationsLayer();
		assertThat(real.descriptor().options().get(0).choices()).hasSizeGreaterThan(100);
		assertThat(real.countrySection("DE", LayerQuery.present())).isPresent();
	}
}
