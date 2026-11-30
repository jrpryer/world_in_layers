import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Regenerates the classifier's reference lists from Wikidata:
 *
 *   src/main/resources/reference/countries.yml          sovereign states, their names and demonyms
 *   src/main/resources/reference/political-leaders.yml  current heads of state and government
 *
 * Run from the repository root (needs only a JDK, no build):
 *
 *   java scripts/RefreshReferenceLists.java
 *
 * Both files are overwritten. Make lasting corrections in the EXTRA_* and SKIP_* tables below, then re-run,
 * so the fixes survive the next refresh. Review the git diff before committing the new lists.
 */
public class RefreshReferenceLists {

	static final String ENDPOINT = "https://query.wikidata.org/sparql";
	static final String USER_AGENT = "reference-list-refresher/0.1 (Java HttpClient)";
	static final Path OUT_DIR = Path.of("src", "main", "resources", "reference");

	/** Display names where Wikidata's English label isn't what people expect to see. */
	static final Map<String, String> DISPLAY_NAMES = Map.ofEntries(
			Map.entry("CN", "China"),
			Map.entry("CD", "DR Congo"),
			Map.entry("CG", "Republic of the Congo"),
			Map.entry("KP", "North Korea"),
			Map.entry("KR", "South Korea"),
			Map.entry("NL", "Netherlands"),
			Map.entry("VA", "Vatican City"));

	/** Extra names headlines use that Wikidata's English label doesn't cover. Keyed by ISO code. */
	static final Map<String, List<String>> EXTRA_NAMES = Map.ofEntries(
			Map.entry("CN", List.of("China", "PRC")),
			Map.entry("US", List.of("United States of America", "U.S.", "US", "USA", "U.S.A.")),
			Map.entry("GB", List.of("United Kingdom", "UK", "U.K.", "Britain", "Great Britain")),
			Map.entry("AE", List.of("UAE", "U.A.E.")),
			Map.entry("CD", List.of("DR Congo", "DRC", "Congo-Kinshasa")),
			Map.entry("CG", List.of("Congo-Brazzaville")),
			Map.entry("CI", List.of("Ivory Coast", "Côte d'Ivoire")),
			Map.entry("CZ", List.of("Czechia", "Czech Republic")),
			Map.entry("KP", List.of("North Korea", "DPRK")),
			Map.entry("KR", List.of("South Korea")),
			Map.entry("MM", List.of("Myanmar", "Burma")),
			Map.entry("NL", List.of("Netherlands", "Holland")),
			Map.entry("PS", List.of("Palestine")),
			Map.entry("RU", List.of("Russia")),
			Map.entry("SZ", List.of("Eswatini", "Swaziland")),
			Map.entry("TR", List.of("Turkey", "Türkiye")),
			Map.entry("VA", List.of("Vatican City", "Holy See")));

	/** Extra demonyms. */
	static final Map<String, List<String>> EXTRA_DEMONYMS = Map.ofEntries(
			Map.entry("GB", List.of("British")),
			Map.entry("US", List.of("American")),
			Map.entry("KP", List.of("North Korean")),
			Map.entry("KR", List.of("South Korean")));

	/**
	 * Demonyms to leave out. (Any name or demonym that two countries share, e.g. "Dominican", is dropped
	 * automatically, because it can't tell the classifier which country is meant.)
	 */
	static final Set<String> SKIP_DEMONYMS = Set.of("Korean", "Congolese", "Guinean");

