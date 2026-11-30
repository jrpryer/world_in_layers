package io.github.jrpryer.worldinlayers.classify;

import java.util.ArrayList;
import java.util.List;

/** Everything the classifier looks for: the hand-written keyword lists plus the generated countries and leaders. */
public record ReferenceLists(List<KeywordList> keywordLists, List<Country> countries, List<Leader> leaders) {

	public ReferenceLists {
		keywordLists = List.copyOf(keywordLists);
		countries = List.copyOf(countries);
		leaders = List.copyOf(leaders);
	}

	/** One row per list, for showing reviewers what is loaded. */
	public record ListSummary(String id, String label, int entries) {
	}

	public List<ListSummary> summaries() {
		List<ListSummary> out = new ArrayList<>();
		for (KeywordList list : keywordLists) {
			out.add(new ListSummary(list.id(), list.label(), list.terms().size()));
		}
		out.add(new ListSummary(StoryClassifier.POLITICAL_LEADER, "Political leaders", leaders.size()));
		out.add(new ListSummary(StoryClassifier.OTHER_COUNTRY, "Other countries", countries.size()));
		return out;
	}
}
