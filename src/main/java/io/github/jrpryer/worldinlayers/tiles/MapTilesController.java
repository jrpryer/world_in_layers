package io.github.jrpryer.worldinlayers.tiles;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /tiles/planet/{z}/{x}/{y}.pbf} and {@code GET /tiles/fonts/{stack}/{range}.pbf}: the globe's
 * OpenStreetMap close-up, served from this server (see {@link MapTiles}). Browsers may keep both for a day.
 */
@RestController
class MapTilesController {

	static final MediaType VECTOR_TILE = MediaType.parseMediaType("application/x-protobuf");

	private final MapTiles tiles;

	MapTilesController(MapTiles tiles) {
		this.tiles = tiles;
	}

	@GetMapping("/tiles/planet/{z}/{x}/{y}.pbf")
	ResponseEntity<byte[]> tile(@PathVariable int z, @PathVariable int x, @PathVariable int y) {
		if (!MapTiles.valid(z, x, y)) {
			return ResponseEntity.notFound().build();
		}
		return tiles.tile(z, x, y)
				.map(blob -> blob.body().length == 0
						? ResponseEntity.noContent().cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic()).<byte[]>build()
						: ResponseEntity.ok().contentType(VECTOR_TILE).cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
								.body(blob.body()))
				// couldn't be fetched just now: say so briefly, so the browser asks again later
				.orElseGet(() -> ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build());
	}

	@GetMapping("/tiles/fonts/{stack}/{range}.pbf")
	ResponseEntity<byte[]> font(@PathVariable String stack, @PathVariable String range) {
		return tiles.font(stack, range)
				.map(blob -> ResponseEntity.ok().contentType(VECTOR_TILE).cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic())
						.body(blob.body()))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}
}
