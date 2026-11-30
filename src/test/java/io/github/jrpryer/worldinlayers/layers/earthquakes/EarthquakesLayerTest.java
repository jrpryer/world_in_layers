package io.github.jrpryer.worldinlayers.layers.earthquakes;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses a fake fetcher, so these tests never contact USGS. */
class EarthquakesLayerTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

	private static final String USGS_SAMPLE = """
			{"type":"FeatureCollection","metadata":{"count":2},"features":[
			  {"type":"Feature","id":"us1000abcd",
			   "properties":{"mag":7.1,"place":"100 km E of Somewhere","time":1700000000000,
			                 "url":"https://earthquake.usgs.gov/earthquakes/eventpage/us1000abcd","title":"M 7.1 - 100 km E of Somewhere"},
			   "geometry":{"type":"Point","coordinates":[142.5,38.1,24.0]}},
			  {"type":"Feature","id":"broken","properties":{"mag":null},"geometry":{"type":"Point","coordinates":[0,0]}}
			]}
			""";

	@Test
	void timeSpanAndThresholdFollowTheTimeline() {
		EarthquakesLayer layer = new EarthquakesLayer(uri -> USGS_SAMPLE, CLOCK);
		Instant now = CLOCK.instant();

		EarthquakesLayer.Window present = layer.window(LayerQuery.present(), now);
		assertThat(present.minMagnitude()).isEqualTo(4.5);
		assertThat(present.start()).isEqualTo(Instant.parse("2026-10-31T12:00:00Z"));

		EarthquakesLayer.Window month = layer.window(LayerQuery.parse("2026-03"), now);
		assertThat(month.minMagnitude()).isEqualTo(5.0);
		assertThat(month.description()).isEqualTo("M5+ in March 2026");

		EarthquakesLayer.Window year = layer.window(LayerQuery.parse("1950"), now);
		assertThat(layer.url(year).toString())
				.contains("minmagnitude=6.0")
				.contains("starttime=1950-01-01T00:00:00")
				.contains("endtime=1951-01-01T00:00:00");
	}

	@Test
	void turnsUsgsDataIntoPointsAndSkipsBrokenEvents() {
		FeatureCollection data = new EarthquakesLayer(uri -> USGS_SAMPLE, CLOCK).features(LayerQuery.parse("2023"));

		assertThat(data.features()).singleElement().satisfies(f -> {
			assertThat(f.geometry().type()).isEqualTo("Point");
			assertThat(f.geometry().coordinates()).isEqualTo(List.of(142.5, 38.1));
			assertThat(f.properties()).containsEntry("value", 7.1)
					.containsEntry("label", "M 7.1 - 100 km E of Somewhere")
					.containsEntry("depthKm", 24.0)
					.containsKey("url");
		});
		assertThat(data.legend().min()).isEqualTo(6.0);
		assertThat(data.legend().max()).isEqualTo(7.1);
	}

	@Test
	void cachesSoRepeatVisitsDontHitUsgs() {
		List<URI> calls = new ArrayList<>();
		EarthquakesLayer layer = new EarthquakesLayer(uri -> {
			calls.add(uri);
			return USGS_SAMPLE;
		}, CLOCK);
		layer.features(LayerQuery.parse("1964"));
		layer.features(LayerQuery.parse("1964"));
		layer.features(LayerQuery.parse("1965"));
		assertThat(calls).hasSize(2);
	}

	@Test
	void reportsAnOutageClearly() {
		EarthquakesLayer layer = new EarthquakesLayer(uri -> {
			throw new IOException("connection refused");
		}, CLOCK);
		assertThatThrownBy(() -> layer.features(LayerQuery.present()))
				.isInstanceOf(LayerUnavailableException.class)
				.hasMessageContaining("USGS");
	}
}
