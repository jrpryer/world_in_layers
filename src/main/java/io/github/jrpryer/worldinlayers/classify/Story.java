package io.github.jrpryer.worldinlayers.classify;

import java.util.Locale;
import java.util.Objects;

/**
 * The parts of a news story the classifier reads.
 *
 * @param title       headline (required)
 * @param summary     short description or snippet; may be null
 * @param homeCountry ISO 3166-1 alpha-2 code of the country the story happened in, e.g. "FR"
 */
public record Story(String title, String summary, String homeCountry) {

	public Story {
		Objects.requireNonNull(title, "title");
		Objects.requireNonNull(homeCountry, "homeCountry");
		summary = summary == null ? "" : summary;
		homeCountry = homeCountry.strip().toUpperCase(Locale.ROOT);
	}
}
