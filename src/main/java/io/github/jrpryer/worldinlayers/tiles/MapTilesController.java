package io.github.jrpryer.worldinlayers.tiles;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * {@code GET /tiles/planet/{z}/{x}/{y}.pbf} and {@code GET /tiles/fonts/{stack}/{range}.pbf}: the globe's
 * OpenStreetMap close-up, served from this server (see {@link MapTiles}). Browsers may keep both for a day. Also
 * the globe's own countries and regions, {@code /tiles/divisions/...} (see {@link DivisionTiles}).
 */
@RestController
class MapTilesController {

	static final MediaType VECTOR_TILE = MediaType.parseMediaType("application/x-protobuf");

	private final MapTiles tiles;
	private final DivisionTiles divisions;

	MapTilesController(MapTiles tiles, DivisionTiles divisions) {
		this.tiles = tiles;
		this.divisions = divisions;
	}

	/**
	 * {@code GET /tiles/divisions.json}: TileJSON for the globe's countries and regions (see {@link DivisionTiles}),
	 * or 404 without the archive, and the globe then uses its built-in country shapes. The globe reads only the zoom
	 * range: behind an HTTPS proxy (the Cloudflare Tunnel) this request arrives over http, so {@code tiles} names
	 * http, which an https page may not fetch; the globe builds the tile address from its own origin instead.
	 */
	@GetMapping("/tiles/divisions.json")
	ResponseEntity<Map<String, Object>> divisionsTileJson(jakarta.servlet.http.HttpServletRequest request) {
		if (!divisions.available()) {
			return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
		}
		String origin = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("tilejson", "3.0.0");
		json.put("tiles", List.of(origin + "/tiles/divisions/{z}/{x}/{y}.pbf"));
		json.put("minzoom", 0);
		json.put("maxzoom", divisions.maxZoom());
		json.put("attribution", "Countries and regions: © OpenStreetMap contributors, Overture Maps Foundation");
		return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(json);
	}

	@GetMapping("/tiles/divisions/{z}/{x}/{y}.pbf")
	ResponseEntity<byte[]> division(@PathVariable int z, @PathVariable int x, @PathVariable int y) {
		if (!MapTiles.valid(z, x, y)) {
			return ResponseEntity.notFound().build();
		}
		// built once, so a day in the browser is safe; a rebuilt archive shows up by the next day
		CacheControl cache = CacheControl.maxAge(Duration.ofDays(1)).cachePublic();
		return divisions.tile(z, x, y)
				.map(body -> ResponseEntity.ok().contentType(VECTOR_TILE).cacheControl(cache).body(body))
				.orElseGet(() -> ResponseEntity.noContent().cacheControl(cache).build());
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
