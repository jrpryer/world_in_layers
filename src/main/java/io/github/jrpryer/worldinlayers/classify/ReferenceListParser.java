package io.github.jrpryer.worldinlayers.classify;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Reads the YAML list files. Errors name the file and field so a bad edit is easy to find. */
public final class ReferenceListParser {

	private final Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));

	/** A file in keywords/: {@code id}, {@code label}, optional {@code caseSensitive}/{@code matchPlurals}, {@code terms}. */
	public KeywordList parseKeywordList(InputStream in, String source) {
		Map<String, Object> root = asMap(yaml.load(in), source);
		List<String> terms = strings(root, "terms", source);
		if (terms.isEmpty()) {
			throw new IllegalArgumentException(source + ": 'terms' is empty");
		}
		return new KeywordList(
				requiredString(root, "id", source),
				requiredString(root, "label", source),
				bool(root, "caseSensitive", false),
				bool(root, "matchPlurals", false),
				terms);
	}

	/** reference/countries.yml: a {@code countries} list of {@code iso}, {@code name}, {@code names}, {@code demonyms}. */
	public List<Country> parseCountries(InputStream in, String source) {
		List<Country> out = new ArrayList<>();
		for (Map<String, Object> row : rows(yaml.load(in), "countries", source)) {
			String iso = requiredString(row, "iso", source);
			String where = source + " (" + iso + ")";
			out.add(new Country(iso, requiredString(row, "name", where), strings(row, "names", where), strings(row, "demonyms", where),
					strings(row, "capitals", where), strings(row, "fips", where)));
		}
		return out;
	}

	/**
	 * reference/political-leaders.yml: a {@code leaders} list of {@code name}, {@code aliases}, {@code countries},
	 * {@code roles}, {@code wikidata} and an optional {@code party}.
	 */
	public List<Leader> parseLeaders(InputStream in, String source) {
		List<Leader> out = new ArrayList<>();
		for (Map<String, Object> row : rows(yaml.load(in), "leaders", source)) {
			String name = requiredString(row, "name", source);
			String where = source + " (" + name + ")";
			out.add(new Leader(name, strings(row, "aliases", where), strings(row, "countries", where),
					strings(row, "roles", where), requiredString(row, "wikidata", where), optionalString(row, "party")));
		}
		return out;
	}

	/** reference/government-types.yml: a {@code governments} list of {@code iso}, {@code type} and an optional {@code full}. */
	public GovernmentTypes parseGovernmentTypes(InputStream in, String source) {
		Map<String, GovernmentTypes.GovernmentType> byIso = new LinkedHashMap<>();
		for (Map<String, Object> row : rows(yaml.load(in), "governments", source)) {
			String iso = requiredString(row, "iso", source);
			String where = source + " (" + iso + ")";
			byIso.put(iso, new GovernmentTypes.GovernmentType(requiredString(row, "type", where), optionalString(row, "full")));
		}
		return new GovernmentTypes(byIso);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object node, String source) {
		if (node instanceof Map<?, ?> map) {
			return (Map<String, Object>) map;
		}
		throw new IllegalArgumentException(source + ": expected a YAML mapping");
	}

	private static List<Map<String, Object>> rows(Object rootNode, String key, String source) {
		Object list = asMap(rootNode, source).get(key);
		if (!(list instanceof List<?> items)) {
			throw new IllegalArgumentException(source + ": missing list '" + key + "'");
		}
		List<Map<String, Object>> out = new ArrayList<>();
		for (Object item : items) {
			out.add(asMap(item, source));
		}
		return out;
	}

	private static String requiredString(Map<String, Object> map, String key, String source) {
		Object value = map.get(key);
		if (value == null || value.toString().isBlank()) {
			throw new IllegalArgumentException(source + ": missing '" + key + "'");
		}
		return value.toString();
	}

	/** The value, or null when it's missing or blank. */
	private static String optionalString(Map<String, Object> map, String key) {
		Object value = map.get(key);
		return value == null || value.toString().isBlank() ? null : value.toString();
	}

	private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
		Object value = map.get(key);
		return value == null ? fallback : Boolean.parseBoolean(value.toString());
	}

	private static List<String> strings(Map<String, Object> map, String key, String source) {
		Object value = map.get(key);
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> items)) {
			throw new IllegalArgumentException(source + ": '" + key + "' must be a list");
		}
		List<String> out = new ArrayList<>();
		for (Object item : items) {
			if (item != null && !item.toString().isBlank()) {
				out.add(item.toString());
			}
		}
		return out;
	}
}
