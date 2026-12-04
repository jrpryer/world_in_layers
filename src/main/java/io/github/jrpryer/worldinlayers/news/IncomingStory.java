package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.util.Set;

/**
 * A story as an ingester found it, before it is located, classified and stored.
 *
 * @param url          the article's address (stories are de-duplicated by it)
 * @param title        headline (for GDELT, the page's own title, or rebuilt from the URL; see {@code titleFromUrl})
 * @param summary      short description from the feed; may be null
 * @param sourceName   outlet name, e.g. "BBC News", or the web domain
 * @param language     ISO 639-1 code of the article's language
 * @param publishedAt  when it was published (or first seen)
 * @param countryHint  ISO code the source suggests: a national outlet's country (RSS) or GDELT's
 *                     geolocation of the event. May be null.
 * @param hintIsStrong true when the hint should win over countries named in the headline (GDELT reads the
 *                     whole article; our locator only sees the headline)
 * @param latitude     optional precise place
 * @param longitude    optional precise place
 * @param countries    every country the source says the story involves (may be empty)
 * @param crisisHint   the source already marks it as a conflict or disaster
 * @param origin       "rss" or "gdelt"
 * @param titleFromUrl the headline was rebuilt from the URL rather than published by the outlet
 */
public record IncomingStory(String url, String title, String summary, String sourceName, String language,
		Instant publishedAt, String countryHint, boolean hintIsStrong, Double latitude, Double longitude,
		Set<String> countries, boolean crisisHint, String origin, boolean titleFromUrl) {

	public IncomingStory {
		countries = countries == null ? Set.of() : Set.copyOf(countries);
	}
}
