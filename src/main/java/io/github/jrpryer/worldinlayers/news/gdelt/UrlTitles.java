package io.github.jrpryer.worldinlayers.news.gdelt;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Rebuilds a readable headline from an article's web address, because GDELT's event files carry no
 * headlines. Most news sites put a "slug" of the headline in the path:
 * {@code /2026/11/30/kenya-police-clash-with-protesters/} becomes "Kenya Police Clash With Protesters".
 * Addresses without a usable slug (e.g. {@code /news/44720}) give no title, and the story is skipped.
 */
public final class UrlTitles {

	static final int MIN_WORDS = 4;
	private static final Set<String> NOISE_WORDS = Set.of("article", "story", "news", "amp", "index", "html", "htm", "php");
	private static final Set<String> EXTENSIONS = Set.of(".html", ".htm", ".php", ".shtml", ".aspx", ".asp", ".cms", ".jsp");

	private UrlTitles() {
	}

	public static Optional<String> fromUrl(String url) {
		String path;
		try {
			path = URI.create(url.strip().replace(" ", "%20")).getPath();
		}
		catch (IllegalArgumentException e) {
			return Optional.empty();
		}
		if (path == null) {
			return Optional.empty();
		}
		String[] segments = path.split("/");
		for (int i = segments.length - 1; i >= 0; i--) {
			Optional<String> title = fromSegment(segments[i]);
			if (title.isPresent()) {
				return title;
			}
		}
		return Optional.empty();
	}

	static Optional<String> fromSegment(String segment) {
		String s = URLDecoder.decode(segment, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
		for (String ext : EXTENSIONS) {
			if (s.endsWith(ext)) {
				s = s.substring(0, s.length() - ext.length());
			}
		}
		List<String> words = new ArrayList<>();
		for (String token : s.split("[-_+]+")) {
			boolean hasLetter = token.chars().anyMatch(Character::isLetter);
			boolean looksLikeId = token.length() >= 6 && token.chars().anyMatch(Character::isDigit);
			if (!token.isEmpty() && hasLetter && !looksLikeId && token.chars().allMatch(Character::isLetterOrDigit)) {
				words.add(token);
			}
		}
		while (!words.isEmpty() && NOISE_WORDS.contains(words.get(0))) {
			words.remove(0);
		}
		while (!words.isEmpty() && NOISE_WORDS.contains(words.get(words.size() - 1))) {
			words.remove(words.size() - 1);
		}
		if (words.size() < MIN_WORDS) {
			return Optional.empty();
		}
		StringBuilder title = new StringBuilder();
		for (String w : words) {
			if (!title.isEmpty()) {
				title.append(' ');
			}
			title.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
		}
		return Optional.of(title.toString());
	}
}
