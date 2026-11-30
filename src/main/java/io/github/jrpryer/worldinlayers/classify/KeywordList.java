package io.github.jrpryer.worldinlayers.classify;

import java.util.List;

/**
 * A hand-written list of global terms, loaded from src/main/resources/keywords/*.yml.
 *
 * @param id            stable id used in hits, e.g. "finance"
 * @param label         name shown to reviewers
 * @param caseSensitive match exact capitalisation (ALL-CAPS acronyms are always case-sensitive)
 * @param matchPlurals  also match the term followed by "s" or "es"
 * @param terms         words or phrases, matched as whole words
 */
public record KeywordList(String id, String label, boolean caseSensitive, boolean matchPlurals, List<String> terms) {

	public KeywordList {
		terms = List.copyOf(terms);
	}
}
