package io.github.jrpryer.worldinlayers.classify;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether a story is REGIONAL or GLOBAL (docs/tooling-survey.md, decision D1).
 *
 * <p>It is a plain lookup: the story is GLOBAL if its title or summary contains any term from the
 * keyword lists, the name of a current head of state or government, or the name/demonym of a country
 * other than the story's home country. Otherwise it is REGIONAL. The same story and the same lists always
 * give the same answer, so stored stories can be re-classified whenever a list changes.
 */
public final class StoryClassifier {

	public static final String OTHER_COUNTRY = "other_country";
	public static final String POLITICAL_LEADER = "political_leader";

	/** One searchable phrase. {@code country} is set only for country names and demonyms. */
	private record Term(String list, String entryId, String label, Pattern pattern, String country) {
	}

	private final List<Term> terms;

	private StoryClassifier(List<Term> terms) {
		this.terms = List.copyOf(terms);
	}

	public static StoryClassifier from(ReferenceLists lists) {
		List<Term> terms = new ArrayList<>();
		for (KeywordList list : lists.keywordLists()) {
			for (String phrase : list.terms()) {
				terms.add(new Term(list.id(), phrase, phrase,
						TextMatching.compile(phrase, list.caseSensitive(), list.matchPlurals()), null));
			}
		}
		for (Leader leader : lists.leaders()) {
			terms.add(new Term(POLITICAL_LEADER, leader.wikidata(), leader.name(),
					TextMatching.compile(leader.name(), true, false), null));
			for (String alias : leader.aliases()) {
				terms.add(new Term(POLITICAL_LEADER, leader.wikidata(), leader.name(),
						TextMatching.compile(alias, true, false), null));
			}
		}
		for (Country country : lists.countries()) {
			for (String name : country.names()) {
				terms.add(new Term(OTHER_COUNTRY, country.iso(), country.name(),
						TextMatching.compile(name, true, false), country.iso()));
			}
			for (String demonym : country.demonyms()) {
				terms.add(new Term(OTHER_COUNTRY, country.iso(), country.name(),
						TextMatching.compile(demonym, true, true), country.iso()));
			}
		}
		return new StoryClassifier(terms);
	}

	public Classification classify(Story story) {
		String text = TextMatching.normalize(story.title() + "\n" + story.summary());

		List<Hit> found = new ArrayList<>();
		for (Term term : terms) {
			Matcher m = term.pattern().matcher(text);
			while (m.find()) {
				found.add(new Hit(term.list(), term.entryId(), term.label(), m.group(), m.start(), m.end(), term.country()));
			}
		}

		// Longest match wins, so "Democratic Republic of the Congo" doesn't also count as "Republic of the Congo"
		// and "Equatorial Guinea" doesn't also count as "Guinea". This runs before the home-country filter on purpose.
		List<Hit> outermost = found.stream()
				.filter(hit -> found.stream().noneMatch(hit::isInside))
				.toList();

		Set<String> seen = new HashSet<>();
		List<Hit> hits = new ArrayList<>();
		for (Hit hit : outermost) {
			boolean isHomeCountry = story.homeCountry().equals(hit.country());
			if (!isHomeCountry && seen.add(hit.list() + "|" + hit.entryId())) {
				hits.add(hit);
			}
		}
		hits.sort((a, b) -> Integer.compare(a.start(), b.start()));

		return new Classification(hits.isEmpty() ? Tier.REGIONAL : Tier.GLOBAL, hits);
	}
}