	/**
	 * Short names (family names) not to match on their own: very common surnames, ones that are also
	 * ordinary words or place names, and Wikidata oddities. The leader's full name is still matched.
	 * Tune this list from the QA screen's disagreement report.
	 */
	static final Set<String> SKIP_ALIASES = Set.of(
			// Wikidata oddities and particles
			"of Belgium", "da Silva", "Ould",
			// also a country, a word or a well-known group
			"Montenegro", "Magyar", "Friday", "Boko", "Rama", "Salam",
			// very common surnames or first names
			"Kim", "Lee", "Li", "Han", "Wong", "Lai", "Tô", "Phạm", "Swe", "Ahmed", "Hassan", "Hasan", "Rahman",
			"Bah", "Martin", "Mitchell", "Davis", "Browne", "Burton", "Mason", "Pierre", "Dan", "Paz", "Pavel",
			"Michal", "Haas", "Levy", "Connolly", "Serrano", "Fernández", "Sánchez", "Carvalho", "Neves",
			"Ortega", "Faye", "Heine");

	public static void main(String[] args) throws Exception {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
		Files.createDirectories(OUT_DIR);
		String today = LocalDate.now().toString();

		Map<String, CountryRow> countries = loadCountries(http);
		Path countriesFile = OUT_DIR.resolve("countries.yml");
		Files.writeString(countriesFile, countriesYaml(countries, today), StandardCharsets.UTF_8);
		System.out.println("Wrote " + countries.size() + " countries to " + countriesFile);

		List<LeaderRow> leaders = loadLeaders(http, countries.keySet());
		Path leadersFile = OUT_DIR.resolve("political-leaders.yml");
		Files.writeString(leadersFile, leadersYaml(leaders, today), StandardCharsets.UTF_8);
		System.out.println("Wrote " + leaders.size() + " leaders to " + leadersFile);
	}

	// ---------------------------------------------------------------- countries

	/**
	 * Capital names too ambiguous to locate a news story by (they are also common place or person names
	 * elsewhere). Only used for locating stories, never for the Global/Regional classification.
	 */
	static final Set<String> SKIP_CAPITALS = Set.of("Victoria", "Kingston", "Georgetown", "San José", "Saint John's",
			"Castries", "Roseau", "Saint George's", "Basseterre", "Palikir", "Melekeok", "Ngerulmud");

	/** Capital names headlines use that differ from Wikidata's label (e.g. "City of Brussels"). */
	static final Map<String, List<String>> EXTRA_CAPITALS = Map.ofEntries(
			Map.entry("BE", List.of("Brussels")),
			Map.entry("US", List.of("Washington, D.C.")),
			Map.entry("KR", List.of("Seoul")),
			Map.entry("KP", List.of("Pyongyang")));

	/** FIPS 10-4 codes Wikidata lacks. GDELT splits Palestine into the West Bank (WE) and Gaza Strip (GZ). */
	static final Map<String, List<String>> EXTRA_FIPS = Map.ofEntries(
			Map.entry("NL", List.of("NL")),
			Map.entry("PS", List.of("WE", "GZ")));

	record CountryRow(String iso, Set<String> labels, Set<String> demonyms, Set<String> capitals, Set<String> fips) {
		String displayName() {
			return DISPLAY_NAMES.getOrDefault(iso, labels.iterator().next());
		}
	}

