package io.github.jrpryer.worldinlayers.admin;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.jrpryer.worldinlayers.classify.Classification;
import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.classify.Story;
import io.github.jrpryer.worldinlayers.classify.StoryClassifier;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Lets you try the impact classifier on any headline (admin mode only). Read-only: nothing is stored.
 * Stored stories are reviewed on the admin page (AdminController).
 */
@RestController
@RequestMapping("/admin/api")
@Profile("admin")
class ClassifyController {

	record ClassifyRequest(@NotBlank String title, String summary, @NotBlank String homeCountry) {
	}

	record CountryOption(String iso, String name) {
	}

	private final StoryClassifier classifier;
	private final ReferenceLists lists;
	private final Set<String> knownCountries;

	ClassifyController(StoryClassifier classifier, ReferenceLists lists) {
		this.classifier = classifier;
		this.lists = lists;
		this.knownCountries = lists.countries().stream().map(Country::iso).collect(Collectors.toUnmodifiableSet());
	}

	@PostMapping("/classify")
	Classification classify(@Valid @RequestBody ClassifyRequest request) {
		String home = request.homeCountry().strip().toUpperCase(Locale.ROOT);
		if (!knownCountries.contains(home)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown country code: " + request.homeCountry());
		}
		return classifier.classify(new Story(request.title(), request.summary(), home));
	}

	@GetMapping("/countries")
	List<CountryOption> countries() {
		return lists.countries().stream()
				.map(c -> new CountryOption(c.iso(), c.name()))
				.sorted(Comparator.comparing(CountryOption::name))
				.toList();
	}

	@GetMapping("/classifier/lists")
	List<ReferenceLists.ListSummary> classifierLists() {
		return lists.summaries();
	}
}
