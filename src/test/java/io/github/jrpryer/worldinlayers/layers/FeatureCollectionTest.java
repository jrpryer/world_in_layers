package io.github.jrpryer.worldinlayers.layers;

import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Geometry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** The GeoJSON every layer kind produces, as the browser receives it. */
class FeatureCollectionTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void areaFeaturesCarryTheirOwnPolygon() {
		List<List<Double>> ring = List.of(List.of(10.0, 0.0), List.of(20.0, 0.0), List.of(20.0, 10.0), List.of(10.0, 0.0));
		FeatureCollection data = FeatureCollection.of(List.of(
				Feature.of("zone-1", Geometry.polygon(List.of(ring)), Map.of("value", 3, "label", "Flood zone"))));

		JsonNode feature = JSON.valueToTree(data).get("features").get(0);
		assertThat(feature.get("type").asString()).isEqualTo("Feature");
		assertThat(feature.get("geometry").get("type").asString()).isEqualTo("Polygon");
		assertThat(feature.get("geometry").get("coordinates").get(0).size()).isEqualTo(4);
		assertThat(feature.get("properties").get("label").asString()).isEqualTo("Flood zone");
	}

	@Test
	void regionShadingFeaturesHaveNoGeometryButARegionCode() {
		JsonNode feature = JSON.valueToTree(FeatureCollection.of(List.of(Feature.region("KE", Map.of("value", 66.0)))))
				.get("features").get(0);
		assertThat(feature.get("geometry").isNull()).isTrue();
		assertThat(feature.get("properties").get("region").asString()).isEqualTo("KE");
	}
}