	static Map<String, CountryRow> loadCountries(HttpClient http) throws IOException, InterruptedException {
		// P901 = FIPS 10-4 code (GDELT still uses these); P36 = current capital (no end date).
		String query = """
				SELECT ?iso ?label
				       (GROUP_CONCAT(DISTINCT ?demonym; separator="|") AS ?demonyms)
				       (GROUP_CONCAT(DISTINCT ?fipsCode; separator="|") AS ?fips)
				       (GROUP_CONCAT(DISTINCT ?capitalName; separator="|") AS ?capitals) WHERE {
				  ?country wdt:P31 wd:Q3624078 ;
				           wdt:P297 ?iso ;
				           rdfs:label ?label .
				  FILTER(LANG(?label) = "en")
				  FILTER NOT EXISTS { ?country wdt:P576 ?dissolved }
				  OPTIONAL { ?country wdt:P1549 ?demonym . FILTER(LANG(?demonym) = "en") }
				  OPTIONAL { ?country wdt:P901 ?fipsCode }
				  OPTIONAL {
				    ?country p:P36 ?capitalStatement .
				    ?capitalStatement ps:P36 ?capital .
				    FILTER NOT EXISTS { ?capitalStatement pq:P582 ?capitalEnded }
				    OPTIONAL { ?capital rdfs:label ?capitalEn . FILTER(LANG(?capitalEn) = "en") }
				    OPTIONAL { ?capital rdfs:label ?capitalMul . FILTER(LANG(?capitalMul) = "mul") }
				  }
				  BIND(COALESCE(?capitalEn, ?capitalMul) AS ?capitalName)
				}
				GROUP BY ?iso ?label
				ORDER BY ?iso
				""";
		Map<String, CountryRow> byIso = new TreeMap<>();
		for (Map<String, String> row : sparql(http, query)) {
			String iso = row.get("iso").toUpperCase();
			CountryRow country = byIso.computeIfAbsent(iso, k -> new CountryRow(k, new LinkedHashSet<>(), new LinkedHashSet<>(),
					new LinkedHashSet<>(), new LinkedHashSet<>()));
			country.labels().add(row.get("label"));
			for (String demonym : row.getOrDefault("demonyms", "").split("\\|")) {
				String d = demonym.strip();
				boolean capitalised = !d.isEmpty() && Character.isUpperCase(d.charAt(0));
				if (capitalised && !SKIP_DEMONYMS.contains(d) && !country.labels().contains(d)) {
					country.demonyms().add(d);
				}
			}
			for (String code : row.getOrDefault("fips", "").split("\\|")) {
				if (code.strip().matches("[A-Z]{2}")) {
					country.fips().add(code.strip());
				}
			}
			for (String capital : row.getOrDefault("capitals", "").split("\\|")) {
				String c = capital.strip();
				if (!c.isEmpty() && !c.matches("Q\\d+") && !SKIP_CAPITALS.contains(c)) {
					country.capitals().add(c);
				}
			}
		}
		EXTRA_CAPITALS.forEach((iso, names) -> {
			if (byIso.containsKey(iso)) {
				byIso.get(iso).capitals().addAll(names);
			}
		});
		EXTRA_FIPS.forEach((iso, codes) -> {
			if (byIso.containsKey(iso)) {
				byIso.get(iso).fips().addAll(codes);
			}
		});
		EXTRA_NAMES.forEach((iso, names) -> {
			if (byIso.containsKey(iso)) {
				byIso.get(iso).labels().addAll(names);
			}
		});
		EXTRA_DEMONYMS.forEach((iso, names) -> {
			if (byIso.containsKey(iso)) {
				byIso.get(iso).demonyms().addAll(names);
			}
		});

		// A word used by two countries can't say which one is meant, so drop it from both.
		Map<String, Set<String>> owners = new TreeMap<>();
		for (CountryRow c : byIso.values()) {
			for (String word : c.labels()) {
				owners.computeIfAbsent(word, k -> new LinkedHashSet<>()).add(c.iso());
			}
			for (String word : c.demonyms()) {
				owners.computeIfAbsent(word, k -> new LinkedHashSet<>()).add(c.iso());
			}
			for (String word : c.capitals()) {
				owners.computeIfAbsent(word, k -> new LinkedHashSet<>()).add(c.iso());
			}
		}
		owners.forEach((word, isos) -> {
			if (isos.size() > 1) {
				System.out.println("Dropping '" + word + "' (shared by " + isos + ")");
				for (String iso : isos) {
					CountryRow c = byIso.get(iso);
					if (c.labels().size() > 1) {
						c.labels().remove(word);
					}
					c.demonyms().remove(word);
					c.capitals().remove(word);
				}
			}
		});
		return byIso;
	}

