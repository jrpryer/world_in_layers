package io.github.jrpryer.worldinlayers.news;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.TextMatching;

/**
 * Works out which country a story is about from its headline and summary: the country whose names,
 * demonyms ("Kenyan") or capital ("Nairobi") appear most, with the headline counting double.
 * Ties go to the country mentioned first. Returns empty when no country is named.
 */
public final class StoryLocator {

	private static final int NAME_WEIGHT = 3;
	private static final int CAPITAL_WEIGHT = 2;
	private static final int HEADLINE_FACTOR = 2;

	private record Term(String iso, Pattern pattern, int weight) {
	}

	private record Match(String iso, int start, int end, int weight) {
		boolean isInside(Match other) {
			return other != this && other.start <= start && end <= other.end && (other.end - other.start) > (end - start);
		}
	}

	private final List<Term> terms = new ArrayList<>();

	public StoryLocator(List<Country> countries) {
		for (Country c : countries) {
			for (String name : c.names()) {
				terms.add(new Term(c.iso(), TextMatching.compile(name, true, false), NAME_WEIGHT));
			}
			for (String demonym : c.demonyms()) {
				terms.add(new Term(c.iso(), TextMatching.compile(demonym, true, true), NAME_WEIGHT));
			}
			for (String capital : c.capitals()) {
				terms.add(new Term(c.iso(), TextMatching.compile(capital, true, false), CAPITAL_WEIGHT));
			}
		}
	}

	public Optional<String> locate(String title, String summary) {
		Map<String, Integer> score = new HashMap<>();
		Map<String, Integer> firstSeen = new HashMap<>();
		tally(title, HEADLINE_FACTOR, 0, score, firstSeen);
		tally(summary, 1, 100_000, score, firstSeen);
		return score.entrySet().stream()
				.max((a, b) -> a.getValue().equals(b.getValue())
						? Integer.compare(firstSeen.get(b.getKey()), firstSeen.get(a.getKey()))
						: Integer.compare(a.getValue(), b.getValue()))
				.map(Map.Entry::getKey);
	}

	private void tally(String text, int factor, int offset, Map<String, Integer> score, Map<String, Integer> firstSeen) {
		if (text == null || text.isBlank()) {
			return;
		}
		String normalized = TextMatching.normalize(text);
		List<Match> found = new ArrayList<>();
		for (Term term : terms) {
			Matcher m = term.pattern().matcher(normalized);
			while (m.find()) {
				found.add(new Match(term.iso(), m.start(), m.end(), term.weight()));
			}
		}
		// longest match wins: "Democratic Republic of the Congo" is not also "Republic of the Congo"
		for (Match match : found) {
			if (found.stream().noneMatch(match::isInside)) {
				score.merge(match.iso(), match.weight() * factor, Integer::sum);
				firstSeen.merge(match.iso(), offset + match.start(), Math::min);
			}
		}
	}
}
