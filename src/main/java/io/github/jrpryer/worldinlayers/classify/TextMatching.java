package io.github.jrpryer.worldinlayers.classify;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Text clean-up and whole-word pattern building shared by every list. */
public final class TextMatching {

	private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
	private static final String NOT_AFTER_WORD_CHAR = "(?<![\\p{L}\\p{N}])";
	private static final String NOT_BEFORE_WORD_CHAR = "(?![\\p{L}\\p{N}])";

	private TextMatching() {
	}

	/**
	 * Makes text comparable without changing its case: strips accents (Côte → Cote) and
	 * turns curly quotes and long dashes into their plain forms.
	 */
	public static String normalize(String text) {
		String plain = text
				.replace('‘', '\'').replace('’', '\'')
				.replace('“', '"').replace('”', '"')
				.replace('–', '-').replace('—', '-');
		return COMBINING_MARKS.matcher(Normalizer.normalize(plain, Normalizer.Form.NFD)).replaceAll("");
	}

	/**
	 * Builds a pattern that finds {@code phrase} only as whole words: "bank" does not match "riverbank".
	 * Spaces in the phrase match any run of whitespace. ALL-CAPS phrases (acronyms such as "UN" or "WHO")
	 * are always case-sensitive so they don't match ordinary words.
	 */
	public static Pattern compile(String phrase, boolean caseSensitive, boolean matchPlurals) {
		String clean = normalize(phrase).strip();
		if (clean.isEmpty()) {
			throw new IllegalArgumentException("Empty term");
		}
		String body = Arrays.stream(clean.split("\\s+"))
				.map(Pattern::quote)
				.collect(Collectors.joining("\\s+"));
		if (matchPlurals && Character.isLetter(clean.charAt(clean.length() - 1))) {
			body += "(?:s|es)?";
		}
		int flags = (caseSensitive || isAcronym(clean)) ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
		return Pattern.compile(NOT_AFTER_WORD_CHAR + body + NOT_BEFORE_WORD_CHAR, flags);
	}

	/** "UN", "U.N.", "G7", "S&P 500": has letters, none of them lowercase. */
	static boolean isAcronym(String phrase) {
		boolean hasLetter = false;
		for (int i = 0; i < phrase.length(); i++) {
			char c = phrase.charAt(i);
			if (Character.isLowerCase(c)) {
				return false;
			}
			hasLetter |= Character.isLetter(c);
		}
		return hasLetter && phrase.length() >= 2;
	}
}
