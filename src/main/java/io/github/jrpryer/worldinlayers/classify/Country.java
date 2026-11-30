package io.github.jrpryer.worldinlayers.classify;

import java.util.List;

/**
 * A country from src/main/resources/reference/countries.yml (generated from Wikidata).
 *
 * @param iso      ISO 3166-1 alpha-2 code
 * @param name     display name
 * @param names    every name to look for, including {@code name}
 * @param demonyms words for its people/things, e.g. "French"; plurals are matched too
 * @param capitals current capital(s), used only to work out where a news story happened (not for the
 *                 Global/Regional rule)
 * @param fips     FIPS 10-4 code(s), which GDELT uses instead of ISO codes
 */
public record Country(String iso, String name, List<String> names, List<String> demonyms, List<String> capitals, List<String> fips) {

	public Country {
		names = List.copyOf(names);
		demonyms = List.copyOf(demonyms);
		capitals = capitals == null ? List.of() : List.copyOf(capitals);
		fips = fips == null ? List.of() : List.copyOf(fips);
	}

	public Country(String iso, String name, List<String> names, List<String> demonyms) {
		this(iso, name, names, demonyms, List.of(), List.of());
	}
}
