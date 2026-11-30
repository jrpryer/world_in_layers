package io.github.jrpryer.worldinlayers.refresh;

import java.time.Duration;
import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Update button. {@code GET /api/status} says when data was last collected and when the next manual
 * update is allowed; {@code POST /api/refresh} collects everything now (at most once per 15 minutes,
 * site-wide).
 */
@RestController
class RefreshController {

	private final DataRefresh refresh;

	RefreshController(DataRefresh refresh) {
		this.refresh = refresh;
	}

	@GetMapping("/api/status")
	DataRefresh.Status status() {
		return refresh.status();
	}

	@PostMapping("/api/refresh")
	ResponseEntity<?> refresh() {
		try {
			return ResponseEntity.ok(refresh.updateNow());
		}
		catch (DataRefresh.TooSoon e) {
			long minutes = Math.max(1, (Duration.between(Instant.now(), e.nextUpdateAt()).toSeconds() + 59) / 60);
			ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
					"The data was updated recently. The next update is available in " + minutes + " min.");
			problem.setProperty("nextUpdateAt", e.nextUpdateAt().toString());
			return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
					.header("Retry-After", String.valueOf(Duration.between(Instant.now(), e.nextUpdateAt()).toSeconds()))
					.body(problem);
		}
		catch (DataRefresh.Busy e) {
			return ResponseEntity.status(HttpStatus.CONFLICT)
					.body(ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "An update is already running. Try again in a moment."));
		}
	}
}
