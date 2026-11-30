package io.github.jrpryer.worldinlayers.classify;

/**
 * One reason a story was classified GLOBAL: a term from a list was found in the text.
 *
 * @param list    id of the list that matched, e.g. "finance" or "other_country"
 * @param entryId which entry matched: the term itself, an ISO country code, or a Wikidata id
 * @param label   human-readable name of the entry
 * @param matched the exact text that matched
 * @param start   start offset in the normalized title + summary text
 * @param end     end offset (exclusive)
 * @param country ISO code for "other_country" hits, otherwise null
 */
public record Hit(String list, String entryId, String label, String matched, int start, int end, String country) {

	int length() {
		return end - start;
	}

	/** True when this hit's text lies inside a longer hit, e.g. "Republic of the Congo" inside "Democratic Republic of the Congo". */
	boolean isInside(Hit other) {
		return other != this && other.start <= start && end <= other.end && other.length() > length();
	}
}
