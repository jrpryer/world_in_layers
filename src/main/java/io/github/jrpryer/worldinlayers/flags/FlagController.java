package io.github.jrpryer.worldinlayers.flags;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/flags/{wikidataId}}: a flag image for the country panel (see {@link FlagImages}). */
@RestController
class FlagController {

	private final FlagImages images;

	FlagController(FlagImages images) {
		this.images = images;
	}

	@GetMapping("/api/flags/{id:Q\\d+}")
	ResponseEntity<byte[]> flag(@PathVariable String id) {
		return images.image(id)
				.map(image -> ResponseEntity.ok()
						.contentType(MediaType.parseMediaType(image.contentType()))
						// flags rarely change; browsers and any cache in front of the app keep them for a month
						.cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic())
						.body(image.bytes()))
				.orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).build());
	}
}
