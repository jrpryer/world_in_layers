package io.github.jrpryer.worldinlayers.history;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/summary/{wikidataId}}: a short Wikipedia introduction (see {@link WikipediaSummaries}). */
@RestController
class SummaryController {

	private final WikipediaSummaries summaries;

	SummaryController(WikipediaSummaries summaries) {
		this.summaries = summaries;
	}

	@GetMapping("/api/summary/{id:Q\\d+}")
	ResponseEntity<WikipediaSummaries.Summary> summary(@PathVariable String id) {
		return summaries.summary(id)
				.map(s -> ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic()).body(s))
				.orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).build());
	}
}
