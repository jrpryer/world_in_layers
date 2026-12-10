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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regenerates the reference lists:
 *
 *   src/main/resources/reference/countries.yml          sovereign states, their names and demonyms (Wikidata)
 *   src/main/resources/reference/political-leaders.yml  current heads of state and government, with their
 *                                                       party (Wikidata)
 *   src/main/resources/reference/government-types.yml   each country's form of government (CIA World Factbook)
 *
 * Run from the repository root (needs only a JDK, no build):
 *
 *   java scripts/RefreshReferenceLists.java              countries and leaders
 *   java scripts/RefreshReferenceLists.java government   government types only (the Factbook no longer
 *                                                        changes, so this rarely needs re-running)
 *
 * The files are overwritten. Make lasting corrections in the EXTRA_*, SKIP_*, PARTY_PICKS and GOVERNMENT_FIXES
 * tables below, then re-run, so the fixes survive the next refresh. Review the git diff before committing the
 * new lists.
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
		if (args.length > 0 && args[0].equals("government")) {
			Map<String, String> governments = loadGovernments(http, countries);
			Path governmentsFile = OUT_DIR.resolve("government-types.yml");
			Files.writeString(governmentsFile, governmentsYaml(governments, today), StandardCharsets.UTF_8);
			System.out.println("Wrote " + governments.size() + " government types to " + governmentsFile);
			return;
		}
		Path countriesFile = OUT_DIR.resolve("countries.yml");
		Files.writeString(countriesFile, countriesYaml(countries, today), StandardCharsets.UTF_8);
		System.out.println("Wrote " + countries.size() + " countries to " + countriesFile);

		List<LeaderRow> leaders = loadLeaders(http, countries.keySet());
		Map<String, String> parties = loadParties(http, leaders, today);
		Path leadersFile = OUT_DIR.resolve("political-leaders.yml");
		Files.writeString(leadersFile, leadersYaml(leaders, parties, today), StandardCharsets.UTF_8);
		System.out.println("Wrote " + leaders.size() + " leaders (" + parties.size() + " with a party) to " + leadersFile);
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
				           wdt:P297 ?iso .
				  # Some names now live only in the language-neutral "mul" label (Angola since late 2026), so fall back to it.
				  OPTIONAL { ?country rdfs:label ?enLabel . FILTER(LANG(?enLabel) = "en") }
				  OPTIONAL { ?country rdfs:label ?mulLabel . FILTER(LANG(?mulLabel) = "mul") }
				  BIND(COALESCE(?enLabel, ?mulLabel) AS ?label)
				  FILTER(BOUND(?label))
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

	static String leadersYaml(List<LeaderRow> leaders, Map<String, String> parties, String today) {
		StringBuilder out = new StringBuilder(header("current heads of state and government, with their party", today));
		out.append("leaders:\n");
		for (LeaderRow l : leaders) {
			out.append("  - name: ").append(q(l.name())).append('\n');
			out.append("    aliases: ").append(list(l.aliases())).append('\n');
			out.append("    countries: ").append(list(l.countries())).append('\n');
			out.append("    roles: ").append(list(l.roles())).append('\n');
			out.append("    wikidata: ").append(q(l.wikidata())).append('\n');
			if (parties.containsKey(l.wikidata())) {
				out.append("    party: ").append(q(parties.get(l.wikidata()))).append('\n');
			}
		}
		return out.toString();
	}

	// ---------------------------------------------------------------- parties

	/** Wikidata's "independent politician", given as a party. Shown as "Independent". */
	static final String INDEPENDENT = "Q327591";

	/**
	 * Which party to show where Wikidata lists several current ones and the rules in loadParties can't choose
	 * (no preferred rank, no start dates). Keyed by the leader's Wikidata id. The value must be one of the
	 * party labels Wikidata gives for that leader, so a pick never adds a party Wikidata doesn't have.
	 * Leaders left ambiguous get no party, and the run lists them.
	 */
	static final Map<String, String> PARTY_PICKS = Map.ofEntries(
			Map.entry("Q11509", "National Congress for Timorese Reconstruction"), // Xanana Gusmão founded and leads it
			Map.entry("Q19946921", "Broad Front"), // Yamandú Orsi: his MPP is a faction inside the Broad Front
			Map.entry("Q269909", "Labour Party"), // Andy Burnham sits as Labour Co-operative
			Map.entry("Q297825", "Democratic Front"), // Željko Komšić founded it after leaving the SDP
			Map.entry("Q4777855", "National People's Power"), // Anura Kumara Dissanayake: the alliance that governs
			Map.entry("Q981549", "People's Alliance")); // Sitiveni Rabuka founded it in 2020

	record PartyCandidate(String party, String label, boolean preferred, String start) {
	}

	/**
	 * Each leader's current party (keyed by the leader's Wikidata id), as its English label. Current means no
	 * end date, not deprecated, and in a party that hasn't been dissolved. Where several remain, a "preferred"
	 * statement wins, then a real party over "independent politician", then the latest start date, then
	 * PARTY_PICKS. Monarchs and others with no party are simply left out.
	 */
	static Map<String, String> loadParties(HttpClient http, List<LeaderRow> leaders, String today)
			throws IOException, InterruptedException {
		StringBuilder ids = new StringBuilder();
		for (LeaderRow l : leaders) {
			ids.append(" wd:").append(l.wikidata());
		}
		String query = """
				SELECT ?person ?party ?partyLabel ?rank ?start ?dissolved WHERE {
				  VALUES ?person {%s }
				  ?person p:P102 ?st . ?st ps:P102 ?party ; wikibase:rank ?rank .
				  FILTER NOT EXISTS { ?st pq:P582 ?ended }
				  OPTIONAL { ?st pq:P580 ?start }
				  OPTIONAL { ?party wdt:P576 ?dissolved }
				  OPTIONAL { ?party rdfs:label ?enName . FILTER(LANG(?enName) = "en") }
				  OPTIONAL { ?party rdfs:label ?mulName . FILTER(LANG(?mulName) = "mul") }
				  BIND(COALESCE(?enName, ?mulName) AS ?partyLabel)
				  FILTER(BOUND(?partyLabel))
				}
				""".formatted(ids);
		Map<String, Map<String, PartyCandidate>> byPerson = new HashMap<>();
		Set<String> dissolved = new HashSet<>();
		for (Map<String, String> row : sparql(http, query)) {
			if (row.get("rank").endsWith("DeprecatedRank")) {
				continue;
			}
			String party = entityId(row.get("party"));
			String ended = row.getOrDefault("dissolved", "");
			if (!ended.isEmpty() && ended.compareTo(today) <= 0) {
				dissolved.add(party);
			}
			// one row per start date or dissolution date, so the same membership can come back more than once
			PartyCandidate found = new PartyCandidate(party, row.get("partyLabel"),
					row.get("rank").endsWith("PreferredRank"), row.getOrDefault("start", ""));
			byPerson.computeIfAbsent(entityId(row.get("person")), k -> new LinkedHashMap<>()).merge(party, found,
					(a, b) -> new PartyCandidate(party, a.label(), a.preferred() || b.preferred(),
							a.start().compareTo(b.start()) >= 0 ? a.start() : b.start()));
		}

		Map<String, String> parties = new LinkedHashMap<>();
		for (LeaderRow leader : leaders) {
			List<PartyCandidate> left = new ArrayList<>(byPerson.getOrDefault(leader.wikidata(), Map.of()).values());
			left.removeIf(c -> dissolved.contains(c.party()));
			if (left.stream().anyMatch(PartyCandidate::preferred)) {
				left.removeIf(c -> !c.preferred());
			}
			if (left.stream().anyMatch(c -> !c.party().equals(INDEPENDENT))) {
				left.removeIf(c -> c.party().equals(INDEPENDENT));
			}
			String latest = left.stream().map(PartyCandidate::start).max(Comparator.naturalOrder()).orElse("");
			if (left.size() > 1 && !latest.isEmpty()) {
				left.removeIf(c -> !c.start().equals(latest));
			}
			String pick = PARTY_PICKS.get(leader.wikidata());
			if (left.size() > 1 && pick != null) {
				List<PartyCandidate> picked = left.stream().filter(c -> c.label().equals(pick)).toList();
				if (picked.isEmpty()) {
					System.out.println("PARTY_PICKS has \"" + pick + "\" for " + leader.name()
							+ ", but Wikidata no longer lists it for them; update the pick.");
				}
				else {
					left = new ArrayList<>(picked);
				}
			}
			if (left.size() == 1) {
				PartyCandidate party = left.get(0);
				parties.put(leader.wikidata(), party.party().equals(INDEPENDENT) ? "Independent" : party.label());
			}
			else if (left.size() > 1) {
				System.out.println("No party shown for " + leader.name() + " (" + leader.wikidata() + "): Wikidata lists "
						+ left.stream().map(PartyCandidate::label).toList() + ". Add a PARTY_PICKS entry to choose one.");
			}
		}
		return parties;
	}

	// ---------------------------------------------------------------- government types

	/**
	 * The CIA ended the World Factbook in February 2026; its last edition lives on in the factbook/factbook.json
	 * mirror (CC0), which files each country under a region folder by its FIPS 10-4 code (France: europe/fr.json).
	 */
	static final String FACTBOOK_FILES = "https://raw.githubusercontent.com/factbook/factbook.json/master/";
	static final String FACTBOOK_TREE = "https://api.github.com/repos/factbook/factbook.json/git/trees/master?recursive=1";

	/** Where a government has changed since the Factbook's last edition. Keyed by ISO code; lower case like the Factbook. */
	static final Map<String, String> GOVERNMENT_FIXES = Map.of();

	static final Pattern FACTBOOK_PATH = Pattern.compile("\"path\"\\s*:\\s*\"([a-z-]+/([a-z]{2})\\.json)\"");
	static final Pattern GOVERNMENT_TYPE =
			Pattern.compile("\"Government type\"\\s*:\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

	/** ISO code -> the Factbook's "Government type", e.g. "constitutional federal republic". */
	static Map<String, String> loadGovernments(HttpClient http, Map<String, CountryRow> countries)
			throws IOException, InterruptedException {
		Map<String, String> pathByFips = new HashMap<>();
		Matcher paths = FACTBOOK_PATH.matcher(get(http, FACTBOOK_TREE));
		while (paths.find()) {
			pathByFips.put(paths.group(2).toUpperCase(), paths.group(1));
		}
		Map<String, String> byIso = new TreeMap<>();
		for (CountryRow country : countries.values()) {
			for (String fips : country.fips()) {
				String path = pathByFips.get(fips);
				Matcher type = path == null ? null : GOVERNMENT_TYPE.matcher(get(http, FACTBOOK_FILES + path));
				if (type != null && type.find()) {
					byIso.put(country.iso(), unescapeJson(type.group(1)).strip());
					break;
				}
			}
			if (!byIso.containsKey(country.iso()) && !GOVERNMENT_FIXES.containsKey(country.iso())) {
				System.out.println("No Factbook government type for " + country.iso() + " " + country.displayName()
						+ " (FIPS " + country.fips() + ")");
			}
		}
		byIso.putAll(GOVERNMENT_FIXES);
		return byIso;
	}

	/**
	 * Writes {@code type}, a short form for the card, and {@code full}, the Factbook's whole text, when they differ.
	 */
	static String governmentsYaml(Map<String, String> governments, String today) {
		StringBuilder out = new StringBuilder()
				.append("# GENERATED by scripts/RefreshReferenceLists.java (government) on ").append(today)
				.append(": each country's form of government,\n")
				.append("# from the CIA World Factbook's final edition (public domain; the CIA ended it in February 2026),\n")
				.append("# read from the factbook/factbook.json mirror (CC0). type is shortened for the card; full is the whole text.\n")
				.append("# Do not edit by hand. Put corrections in the script's GOVERNMENT_FIXES table and re-run it.\n\n")
				.append("governments:\n");
		governments.forEach((iso, text) -> {
			String full = text.replace("&nbsp;", " ").replaceAll("\\s+", " ").strip();
			String type = shortGovernment(full);
			out.append("  - iso: ").append(q(iso)).append('\n').append("    type: ").append(q(type)).append('\n');
			if (!type.equals(full)) {
				out.append("    full: ").append(q(full)).append('\n');
			}
		});
		return out.toString();
	}

	/**
	 * The Factbook's main clause, without asides in brackets, plus any short qualifier after it:
	 * "presidential republic; highly authoritarian" stays whole, while notes and longer explanations
	 * ("the two princes are the President of France and...") are left to the full text.
	 */
	static String shortGovernment(String full) {
		String[] clauses = full.replaceAll("\\s*\\([^)]*\\)", "").split("\\s*;\\s*");
		List<String> kept = new ArrayList<>(List.of(clauses[0].strip()));
		for (int i = 1; i < clauses.length; i++) {
			String clause = clauses[i].strip();
			if (!clause.startsWith("note") && clause.split(" ").length <= 3) {
				kept.add(clause);
			}
		}
		return String.join("; ", kept);
	}

	/** Decodes a JSON string's escapes (\" \\ \/ \n \t \\uXXXX). */
	static String unescapeJson(String s) {
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c != '\\' || i + 1 == s.length()) {
				out.append(c);
				continue;
			}
			char next = s.charAt(++i);
			switch (next) {
				case 'n' -> out.append('\n');
				case 't' -> out.append('\t');
				case 'r' -> out.append('\r');
				case 'b' -> out.append('\b');
				case 'f' -> out.append('\f');
				case 'u' -> {
					out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
					i += 4;
				}
				default -> out.append(next); // \" \\ \/
			}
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

	/** "http://www.wikidata.org/entity/Q22686" -> "Q22686" */
	static String entityId(String uri) {
		return uri.substring(uri.lastIndexOf('/') + 1);
	}

	/** A plain GET, as text. */
	static String get(HttpClient http, String url) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(60))
				.GET().build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() != 200) {
			throw new IOException(url + " returned HTTP " + response.statusCode());
		}
		return response.body();
	}

	/**
	 * Runs a SPARQL query and returns rows keyed by column name (CSV results). Sent as a form POST, because
	 * the party query lists every leader and would make too long a URL.
	 */
	static List<Map<String, String>> sparql(HttpClient http, String query) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(ENDPOINT))
				.header("Accept", "text/csv")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(90))
				.POST(HttpRequest.BodyPublishers.ofString("query=" + URLEncoder.encode(query, StandardCharsets.UTF_8)))
				.build();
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