	static String countriesYaml(Map<String, CountryRow> countries, String today) {
		StringBuilder out = new StringBuilder(header("sovereign states", today));
		out.append("countries:\n");
		for (CountryRow c : countries.values()) {
			out.append("  - iso: ").append(q(c.iso())).append('\n');
			out.append("    name: ").append(q(c.displayName())).append('\n');
			out.append("    names: ").append(list(c.labels())).append('\n');
			out.append("    demonyms: ").append(list(c.demonyms())).append('\n');
			out.append("    capitals: ").append(list(c.capitals())).append('\n');
			out.append("    fips: ").append(list(c.fips())).append('\n');
		}
		return out.toString();
	}

	// ---------------------------------------------------------------- leaders

	record LeaderRow(String wikidata, String name, Set<String> aliases, Set<String> countries, Set<String> roles) {
	}

	static List<LeaderRow> loadLeaders(HttpClient http, Set<String> knownIsos) throws IOException, InterruptedException {
		// Current = no end date (P582) and not deprecated. Where a country marks one statement "preferred",
		// only the preferred one is kept, which filters out predecessors whose end date was never entered.
		// The optimizer hint keeps the written join order. Without it Wikidata starts from "every human" and times out.
		String query = """
				SELECT ?iso ?person ?personLabel ?role ?rank ?familyLabel WHERE {
				  hint:Query hint:optimizer "None" .
				  ?country wdt:P31 wd:Q3624078 ; wdt:P297 ?iso .
				  { ?country p:P35 ?st . ?st ps:P35 ?person . BIND("head_of_state" AS ?role) }
				  UNION
				  { ?country p:P6 ?st . ?st ps:P6 ?person . BIND("head_of_government" AS ?role) }
				  ?st wikibase:rank ?rank .
				  FILTER NOT EXISTS { ?st pq:P582 ?ended }
				  ?person wdt:P31 wd:Q5 .
				  # Many names now live only in Wikidata's language-neutral "mul" label, so fall back to it.
				  OPTIONAL { ?person rdfs:label ?enName . FILTER(LANG(?enName) = "en") }
				  OPTIONAL { ?person rdfs:label ?mulName . FILTER(LANG(?mulName) = "mul") }
				  BIND(COALESCE(?enName, ?mulName) AS ?personLabel)
				  FILTER(BOUND(?personLabel))
				  OPTIONAL {
				    ?person wdt:P734 ?family .
				    OPTIONAL { ?family rdfs:label ?enFamily . FILTER(LANG(?enFamily) = "en") }
				    OPTIONAL { ?family rdfs:label ?mulFamily . FILTER(LANG(?mulFamily) = "mul") }
				  }
				  BIND(COALESCE(?enFamily, ?mulFamily) AS ?familyLabel)
				}
				""";
		List<Map<String, String>> rows = new ArrayList<>(sparql(http, query));
		rows.removeIf(row -> row.get("rank").endsWith("DeprecatedRank"));

		Set<String> hasPreferred = new LinkedHashSet<>();
		for (Map<String, String> row : rows) {
			if (row.get("rank").endsWith("PreferredRank")) {
				hasPreferred.add(row.get("iso").toUpperCase() + "|" + row.get("role"));
			}
		}

		Map<String, LeaderRow> byPerson = new LinkedHashMap<>();
		for (Map<String, String> row : rows) {
			String iso = row.get("iso").toUpperCase();
			String slot = iso + "|" + row.get("role");
			boolean preferred = row.get("rank").endsWith("PreferredRank");
			String name = row.get("personLabel");
			String id = row.get("person").substring(row.get("person").lastIndexOf('/') + 1);
			if (!knownIsos.contains(iso) || (hasPreferred.contains(slot) && !preferred) || name.equals(id)) {
				continue; // unknown country, outdated statement, or no English name
			}
			LeaderRow leader = byPerson.computeIfAbsent(id,
					k -> new LeaderRow(k, name, new LinkedHashSet<>(), new LinkedHashSet<>(), new LinkedHashSet<>()));
			leader.countries().add(iso);
			leader.roles().add(row.get("role"));
			// Wikidata's family-name item is sometimes a romanisation the person isn't known by
			// (Lawrence Wong -> "Huang"), so only use it when it really appears in their English name.
			String family = row.getOrDefault("familyLabel", "").strip();
			boolean inName = !family.isEmpty() && (" " + name + " ").contains(" " + family + " ");
			if (inName && !family.equals(name) && !SKIP_ALIASES.contains(family)) {
				leader.aliases().add(family);
			}
		}
		List<LeaderRow> leaders = new ArrayList<>(byPerson.values());
		leaders.sort(Comparator.comparing((LeaderRow l) -> l.countries().iterator().next()).thenComparing(LeaderRow::name));
		return leaders;
	}

