package io.github.jrpryer.worldinlayers.tiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MapTilesTest {

	private final List<String> asked = new ArrayList<>();

	private final HttpFetcher fake = uri -> {
		String u = uri.toString();
		asked.add(u);
		if (u.equals(MapTiles.TILEJSON)) {
			return "{\"tiles\":[\"https://tiles.openfreemap.org/planet/20261122_pt/{z}/{x}/{y}.pbf\"]}".getBytes(StandardCharsets.UTF_8);
		}
		if (u.endsWith("/8/75/96.pbf") || u.contains("/fonts/Noto%20Sans%20Regular/0-255.pbf")) {
			return new byte[] { 1, 2, 3 };
		}
		throw new IOException("tiles.openfreemap.org answered HTTP 404");
	};

	private final MapTiles tiles = new MapTiles(fake, false, Clock.systemUTC());

	@Test
	void onlyRealTilesAreAskedFor() {
		assertThat(MapTiles.valid(0, 0, 0)).isTrue();
		assertThat(MapTiles.valid(8, 255, 255)).isTrue();
		assertThat(MapTiles.valid(8, 256, 0)).isFalse();
		assertThat(MapTiles.valid(15, 0, 0)).isFalse();
		assertThat(MapTiles.valid(-1, 0, 0)).isFalse();
		assertThat(tiles.tile(8, 999, 0)).isEmpty();
		assertThat(asked).isEmpty();
	}

	@Test
	void aTileIsFetchedFromTheCurrentBuildOnceThenKept() {
		assertThat(tiles.tile(8, 75, 96)).map(b -> b.body().length).contains(3);
		assertThat(tiles.tile(8, 75, 96)).isPresent();
		assertThat(asked).containsExactly(MapTiles.TILEJSON, "https://tiles.openfreemap.org/planet/20261122_pt/8/75/96.pbf");
	}

	@Test
	void anEmptyTileIsAnEmptyAnswerNotAFailure() {
		assertThat(tiles.tile(8, 0, 0)).map(b -> b.body().length).contains(0);
	}

	@Test
	void fontsAreFetchedByNameAndOddNamesRefused() {
		assertThat(tiles.font("Noto Sans Regular", "0-255")).isPresent();
		assertThat(tiles.font("../../etc", "0-255")).isEmpty();
		assertThat(tiles.font("Noto Sans Regular", "x")).isEmpty();
	}

	@Test
	void offlineMeansNoRequests() {
		MapTiles off = new MapTiles(fake, true, Clock.systemUTC());
		assertThat(off.tile(8, 75, 96)).isEmpty();
		assertThat(asked).isEmpty();
	}
}
