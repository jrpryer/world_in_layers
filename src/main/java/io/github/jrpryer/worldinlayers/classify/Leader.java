package io.github.jrpryer.worldinlayers.classify;

import java.util.List;

/**
 * A current head of state or government from src/main/resources/reference/political-leaders.yml
 * (generated from Wikidata).
 *
 * @param name      full name
 * @param aliases   shorter names used in headlines, usually the family name
 * @param countries ISO codes of the countries they lead
 * @param roles     "head_of_state" and/or "head_of_government"
 * @param wikidata  Wikidata id, e.g. "Q3052772"
 */
public record Leader(String name, List<String> aliases, List<String> countries, List<String> roles, String wikidata) {

	public Leader {
		aliases = List.copyOf(aliases);
		countries = List.copyOf(countries);
		roles = List.copyOf(roles);
	}
}