	static String leadersYaml(List<LeaderRow> leaders, String today) {
		StringBuilder out = new StringBuilder(header("current heads of state and government", today));
		out.append("leaders:\n");
		for (LeaderRow l : leaders) {
			out.append("  - name: ").append(q(l.name())).append('\n');
			out.append("    aliases: ").append(list(l.aliases())).append('\n');
			out.append("    countries: ").append(list(l.countries())).append('\n');
			out.append("    roles: ").append(list(l.roles())).append('\n');
			out.append("    wikidata: ").append(q(l.wikidata())).append('\n');
		}
		return out.toString();
	}

	// ---------------------------------------------------------------- helpers

	static String header(String what, String today) {
		return "# GENERATED by scripts/RefreshReferenceLists.java from Wikidata on " + today + ": " + what + ".\n"
				+ "# Do not edit by hand. Put corrections in the script's EXTRA_* / SKIP_* tables and re-run it.\n\n";
	}

	static String q(String s) {
		return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	static String list(Iterable<String> items) {
		List<String> quoted = new ArrayList<>();
		items.forEach(s -> quoted.add(q(s)));
		return "[" + String.join(", ", quoted) + "]";
	}

	/** Runs a SPARQL query and returns rows keyed by column name (CSV results). */
	static List<Map<String, String>> sparql(HttpClient http, String query) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(ENDPOINT + "?query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)))
				.header("Accept", "text/csv")
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(90))
				.GET().build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		for (int attempt = 2; attempt <= 3 && response.statusCode() >= 500; attempt++) {
			System.out.println("Wikidata returned HTTP " + response.statusCode() + ", retrying (attempt " + attempt + " of 3)...");
			Thread.sleep(5000L * attempt);
			response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		if (response.statusCode() != 200) {
			throw new IOException("Wikidata returned HTTP " + response.statusCode() + ": "
					+ response.body().substring(0, Math.min(500, response.body().length())));
		}
		List<List<String>> records = parseCsv(response.body());
		List<String> columns = records.get(0);
		List<Map<String, String>> rows = new ArrayList<>();
		for (List<String> record : records.subList(1, records.size())) {
			Map<String, String> row = new LinkedHashMap<>();
			for (int i = 0; i < columns.size() && i < record.size(); i++) {
				row.put(columns.get(i), record.get(i));
			}
			rows.add(row);
		}
		return rows;
	}

	/** Minimal RFC 4180 CSV parser: quoted fields, doubled quotes, newlines inside quotes. */
	static List<List<String>> parseCsv(String text) {
		List<List<String>> records = new ArrayList<>();
		List<String> record = new ArrayList<>();
		StringBuilder field = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
					field.append('"');
					i++;
				}
				else if (c == '"') {
					quoted = false;
				}
				else {
					field.append(c);
				}
			}
			else if (c == '"') {
				quoted = true;
			}
			else if (c == ',') {
				record.add(field.toString());
				field.setLength(0);
			}
			else if (c == '\n' || c == '\r') {
				if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
					i++;
				}
				record.add(field.toString());
				field.setLength(0);
				records.add(record);
				record = new ArrayList<>();
			}
			else {
				field.append(c);
			}
		}
		if (field.length() > 0 || !record.isEmpty()) {
			record.add(field.toString());
			records.add(record);
		}
		return records;
	}
}
