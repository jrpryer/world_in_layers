import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Downloads and trims the map's static source data. Run from the repository root (needs only a JDK):
 *
 *   java scripts/PrepareMapData.java            (everything)
 *   java scripts/PrepareMapData.java borders    (country shapes only)
 *   java scripts/PrepareMapData.java languages  (languages only)
 *   java scripts/PrepareMapData.java currencies (currencies only)
 *   java scripts/PrepareMapData.java places     (subdivisions + the search index; needs the borders first)
 *
 * Outputs:
 *   src/main/resources/static/data/countries-110m.json   Natural Earth 1:110m countries (world view)
 *   src/main/resources/static/data/countries-50m.json    Natural Earth 1:50m countries (zoomed in)
 *   src/main/resources/data/territory-languages.yml      Unicode CLDR: languages spoken per country
 *   src/main/resources/data/currencies.yml               Unicode CLDR: currencies used per country, with dates
 *
 * Sources are pinned to a release so re-running gives the same files. Bump the versions below to update.
 *   Natural Earth: public domain. https://www.naturalearthdata.com/
 *   Unicode CLDR:  Unicode License v3. https://cldr.unicode.org/
 */
public class PrepareMapData {

	static final String NATURAL_EARTH_VERSION = "v5.1.2";
	static final String CLDR_RELEASE = "release-49";

	static final String NE_URL = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/" + NATURAL_EARTH_VERSION + "/geojson/";
	static final String CLDR_URL = "https://raw.githubusercontent.com/unicode-org/cldr/" + CLDR_RELEASE + "/common/";
	static final String USER_AGENT = "map-data-preparer/0.1 (Java HttpClient)";

	static final HttpClient HTTP = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(30))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();

	public static void main(String[] args) throws Exception {
		String what = args.length > 0 ? args[0] : "all";
		if (what.equals("all") || what.equals("borders")) {
			prepareBorders("ne_110m_admin_0_countries.geojson", "countries-110m.json", 2);
			prepareBorders("ne_50m_admin_0_countries.geojson", "countries-50m.json", 3);
		}
		if (what.equals("all") || what.equals("languages")) {
			prepareLanguages();
		}
		if (what.equals("all") || what.equals("currencies")) {
			prepareCurrencies();
		}
		if (what.equals("all") || what.equals("places")) {
			preparePlaces();
		}
		if (what.equals("all") || what.equals("flags")) {
			prepareFlags();
		}
		if (what.equals("all") || what.equals("timezones")) {
			prepareTimeZones();
		}
		if (what.equals("all") || what.equals("history")) {
			prepareHistoricalBorders();
		}
		if (what.equals("all") || what.equals("population")) {
			preparePopulation();
		}
		if (what.equals("all") || what.equals("events")) {
			prepareHistoryEvents();
		}
		if (what.equals("all") || what.equals("eruptions")) {
			prepareEruptions();
		}
		if (what.equals("all") || what.equals("storms")) {
			prepareStorms();
		}
		if (what.equals("all") || what.equals("airports")) {
			prepareAirports();
		}
		if (what.equals("all") || what.equals("travelfacts")) {
			prepareTravelFacts();
		}
		if (what.equals("all") || what.equals("relations")) {
			prepareRelations();
		}
	}

	// ------------------------------------------------------------------ country relations

	/**
	 * The groups the Relations layer knows: Wikidata id, short name, kind (military alliance, economic bloc or
	 * political group). Curated: Wikidata's memberships are uneven, and near-universal bodies (the UN, the WTO)
	 * say nothing about a relation. Ids checked against their labels on 2026-12-01.
	 */
	static final List<List<String>> RELATION_GROUPS = List.of(
			List.of("Q7184", "NATO", "military"), List.of("Q318693", "CSTO", "military"),
			List.of("Q108556886", "AUKUS", "military"), List.of("Q15978258", "Five Eyes", "military"),
			List.of("Q458", "European Union", "economic"), List.of("Q166546", "EFTA", "economic"), List.of("Q8932", "European Economic Area", "economic"),
			List.of("Q4264", "Mercosur", "economic"), List.of("Q7768", "ASEAN", "economic"), List.of("Q7795", "OPEC", "economic"),
			List.of("Q205995", "Caribbean Community", "economic"), List.of("Q193272", "ECOWAS", "economic"), List.of("Q471690", "Andean Community", "economic"),
			List.of("Q4173083", "Eurasian Economic Union", "economic"), List.of("Q243630", "BRICS", "economic"),
			List.of("Q217172", "Gulf Cooperation Council", "economic"), List.of("Q11523819", "RCEP", "economic"),
			List.of("Q170481", "APEC", "economic"), List.of("Q41550", "OECD", "economic"),
			List.of("Q7159", "African Union", "political"), List.of("Q7785", "Commonwealth of Nations", "political"),
			List.of("Q7172", "Arab League", "political"), List.of("Q7779", "CIS", "political"), List.of("Q8908", "Council of Europe", "political"),
			List.of("Q19771", "G20", "political"), List.of("Q1764511", "G7", "political"), List.of("Q485207", "Shanghai Cooperation Organisation", "political"),
			List.of("Q47543", "Organisation of Islamic Cooperation", "political"), List.of("Q81299", "OSCE", "political"),
			List.of("Q596850", "Organization of Turkic States", "political"), List.of("Q244323", "Visegrád Group", "political"),
			List.of("Q674182", "Arctic Council", "political"), List.of("Q0", "Quad", "military"));

	/** Members written out where Wikidata's list is incomplete or missing (checked 2026-12-01). */
	static final Map<String, List<String>> RELATION_MEMBERS = Map.of(
			"Q217172", List.of("SA", "AE", "QA", "KW", "BH", "OM"),
			"Q108556886", List.of("AU", "GB", "US"),
			"Q15978258", List.of("AU", "CA", "NZ", "GB", "US"),
			"Q0", List.of("US", "JP", "IN", "AU"));

	/**
	 * Writes src/main/resources/data/relations.json for the Relations layer, from Wikidata (CC0):
	 * <ul>
	 * <li>groups: [id, name, kind, member ISO codes] for the curated groups above;</li>
	 * <li>conflicts: [id, name, start year, "war" or "trade war", participant ISO codes] for wars, armed
	 * conflicts and trade wars started since 2000 with no end date, with articles in 20 or more Wikipedias
	 * (a guard against stubs, though Wikidata still lists some conflicts that have quietly ended).</li>
	 * </ul>
	 */
	static void prepareRelations() throws Exception {
		StringBuilder values = new StringBuilder();
		for (List<String> g : RELATION_GROUPS) {
			if (!RELATION_MEMBERS.containsKey(g.get(0))) {
				values.append(" wd:").append(g.get(0));
			}
		}
		Map<String, Set<String>> members = new LinkedHashMap<>();
		for (Map<String, String> r : sparql("SELECT ?org ?iso WHERE { VALUES ?org {" + values + " } ?c wdt:P463 ?org ; wdt:P297 ?iso . "
				+ "FILTER NOT EXISTS { ?c wdt:P576 ?gone } }")) {
			members.computeIfAbsent(qid(r.get("org")), k -> new java.util.TreeSet<>()).add(r.get("iso"));
		}
		List<Object> groups = new ArrayList<>();
		for (List<String> g : RELATION_GROUPS) {
			Set<String> isos = RELATION_MEMBERS.containsKey(g.get(0)) ? new java.util.TreeSet<>(RELATION_MEMBERS.get(g.get(0)))
					: members.getOrDefault(g.get(0), Set.of());
			if (isos.size() >= 2) {
				groups.add(List.of(g.get(0), g.get(1), g.get(2), new ArrayList<>(isos)));
			}
			else {
				System.out.println("  No members found for " + g.get(1) + "; left out");
			}
		}

		List<Object> conflicts = new ArrayList<>();
		for (Map<String, String> r : sparql("""
				SELECT ?w ?wLabel ?cls (MIN(YEAR(?start)) AS ?year) (GROUP_CONCAT(DISTINCT ?iso; separator=",") AS ?isos) WHERE {
				  VALUES ?cls { wd:Q198 wd:Q350604 wd:Q692412 }
				  ?w wdt:P31/wdt:P279? ?cls ; wdt:P580 ?start ; wikibase:sitelinks ?links .
				  FILTER(YEAR(?start) >= 2000 && YEAR(?start) <= YEAR(NOW()) && ?links >= 20)
				  FILTER NOT EXISTS { ?w wdt:P582 ?end }
				  ?w wdt:P710 ?p . ?p wdt:P297 ?iso . FILTER NOT EXISTS { ?p wdt:P576 ?gone }
				  SERVICE wikibase:label { bd:serviceParam wikibase:language "en". }
				} GROUP BY ?w ?wLabel ?cls""")) {
			String id = qid(r.get("w"));
			boolean tradeWar = r.get("cls").endsWith("Q692412");
			boolean seen = conflicts.stream().anyMatch(c -> ((List<?>) c).get(0).equals(id));
			if (!seen) {
				conflicts.add(List.of(id, r.get("wLabel"), Double.parseDouble(r.get("year")), tradeWar ? "trade war" : "war",
						List.of(r.get("isos").split(","))));
			}
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Wikidata (CC0), curated groups; fetched " + LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("groups", groups);
		out.put("conflicts", conflicts);
		Path target = Path.of("src", "main", "resources", "data", "relations.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %d groups and %d ongoing conflicts to %s (%,d KB)%n", groups.size(), conflicts.size(), target, Files.size(target) / 1024);
	}

	// ------------------------------------------------------------------ travel: facts for visitors

	/** Plug standards as Wikidata names them -> the IEC letters travellers know them by. */
	static final Map<String, String> PLUG_LETTERS = Map.ofEntries(
			Map.entry("NEMA 1-15", "A"), Map.entry("NEMA 5-15", "B"), Map.entry("Europlug", "C"), Map.entry("BS 546", "D"),
			Map.entry("CEE 7/5", "E"), Map.entry("CEE 7/4", "F"), Map.entry("Schuko", "F"), Map.entry("BS 1363", "G"),
			Map.entry("SI 32", "H"), Map.entry("AS/NZS 3112", "I"), Map.entry("SN 441011", "J"), Map.entry("Danish plug", "K"),
			Map.entry("CEI 23-50", "L"), Map.entry("NBR 14136", "N"), Map.entry("TIS 166-2549", "O"));

	/**
	 * Writes src/main/resources/data/travel-facts.json for the card's "Travel info": per country (ISO code), its
	 * plug types (as letters, "Type C"), mains voltage, which side of the road it drives on, emergency phone
	 * numbers and international calling code, from Wikidata (CC0).
	 */
	static void prepareTravelFacts() throws Exception {
		List<Map<String, String>> rows = sparql("""
				SELECT ?iso (GROUP_CONCAT(DISTINCT ?plugL; separator="|") AS ?plugs) (SAMPLE(?sideL) AS ?side)
				       (GROUP_CONCAT(DISTINCT ?emL; separator="|") AS ?emergency) (SAMPLE(?volt) AS ?voltage) (SAMPLE(?code) AS ?calling)
				WHERE {
				  ?c wdt:P297 ?iso .
				  FILTER NOT EXISTS { ?c wdt:P576 ?dissolved }
				  OPTIONAL { ?c wdt:P2853 ?plug . ?plug rdfs:label ?plugL FILTER(LANG(?plugL) = "en") }
				  OPTIONAL { ?c wdt:P1622 ?sd . ?sd rdfs:label ?sideL FILTER(LANG(?sideL) = "en") }
				  OPTIONAL { ?c wdt:P2852 ?em . ?em rdfs:label ?emL FILTER(LANG(?emL) = "en") }
				  OPTIONAL { ?c wdt:P2884 ?volt }
				  OPTIONAL { ?c wdt:P474 ?code }
				}
				GROUP BY ?iso""");
		Map<String, Object> countries = new TreeMap<>();
		for (Map<String, String> r : rows) {
			String iso = r.get("iso");
			if (iso == null || !iso.matches("[A-Z]{2}")) {
				continue;
			}
			Set<String> plugs = new java.util.TreeSet<>();
			for (String label : java.util.Objects.requireNonNullElse(r.get("plugs"), "").split("\\|")) {
				java.util.regex.Matcher type = java.util.regex.Pattern.compile("^Type ([A-O])\\b").matcher(label);
				String letter = type.find() ? type.group(1) : PLUG_LETTERS.get(label.strip());
				if (letter != null) {
					plugs.add(letter);
				}
			}
			List<String> emergency = new ArrayList<>();
			for (String n : java.util.Objects.requireNonNullElse(r.get("emergency"), "").split("\\|")) {
				if (n.matches("\\d{2,4}")) {
					emergency.add(n);
				}
			}
			// the general numbers first (112, 911, 999...), then the rest, shortest first
			emergency.sort(java.util.Comparator.comparing((String n) -> !List.of("112", "911", "999", "000", "111", "119").contains(n))
					.thenComparing(String::length).thenComparing(n -> n));
			String side = r.get("side");
			side = side == null ? null : side.contains("left") ? "left" : side.contains("right") ? "right" : null;
			Double voltage = null;
			try {
				voltage = r.get("voltage") == null ? null : (double) Math.round(Double.parseDouble(r.get("voltage")));
			}
			catch (NumberFormatException e) {
				// leave it out
			}
			List<Object> row = new ArrayList<>();
			row.add(new ArrayList<>(plugs));
			row.add(voltage);
			row.add(side);
			row.add(emergency.subList(0, Math.min(4, emergency.size())));
			row.add(r.get("calling"));
			countries.put(iso, row);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Wikidata (CC0), fetched " + LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("fields", List.of("plugs", "voltage", "drives", "emergency", "calling"));
		out.put("countries", countries);
		Path target = Path.of("src", "main", "resources", "data", "travel-facts.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote travel facts for %d countries to %s (%,d KB)%n", countries.size(), target, Files.size(target) / 1024);
	}

	// ------------------------------------------------------------------ travel: airports

	static final String OURAIRPORTS = "https://davidmegginson.github.io/ourairports-data/";

	/**
	 * Writes static/data/airports.json for the Airports layer, the airport card and search: every airport with
	 * scheduled passenger flights and an IATA code (about 4,000) from OurAirports (public domain). Each row:
	 * [icao, iata, name, size (L large, M medium, S small), lon, lat, elevation ft, country ISO, region code,
	 * city, Wikipedia URL, runways]. Runways are [ends ("04L/22R"), length ft, surface word], longest first,
	 * closed ones left out. "icao" is the ICAO code, or the GPS code / OurAirports ident where there's none.
	 */
	static void prepareAirports() throws Exception {
		Map<String, List<Object>> runways = new LinkedHashMap<>();
		List<String> runwayLines = download(OURAIRPORTS + "runways.csv").lines().toList();
		List<String> rh = csvRow(runwayLines.get(0));
		for (String line : runwayLines.subList(1, runwayLines.size())) {
			List<String> r = csvRow(line);
			if (r.size() < rh.size() || "1".equals(r.get(rh.indexOf("closed")))) {
				continue;
			}
			String ends = firstNonBlank(r.get(rh.indexOf("le_ident")), "?") + "/" + firstNonBlank(r.get(rh.indexOf("he_ident")), "?");
			runways.computeIfAbsent(r.get(rh.indexOf("airport_ref")), k -> new ArrayList<>())
					.add(java.util.Arrays.asList(ends.replace("/?", ""), numberOrNull(r.get(rh.indexOf("length_ft"))),
							surfaceWord(r.get(rh.indexOf("surface")))));
		}

		List<String> lines = download(OURAIRPORTS + "airports.csv").lines().toList();
		List<String> h = csvRow(lines.get(0));
		List<Object> airports = new ArrayList<>();
		for (String line : lines.subList(1, lines.size())) {
			List<String> a = csvRow(line);
			if (a.size() < h.size()) {
				continue;
			}
			String type = a.get(h.indexOf("type"));
			String size = switch (type) {
				case "large_airport" -> "L";
				case "medium_airport" -> "M";
				case "small_airport" -> "S";
				default -> null;
			};
			String iata = a.get(h.indexOf("iata_code")).strip();
			if (size == null || iata.isEmpty() || !"yes".equals(a.get(h.indexOf("scheduled_service")))) {
				continue;
			}
			List<Object> rw = new ArrayList<>(runways.getOrDefault(a.get(h.indexOf("id")), List.of()));
			rw.sort((x, y) -> Double.compare(lengthOf(y), lengthOf(x)));
			List<Object> row = new ArrayList<>();
			row.add(firstNonBlank(a.get(h.indexOf("icao_code")), a.get(h.indexOf("gps_code")), a.get(h.indexOf("ident"))));
			row.add(iata);
			row.add(a.get(h.indexOf("name")));
			row.add(size);
			row.add(round(Double.parseDouble(a.get(h.indexOf("longitude_deg"))), 4));
			row.add(round(Double.parseDouble(a.get(h.indexOf("latitude_deg"))), 4));
			row.add(numberOrNull(a.get(h.indexOf("elevation_ft"))));
			row.add(a.get(h.indexOf("iso_country")));
			row.add(a.get(h.indexOf("iso_region")));
			row.add(blankToNull(a.get(h.indexOf("municipality"))));
			row.add(blankToNull(a.get(h.indexOf("wikipedia_link"))));
			row.add(rw);
			airports.add(row);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "OurAirports (public domain), fetched " + LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("fields", List.of("icao", "iata", "name", "size", "lon", "lat", "elevationFt", "iso", "region", "city", "wikipedia", "runways"));
		out.put("airports", airports);
		Path target = Path.of("src", "main", "resources", "static", "data", "airports.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %,d airports to %s (%,d KB)%n", airports.size(), target, Files.size(target) / 1024);
	}

	/** A whole number from a CSV cell, or null when it's blank or not a number. */
	static Double numberOrNull(String cell) {
		int v = parseInt(cell);
		return v == Integer.MIN_VALUE ? null : (double) v;
	}

	static double lengthOf(Object runway) {
		Object length = ((List<?>) runway).get(1);
		return length == null ? 0 : (Double) length;
	}

	/** OurAirports' free-text runway surfaces ("ASP", "CONC-G", "Asphalt") as one plain word. */
	static String surfaceWord(String code) {
		String s = code.toUpperCase(Locale.ROOT);
		if (s.startsWith("ASP") || s.startsWith("BIT") || s.startsWith("PEM") || s.contains("ASPH")) {
			return "asphalt";
		}
		if (s.startsWith("CON") || s.startsWith("PCC")) {
			return "concrete";
		}
		if (s.startsWith("GRS") || s.startsWith("GRASS") || s.startsWith("TURF")) {
			return "grass";
		}
		if (s.startsWith("GRE") || s.startsWith("GRV") || s.startsWith("GRAVEL")) {
			return "gravel";
		}
		if (s.startsWith("DIRT") || s.startsWith("SAND") || s.startsWith("CLAY") || s.startsWith("LAT") || s.startsWith("SOIL") || s.startsWith("EARTH")) {
			return "unpaved";
		}
		if (s.startsWith("WAT")) {
			return "water";
		}
		if (s.startsWith("ICE") || s.startsWith("SNOW")) {
			return "ice/snow";
		}
		return s.isBlank() ? null : "other";
	}

	/** One CSV line split into cells, honouring "quoted, cells" and doubled "" quotes. */
	static List<String> csvRow(String line) {
		List<String> cells = new ArrayList<>();
		StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
					cell.append('"');
					i++;
				}
				else if (c == '"') {
					quoted = false;
				}
				else {
					cell.append(c);
				}
			}
			else if (c == '"') {
				quoted = true;
			}
			else if (c == ',') {
				cells.add(cell.toString());
				cell.setLength(0);
			}
			else {
				cell.append(c);
			}
		}
		cells.add(cell.toString());
		return cells;
	}

	// ------------------------------------------------------------------ hazards: volcanic eruptions

	static final String GVP_WFS = "https://webservices.volcano.si.edu/geoserver/GVP-VOTW/ows?service=WFS&version=1.0.0"
			+ "&request=GetFeature&outputFormat=application/json&typeName=GVP-VOTW:";

	/** Smithsonian country names that differ from Natural Earth's. */
	static final Map<String, String> GVP_COUNTRY_ALIASES = Map.ofEntries(
			Map.entry("United States", "US"), Map.entry("DR Congo", "CD"), Map.entry("Congo, DRC", "CD"),
			Map.entry("Cabo Verde", "CV"), Map.entry("Cape Verde", "CV"), Map.entry("Turkiye", "TR"), Map.entry("Turkey", "TR"),
			Map.entry("Saint Vincent and the Grenadines", "VC"), Map.entry("Saint Kitts and Nevis", "KN"),
			Map.entry("North Korea", "KP"), Map.entry("South Korea", "KR"), Map.entry("Solomon Islands", "SB"),
			Map.entry("Sao Tome and Principe", "ST"), Map.entry("Equatorial Guinea", "GQ"), Map.entry("Eswatini", "SZ"),
			Map.entry("Wallis and Futuna", "WF"), Map.entry("French Southern and Antarctic Lands", "TF"),
			Map.entry("Heard Island and McDonald Islands", "HM"), Map.entry("Saint Helena", "SH"), Map.entry("Svalbard", "NO"),
			Map.entry("Jan Mayen", "NO"), Map.entry("Bosnia and Herzegovina", "BA"), Map.entry("Montserrat", "MS"),
			Map.entry("Guadeloupe", "FR"), Map.entry("Martinique", "FR"), Map.entry("Reunion", "FR"), Map.entry("Mayotte", "FR"),
			Map.entry("Union of the Comoros", "KM"));

	/**
	 * Writes src/main/resources/data/eruptions.json for the Volcanic eruptions layer: every confirmed eruption
	 * since 1880 (plus older ones still going after 1900) from the Smithsonian Global Volcanism Program's
	 * Volcanoes of the World database, with the volcano's position, country, Volcanic Explosivity Index (VEI)
	 * and dates. GVP terms: free for non-commercial use with credit. Unknown months and days are widened (a
	 * start in an unknown month counts from 1 January, an end from 31 December), and "continuing" eruptions
	 * (end date marked ">") carry the date they were last reported active.
	 */
	@SuppressWarnings("unchecked")
	static void prepareEruptions() throws Exception {
		Map<String, String> isoByName = new LinkedHashMap<>();
		for (Object f : features(Path.of("src", "main", "resources", "static", "data", "countries-50m.json"))) {
			Map<String, Object> props = properties(f);
			if (str(props, "iso") != null) {
				isoByName.put(str(props, "name"), str(props, "iso"));
			}
		}
		isoByName.putAll(GVP_COUNTRY_ALIASES);

		Map<String, String> countryOf = new LinkedHashMap<>(); // volcano number -> Smithsonian country name
		Map<String, Object> volcanoes = (Map<String, Object>) Json.parse(download(GVP_WFS
				+ "Smithsonian_VOTW_Holocene_Volcanoes&propertyName=Volcano_Number,Country"));
		for (Object f : (List<Object>) volcanoes.get("features")) {
			Map<String, Object> props = properties(f);
			countryOf.put(String.valueOf(((Number) props.get("Volcano_Number")).longValue()), str(props, "Country"));
		}

		Set<String> unmatched = new java.util.TreeSet<>();
		List<Object> eruptions = new ArrayList<>();
		for (String filter : List.of("StartDateYear>=1880 AND StartDateYear<1950", "StartDateYear>=1950 AND StartDateYear<1990",
				"StartDateYear>=1990", "StartDateYear<1880 AND (EndDateYear>=1900 OR EndDateYearModifier='>')")) {
			// the service answers at most 5,000 rows, so the years are fetched in parts
			Map<String, Object> part = (Map<String, Object>) Json.parse(download(GVP_WFS + "Smithsonian_VOTW_Holocene_Eruptions&cql_filter="
					+ java.net.URLEncoder.encode(filter, StandardCharsets.UTF_8)));
			for (Object f : (List<Object>) part.get("features")) {
				Map<String, Object> feature = (Map<String, Object>) f;
				Map<String, Object> p = (Map<String, Object>) feature.get("properties");
				if (!"Confirmed Eruption".equals(str(p, "Activity_Type")) || !(p.get("StartDateYear") instanceof Number)) {
					continue;
				}
				List<Object> xy = (List<Object>) ((Map<String, Object>) feature.get("geometry")).get("coordinates");
				String volcano = String.valueOf(((Number) p.get("Volcano_Number")).longValue());
				String country = countryOf.get(volcano);
				List<Object> isos = new ArrayList<>();
				if (country != null) {
					for (String part1 : country.split("-")) { // border volcanoes: "Chile-Argentina"
						String iso = isoByName.get(part1.strip());
						if (iso != null) {
							isos.add(iso);
						}
						else {
							unmatched.add(part1.strip());
						}
					}
				}
				String start = eruptionDate(p, "Start", false);
				boolean continuing = ">".equals(str(p, "EndDateYearModifier"));
				String end = p.get("EndDateYear") instanceof Number ? eruptionDate(p, "End", true) : start;
				List<Object> row = new ArrayList<>(List.of(Double.parseDouble(volcano), str(p, "Volcano_Name"),
						country == null ? "" : country, isos, round(((Number) xy.get(0)).doubleValue(), 3), round(((Number) xy.get(1)).doubleValue(), 3)));
				row.add(p.get("ExplosivityIndexMax") instanceof Number vei ? vei.doubleValue() : null);
				row.addAll(List.of(start, end, continuing));
				eruptions.add(row);
			}
		}
		if (!unmatched.isEmpty()) {
			System.out.println("  Countries without an ISO code (add to GVP_COUNTRY_ALIASES if they matter): " + unmatched);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Global Volcanism Program, Smithsonian Institution: Volcanoes of the World (volcano.si.edu), "
				+ "fetched " + LocalDate.now() + " by scripts/PrepareMapData.java; free for non-commercial use with credit");
		out.put("fields", List.of("volcano", "name", "country", "isos", "lon", "lat", "vei", "start", "end", "continuing"));
		out.put("eruptions", eruptions);
		Path target = Path.of("src", "main", "resources", "data", "eruptions.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %,d eruptions to %s (%,d KB)%n", eruptions.size(), target, Files.size(target) / 1024);
	}

	/** "2021-03-00" style Smithsonian dates as ISO dates; unknown parts widen to the start or end of the year/month. */
	static String eruptionDate(Map<String, Object> p, String which, boolean end) {
		int year = ((Number) p.get(which + "DateYear")).intValue();
		int month = p.get(which + "DateMonth") instanceof Number m ? m.intValue() : 0;
		int day = p.get(which + "DateDay") instanceof Number d ? d.intValue() : 0;
		if (month < 1 || month > 12) {
			month = end ? 12 : 1;
			day = 0;
		}
		if (day < 1) {
			day = end ? java.time.YearMonth.of(year, month).lengthOfMonth() : 1;
		}
		return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
	}

	// ------------------------------------------------------------------ hazards: tropical storms

	static final String IBTRACS_ALL = "https://www.ncei.noaa.gov/data/international-best-track-archive-for-climate-stewardship-ibtracs/"
			+ "v04r01/access/csv/ibtracs.ALL.list.v04r01.csv";
	static final int STORMS_FROM = 1900;

	/**
	 * Writes src/main/resources/data/storms.json for the Tropical storms layer: every hurricane, typhoon and
	 * cyclone since 1900 from NOAA's IBTrACS (v04r01, public domain), one row per storm with its name, season,
	 * basin, first and last time, peak wind (knots), peak Saffir-Simpson category and track. The 333 MB archive
	 * is read as a stream; tracks keep the six-hourly fixes and are simplified to about 10 km. The app adds the
	 * newest storms itself from IBTrACS' "last 3 years" file, so this only needs re-running now and then.
	 */
	static void prepareStorms() throws Exception {
		System.out.println("Reading " + IBTRACS_ALL + " (about 330 MB)...");
		HttpRequest request = HttpRequest.newBuilder(URI.create(IBTRACS_ALL)).header("User-Agent", USER_AGENT)
				.timeout(Duration.ofMinutes(20)).GET().build();
		HttpResponse<java.util.stream.Stream<String>> response = HTTP.send(request, HttpResponse.BodyHandlers.ofLines());
		if (response.statusCode() != 200) {
			throw new IOException("IBTrACS answered HTTP " + response.statusCode());
		}
		Map<String, Map<String, Object>> storms = new LinkedHashMap<>();
		Map<String, Integer> col = new LinkedHashMap<>();
		int[] lineNumber = { 0 };
		try (var lines = response.body()) {
			lines.forEach(line -> {
				int n = lineNumber[0]++;
				String[] cells = line.split(",", -1);
				if (n == 0) {
					for (int i = 0; i < cells.length; i++) {
						col.put(cells[i].strip(), i);
					}
					return;
				}
				if (n == 1) {
					return; // the units row
				}
				int season = parseInt(cells[col.get("SEASON")]);
				String time = cells[col.get("ISO_TIME")].strip();
				// "main", or "PROVISIONAL"/"US-PROVISIONAL" for recent storms; "_spur" rows are alternative branches
				String trackType = cells[col.get("TRACK_TYPE")].strip().toLowerCase(Locale.ROOT);
				if (season < STORMS_FROM || trackType.isEmpty() || trackType.contains("spur")
						|| time.length() < 16 || !Set.of("00", "06", "12", "18").contains(time.substring(11, 13)) || !time.endsWith(":00:00")) {
					return; // six-hourly fixes of the main track only
				}
				String sid = cells[col.get("SID")].strip();
				Map<String, Object> storm = storms.computeIfAbsent(sid, k -> {
					Map<String, Object> s = new LinkedHashMap<>();
					String name = cells[col.get("NAME")].strip();
					s.put("name", name.isEmpty() || name.equals("NOT_NAMED") || name.equals("UNNAMED") ? null : name);
					s.put("season", season);
					s.put("basin", cells[col.get("BASIN")].strip());
					s.put("start", time.substring(0, 16).replace(' ', 'T'));
					s.put("wind", 0);
					s.put("category", -5);
					s.put("track", new ArrayList<double[]>());
					return s;
				});
				storm.put("end", time.substring(0, 16).replace(' ', 'T'));
				int wind = Math.max(parseInt(cells[col.get("USA_WIND")]), parseInt(cells[col.get("WMO_WIND")]));
				storm.put("wind", Math.max((int) storm.get("wind"), wind));
				int category = parseInt(cells[col.get("USA_SSHS")]);
				if (category != Integer.MIN_VALUE) {
					storm.put("category", Math.max((int) storm.get("category"), category));
				}
				double lat = Double.parseDouble(cells[col.get("LAT")].strip());
				double lon = Double.parseDouble(cells[col.get("LON")].strip());
				lon = lon > 180 ? lon - 360 : lon;
				@SuppressWarnings("unchecked")
				List<double[]> track = (List<double[]>) storm.get("track");
				track.add(new double[] { lon, lat });
			});
		}
		List<Object> rows = new ArrayList<>();
		for (var e : storms.entrySet()) {
			Map<String, Object> s = e.getValue();
			@SuppressWarnings("unchecked")
			List<double[]> track = (List<double[]>) s.get("track");
			List<Object> points = new ArrayList<>();
			for (double[] p : simplifyTrack(track, 0.1)) {
				points.add(List.of(round(p[0], 2), round(p[1], 2)));
			}
			rows.add(java.util.Arrays.asList(e.getKey(), s.get("name"), (double) (int) s.get("season"), s.get("basin"), s.get("start"), s.get("end"),
					(double) (int) s.get("wind"), (double) (int) s.get("category"), points));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "NOAA NCEI IBTrACS v04r01 (public domain), storms since " + STORMS_FROM + ", fetched " + LocalDate.now()
				+ " by scripts/PrepareMapData.java");
		out.put("fields", List.of("sid", "name", "season", "basin", "start", "end", "wind", "category", "track"));
		out.put("storms", rows);
		Path target = Path.of("src", "main", "resources", "data", "storms.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %,d storms to %s (%,d KB)%n", rows.size(), target, Files.size(target) / 1024);
	}

	static int parseInt(String cell) {
		String v = cell.strip();
		if (v.isEmpty()) {
			return Integer.MIN_VALUE;
		}
		try {
			return (int) Math.round(Double.parseDouble(v));
		}
		catch (NumberFormatException e) {
			return Integer.MIN_VALUE;
		}
	}

	/** Douglas-Peucker on a track, splitting the work at the 180th meridian so a crossing isn't smoothed across the map. */
	static List<double[]> simplifyTrack(List<double[]> track, double tolerance) {
		if (track.size() < 3) {
			return track;
		}
		List<double[]> out = new ArrayList<>();
		int start = 0;
		for (int i = 1; i <= track.size(); i++) {
			boolean jump = i < track.size() && Math.abs(track.get(i)[0] - track.get(i - 1)[0]) > 180;
			if (i == track.size() || jump) {
				List<double[]> piece = track.subList(start, i);
				boolean[] keep = new boolean[piece.size()];
				keep[0] = true;
				keep[piece.size() - 1] = true;
				markTrack(piece, 0, piece.size() - 1, tolerance, keep);
				for (int k = 0; k < piece.size(); k++) {
					if (keep[k]) {
						out.add(piece.get(k));
					}
				}
				start = i;
			}
		}
		return out;
	}

	static void markTrack(List<double[]> pts, int a, int b, double tolerance, boolean[] keep) {
		if (b <= a + 1) {
			return;
		}
		double[] p = pts.get(a);
		double[] q = pts.get(b);
		double dx = q[0] - p[0];
		double dy = q[1] - p[1];
		double length = Math.hypot(dx, dy);
		int farthest = -1;
		double max = tolerance;
		for (int i = a + 1; i < b; i++) {
			double[] r = pts.get(i);
			double d = length == 0 ? Math.hypot(r[0] - p[0], r[1] - p[1]) : Math.abs(dy * r[0] - dx * r[1] + q[0] * p[1] - q[1] * p[0]) / length;
			if (d > max) {
				max = d;
				farthest = i;
			}
		}
		if (farthest >= 0) {
			keep[farthest] = true;
			markTrack(pts, a, farthest, tolerance, keep);
			markTrack(pts, farthest, b, tolerance, keep);
		}
	}

	// ------------------------------------------------------------------ population

	static final String WORLD_BANK = "https://api.worldbank.org/v2/";
	static final int POPULATION_FIRST_YEAR = 1960;

	/**
	 * Writes src/main/resources/data/population.json for the Population layer: every country's population each
	 * year from 1960, from the World Bank's World Development Indicators (SP.POP.TOTL, CC BY 4.0), plus the
	 * world total. Re-run yearly: the World Bank adds the previous year's figures around mid-year and revises
	 * older ones.
	 */
	@SuppressWarnings("unchecked")
	static void preparePopulation() throws Exception {
		// which World Bank codes are countries (with an ISO code) rather than groups such as "Euro area"
		Map<String, String> iso2ByIso3 = new LinkedHashMap<>();
		Map<String, String> names = new LinkedHashMap<>();
		List<Object> countryList = (List<Object>) ((List<Object>) Json.parse(download(WORLD_BANK + "country?format=json&per_page=400"))).get(1);
		for (Object c : countryList) {
			Map<String, Object> country = (Map<String, Object>) c;
			String region = String.valueOf(((Map<String, Object>) country.get("region")).get("value")).strip();
			String iso2 = str(country, "iso2Code");
			if (!region.equals("Aggregates") && iso2 != null && iso2.matches("[A-Z]{2}")) {
				iso2ByIso3.put(str(country, "id"), iso2);
				names.put(iso2, str(country, "name"));
			}
		}

		int lastYear = LocalDate.now().getYear();
		List<Object> response = (List<Object>) Json.parse(download(WORLD_BANK + "country/all/indicator/SP.POP.TOTL?format=json&per_page=30000&date="
				+ POPULATION_FIRST_YEAR + ":" + lastYear));
		Map<String, Object> meta = (Map<String, Object>) response.get(0);
		if (((Number) meta.get("pages")).intValue() != 1) {
			throw new IOException("Expected the World Bank to answer in one page; raise per_page");
		}
		Map<String, Map<Integer, Long>> byCountry = new TreeMap<>();
		Map<Integer, Long> world = new TreeMap<>();
		int newest = POPULATION_FIRST_YEAR;
		for (Object r : (List<Object>) response.get(1)) {
			Map<String, Object> row = (Map<String, Object>) r;
			if (!(row.get("value") instanceof Number value)) {
				continue;
			}
			int year = Integer.parseInt(str(row, "date"));
			String iso3 = str(row, "countryiso3code");
			if ("WLD".equals(iso3)) {
				world.put(year, value.longValue());
				newest = Math.max(newest, year);
			}
			else if (iso2ByIso3.containsKey(iso3)) {
				byCountry.computeIfAbsent(iso2ByIso3.get(iso3), k -> new TreeMap<>()).put(year, value.longValue());
			}
		}

		// one array per country, a value per year from 1960 (null where the World Bank has none)
		final int last = newest;
		Map<String, Object> countries = new LinkedHashMap<>();
		byCountry.forEach((iso, years) -> {
			List<Object> values = new ArrayList<>();
			for (int y = POPULATION_FIRST_YEAR; y <= last; y++) {
				values.add(years.containsKey(y) ? (double) years.get(y) : null);
			}
			countries.put(iso, Map.of("name", names.get(iso), "values", values));
		});
		List<Object> worldValues = new ArrayList<>();
		for (int y = POPULATION_FIRST_YEAR; y <= last; y++) {
			worldValues.add(world.containsKey(y) ? (double) world.get(y) : null);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "World Bank, World Development Indicators: Population, total (SP.POP.TOTL), CC BY 4.0; "
				+ "data last updated " + meta.get("lastupdated") + ", fetched " + LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("firstYear", (double) POPULATION_FIRST_YEAR);
		out.put("lastYear", (double) last);
		out.put("world", worldValues);
		out.put("countries", countries);
		Path target = Path.of("src", "main", "resources", "data", "population.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote population for %d countries, %d-%d, to %s (%,d KB)%n",
				countries.size(), POPULATION_FIRST_YEAR, last, target, Files.size(target) / 1024);
	}

	// ------------------------------------------------------------------ time zones and historical borders

	/**
	 * Writes static/data/timezones.json: Natural Earth's time zones (public domain), land and sea, with the
	 * standard offset from UTC, a label and example places. Natural Earth's zone names (tz_name1st) are left
	 * out: one name covers places with different daylight-saving rules (the UTC-5 zone is tagged New York but
	 * also covers Colombia and Peru), so the map shows standard time from the offset instead.
	 */
	@SuppressWarnings("unchecked")
	static void prepareTimeZones() throws Exception {
		Map<String, Object> zones = (Map<String, Object>) Json.parse(download(NE_URL + "ne_10m_time_zones.geojson"));
		List<Object> features = new ArrayList<>();
		for (Object f : (List<Object>) zones.get("features")) {
			Map<String, Object> feature = (Map<String, Object>) f;
			Map<String, Object> props = (Map<String, Object>) feature.get("properties");
			Object geometry = simplifyGeometry((Map<String, Object>) feature.get("geometry"), 0.03, 3);
			if (geometry == null || !(props.get("zone") instanceof Number zone)) {
				continue;
			}
			Map<String, Object> keep = new LinkedHashMap<>();
			keep.put("zone", zone.doubleValue());
			keep.put("label", str(props, "time_zone"));
			keep.put("places", blankToNull(str(props, "places")));
			features.add(Map.of("type", "Feature", "properties", keep, "geometry", geometry));
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("type", "FeatureCollection");
		out.put("source", "Natural Earth " + NATURAL_EARTH_VERSION + " ne_10m_time_zones (public domain), simplified by scripts/PrepareMapData.java");
		out.put("features", features);
		Path target = Path.of("src", "main", "resources", "static", "data", "timezones.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %d time zones to %s (%,d KB)%n", features.size(), target, Files.size(target) / 1024);
	}

	static final String CSHAPES_URL = "https://icr.ethz.ch/data/cshapes/CShapes-2.0.geojson";

	/**
	 * Writes static/data/borders-history.json from CShapes 2.0 (Schvitz, Rüegger, Girardin, Cederman, Weidmann
	 * and Gleditsch, 2022; ETH Zürich): every state's and dependent territory's borders from 1886 to 2019, each
	 * version with the dates it was in force. Licensed CC BY-NC-SA 4.0, so the processed file carries the same
	 * licence. Outlines are simplified (~3 km) for a world map; 1.2 million points become a few hundred thousand.
	 */
	@SuppressWarnings("unchecked")
	static void prepareHistoricalBorders() throws Exception {
		Map<String, Object> cshapes = (Map<String, Object>) Json.parse(download(CSHAPES_URL));
		List<Map<String, Object>> features = new ArrayList<>();
		Map<String, String[]> latestCapital = new LinkedHashMap<>(); // gwcode -> [last day, lon, lat]
		for (Object f : (List<Object>) cshapes.get("features")) {
			Map<String, Object> feature = (Map<String, Object>) f;
			Map<String, Object> props = (Map<String, Object>) feature.get("properties");
			Object geometry = simplifyGeometry((Map<String, Object>) feature.get("geometry"), 0.03, 3);
			if (geometry == null) {
				continue;
			}
			Map<String, Object> keep = new LinkedHashMap<>();
			keep.put("name", str(props, "cntry_name"));
			keep.put("from", date(props, "gws"));
			keep.put("to", date(props, "gwe")); // the last day these borders were in force
			keep.put("capital", blankToNull(str(props, "capname")));
			keep.put("gwcode", props.get("gwcode"));
			keep.put("key", ((Number) props.get("gwcode")).intValue() + ":" + keep.get("from")); // one version of one state
			features.add(Map.of("type", "Feature", "properties", keep, "geometry", geometry));
			// the newest capital of each state, to find the country it is today
			String gw = String.valueOf(((Number) props.get("gwcode")).intValue());
			String[] latest = latestCapital.get(gw);
			if (latest == null || ((String) keep.get("to")).compareTo(latest[0]) > 0) {
				latestCapital.put(gw, new String[] { (String) keep.get("to"), String.valueOf(props.get("caplong")), String.valueOf(props.get("caplat")) });
			}
		}
		features.sort((a, b) -> ((String) ((Map<String, Object>) a.get("properties")).get("from"))
				.compareTo((String) ((Map<String, Object>) b.get("properties")).get("from")));

		// today's country for each state: the one holding its most recent capital (the GDR's East Berlin -> DE)
		List<Object> today = features(Path.of("src", "main", "resources", "static", "data", "countries-50m.json"));
		Map<String, String> successors = new TreeMap<>();
		latestCapital.forEach((gw, cap) -> {
			double lon = Double.parseDouble(cap[1]);
			double lat = Double.parseDouble(cap[2]);
			for (Object f : today) {
				String iso = str(properties(f), "iso");
				if (iso != null && contains(((Map<String, Object>) f).get("geometry"), lon, lat)) {
					successors.put(gw, iso);
					break;
				}
			}
		});

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("type", "FeatureCollection");
		out.put("source", "CShapes 2.0 (Schvitz et al. 2022, ETH Zürich, icr.ethz.ch/data/cshapes), simplified by scripts/PrepareMapData.java");
		out.put("license", "CC BY-NC-SA 4.0 (https://creativecommons.org/licenses/by-nc-sa/4.0/)");
		out.put("successors", successors);
		out.put("regimes", regimes());
		out.put("features", features);
		Path target = Path.of("src", "main", "resources", "static", "data", "borders-history.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %d border versions (1886-2019) to %s (%,d KB)%n", features.size(), target, Files.size(target) / 1024);
	}

	/**
	 * What some states were called in each period. CShapes keeps one code and one name per state across regime
	 * changes ("Russia (Soviet Union)" from 1886 to 1991), so for the best-known cases this names the state of
	 * the time and links it to its Wikipedia article. Each entry: the day the name stops applying (exclusive;
	 * "9999" for open-ended) and the English Wikipedia title. States not listed keep CShapes' name.
	 */
	static final Map<Integer, String[][]> HISTORICAL_STATES = Map.ofEntries(
			Map.entry(365, new String[][] { { "1917-11-07", "Russian Empire" }, { "1922-12-30", "Russian Soviet Federative Socialist Republic" },
					{ "1991-12-26", "Soviet Union" }, { "9999", "Russia" } }),
			Map.entry(255, new String[][] { { "1918-11-09", "German Empire" }, { "1933-01-30", "Weimar Republic" }, { "9999", "Nazi Germany" } }),
			Map.entry(260, new String[][] { { "1990-10-03", "West Germany" }, { "9999", "Germany" } }),
			Map.entry(265, new String[][] { { "9999", "East Germany" } }),
			Map.entry(640, new String[][] { { "1922-11-01", "Ottoman Empire" }, { "9999", "Turkey" } }),
			Map.entry(300, new String[][] { { "9999", "Austria-Hungary" } }),
			Map.entry(345, new String[][] { { "1941-04-17", "Kingdom of Yugoslavia" }, { "1992-04-27", "Socialist Federal Republic of Yugoslavia" },
					{ "2003-02-04", "Federal Republic of Yugoslavia" }, { "9999", "Serbia and Montenegro" } }),
			Map.entry(315, new String[][] { { "9999", "Czechoslovakia" } }),
			Map.entry(710, new String[][] { { "1912-02-12", "Qing dynasty" }, { "1949-10-01", "Republic of China (1912–1949)" }, { "9999", "China" } }),
			Map.entry(740, new String[][] { { "1947-05-03", "Empire of Japan" }, { "9999", "Japan" } }),
			Map.entry(325, new String[][] { { "1946-06-10", "Kingdom of Italy" }, { "9999", "Italy" } }),
			Map.entry(730, new String[][] { { "1897-10-12", "Joseon" }, { "9999", "Korean Empire" } }),
			Map.entry(750, new String[][] { { "1947-08-15", "British Raj" }, { "9999", "India" } }),
			Map.entry(630, new String[][] { { "1925-12-15", "Qajar Iran" }, { "1979-02-11", "Pahlavi Iran" }, { "9999", "Iran" } }),
			Map.entry(678, new String[][] { { "9999", "North Yemen" } }),
			Map.entry(680, new String[][] { { "9999", "South Yemen" } }),
			Map.entry(816, new String[][] { { "1976-07-02", "North Vietnam" }, { "9999", "Vietnam" } }),
			Map.entry(817, new String[][] { { "9999", "South Vietnam" } }),
			Map.entry(2, new String[][] { { "9999", "United States" } }),
			Map.entry(200, new String[][] { { "9999", "United Kingdom" } }));

	/**
	 * {gwcode: [[until, title, wikidata id], ...]} from {@link #HISTORICAL_STATES}, with each Wikipedia title's
	 * Wikidata id looked up (so the app can fetch a summary and match events).
	 */
	@SuppressWarnings("unchecked")
	static Map<String, Object> regimes() throws IOException, InterruptedException {
		List<String> titles = HISTORICAL_STATES.values().stream().flatMap(java.util.Arrays::stream).map(r -> r[1]).distinct().toList();
		Map<String, String> qids = new LinkedHashMap<>();
		for (int i = 0; i < titles.size(); i += 40) {
			String batch = String.join("|", titles.subList(i, Math.min(titles.size(), i + 40)));
			Map<String, Object> answer = (Map<String, Object>) Json.parse(download("https://en.wikipedia.org/w/api.php?action=query&prop=pageprops"
					+ "&ppprop=wikibase_item&redirects=1&format=json&titles=" + java.net.URLEncoder.encode(batch, StandardCharsets.UTF_8)));
			Map<String, Object> query = (Map<String, Object>) answer.get("query");
			Map<String, String> renamed = new LinkedHashMap<>(); // redirects and normalised titles
			for (String key : List.of("normalized", "redirects")) {
				if (query.get(key) instanceof List<?> list) {
					for (Object o : list) {
						Map<String, Object> m = (Map<String, Object>) o;
						renamed.put(str(m, "to"), str(m, "from"));
					}
				}
			}
			for (Object page : ((Map<String, Object>) query.get("pages")).values()) {
				Map<String, Object> p = (Map<String, Object>) page;
				if (p.get("pageprops") instanceof Map<?, ?> props) {
					String title = str(p, "title");
					qids.put(renamed.getOrDefault(title, title), (String) props.get("wikibase_item"));
				}
			}
		}
		Map<String, Object> out = new TreeMap<>();
		HISTORICAL_STATES.forEach((gw, periods) -> {
			List<Object> list = new ArrayList<>();
			for (String[] r : periods) {
				if (qids.get(r[1]) == null) {
					System.out.println("  No Wikipedia article found for \"" + r[1] + "\"");
				}
				list.add(java.util.Arrays.asList(r[0], r[1], qids.get(r[1])));
			}
			out.put(String.valueOf(gw), list);
		});
		return out;
	}

	/** Whether a GeoJSON Polygon or MultiPolygon contains a point (even-odd rule, holes included). */
	@SuppressWarnings("unchecked")
	static boolean contains(Object geometry, double lon, double lat) {
		Map<String, Object> g = (Map<String, Object>) geometry;
		List<Object> polygons = "Polygon".equals(g.get("type")) ? List.of(g.get("coordinates")) : (List<Object>) g.get("coordinates");
		boolean inside = false;
		for (Object polygon : polygons) {
			for (Object ring : (List<Object>) polygon) {
				List<Object> pts = (List<Object>) ring;
				for (int i = 0, j = pts.size() - 1; i < pts.size(); j = i++) {
					List<Object> a = (List<Object>) pts.get(i);
					List<Object> b = (List<Object>) pts.get(j);
					double ax = ((Number) a.get(0)).doubleValue(), ay = ((Number) a.get(1)).doubleValue();
					double bx = ((Number) b.get(0)).doubleValue(), by = ((Number) b.get(1)).doubleValue();
					if ((ay > lat) != (by > lat) && lon < (bx - ax) * (lat - ay) / (by - ay) + ax) {
						inside = !inside;
					}
				}
			}
		}
		return inside;
	}

	// ------------------------------------------------------------------ notable historical events

	/** Wikidata classes of events worth a line on the timeline, grouped under the kind shown in the panel. */
	static final Map<String, String> EVENT_KINDS = Map.ofEntries(
			Map.entry("Q198", "war"), Map.entry("Q8465", "civil war"), Map.entry("Q103495", "war"), Map.entry("Q1006311", "war of independence"),
			Map.entry("Q10931", "revolution"), Map.entry("Q124734", "rebellion"), Map.entry("Q6107280", "rebellion"),
			Map.entry("Q45382", "coup"), Map.entry("Q3449092", "coup"), Map.entry("Q4460509", "coup"),
			Map.entry("Q194465", "annexation"), Map.entry("Q188686", "occupation"), Map.entry("Q467011", "invasion"),
			Map.entry("Q1464916", "independence"), Map.entry("Q37055", "independence"), Map.entry("Q1219394", "independence referendum"),
			Map.entry("Q687031", "secession"), Map.entry("Q625298", "peace treaty"), Map.entry("Q107706", "armistice"),
			Map.entry("Q7755", "constitution"), Map.entry("Q41397", "genocide"),
			Map.entry("Q864113", "proxy war"), Map.entry("Q7883019", "war"), Map.entry("Q1384277", "military expedition"));
	/** Only events with articles in at least this many Wikipedias: a rough measure of how notable they are. */
	static final int EVENT_MIN_SITELINKS = 10;

	/**
	 * Writes static/data/history-events.json for the country panel's "In 1956" list: notable wars,
	 * revolutions, coups, annexations and occupations, independence, treaties and constitutions from 1886 to
	 * 2019, from Wikidata (CC0). Each event names the countries involved (P17 country, P710 participant, P1001
	 * jurisdiction) both as today's ISO codes, where the item is a present-day country, and as Wikidata ids
	 * (for historical states such as the Soviet Union).
	 */
	static void prepareHistoryEvents() throws Exception {
		Map<String, Object[]> events = new LinkedHashMap<>(); // qid -> [label, kind, start, end, isos, qids]
		for (var kind : EVENT_KINDS.entrySet()) {
			String query = "SELECT ?e ?eLabel ?start ?end ?country ?iso WHERE {"
					+ " ?e wdt:P31 wd:" + kind.getKey() + " ; wikibase:sitelinks ?links ."
					+ " FILTER(?links >= " + EVENT_MIN_SITELINKS + ")"
					+ " OPTIONAL { ?e wdt:P580 ?s1 } OPTIONAL { ?e wdt:P585 ?s2 } OPTIONAL { ?e wdt:P571 ?s3 }"
					+ " BIND(COALESCE(?s1, ?s2, ?s3) AS ?start) FILTER(BOUND(?start) && YEAR(?start) >= 1886 && YEAR(?start) <= 2019)"
					+ " OPTIONAL { ?e wdt:P582 ?end }"
					// a participant such as the "French Fourth Republic" has no ISO code itself: follow its own
					// country, or what replaced it, to one (France)
					+ " OPTIONAL { ?e wdt:P17|wdt:P710|wdt:P1001 ?country ."
					+ "   OPTIONAL { ?country wdt:P297|wdt:P17/wdt:P297|wdt:P1366/wdt:P297 ?iso } }"
					+ " SERVICE wikibase:label { bd:serviceParam wikibase:language \"en\". } }";
			int before = events.size();
			for (Map<String, String> row : sparql(query)) {
				String qid = qid(row.get("e"));
				String label = row.get("eLabel");
				if (label == null || label.matches("Q\\d+")) {
					continue; // no English name
				}
				Object[] e = events.computeIfAbsent(qid, k -> new Object[] { label, kind.getValue(), row.get("start").substring(0, 10),
						row.get("end") == null ? null : row.get("end").substring(0, 10), new java.util.TreeSet<String>(), new java.util.TreeSet<String>() });
				@SuppressWarnings("unchecked")
				Set<String> isos = (Set<String>) e[4];
				@SuppressWarnings("unchecked")
				Set<String> qids = (Set<String>) e[5];
				if (row.get("iso") != null && row.get("iso").matches("[A-Z]{2}")) {
					isos.add(row.get("iso"));
				}
				if (row.get("country") != null) {
					qids.add(qid(row.get("country")));
				}
			}
			System.out.printf("  %s (%s): %d events%n", kind.getValue(), kind.getKey(), events.size() - before);
		}
		List<Object> rows = new ArrayList<>();
		events.entrySet().stream()
				.filter(e -> !((Set<?>) e.getValue()[4]).isEmpty() || !((Set<?>) e.getValue()[5]).isEmpty())
				.sorted(java.util.Comparator.comparing(e -> (String) e.getValue()[2]))
				.forEach(e -> {
					Object[] v = e.getValue();
					rows.add(java.util.Arrays.asList(e.getKey(), v[0], v[1], v[2], v[3], new ArrayList<>((Set<?>) v[4]), new ArrayList<>((Set<?>) v[5])));
				});
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Wikidata (CC0): events with articles in at least " + EVENT_MIN_SITELINKS + " Wikipedias, fetched "
				+ LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("fields", List.of("qid", "name", "kind", "start", "end", "isos", "qids"));
		out.put("events", rows);
		Path target = Path.of("src", "main", "resources", "static", "data", "history-events.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %,d events to %s (%,d KB)%n", rows.size(), target, Files.size(target) / 1024);
	}

	/** CShapes keeps dates as year, month and day columns (e.g. gwsyear, gwsmonth, gwsday): "1959-01-03". */
	static String date(Map<String, Object> props, String prefix) {
		int year = ((Number) props.get(prefix + "year")).intValue();
		int month = ((Number) props.get(prefix + "month")).intValue();
		int day = ((Number) props.get(prefix + "day")).intValue();
		return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
	}

	// ------------------------------------------------------------------ flags

	static final String WIKIDATA_SPARQL = "https://query.wikidata.org/sparql";

	/**
	 * Writes static/data/flags.json for the country panel. Run after "borders" and "places".
	 * <ul>
	 * <li>{@code flags}: the Wikimedia Commons file of the flag (Wikidata property P41) of every country,
	 * state/province, region and city in the prepared files that has one, keyed by Wikidata id.</li>
	 * <li>{@code parents}: for states and provinces, the regions they sit in (P131, up to two levels, flagged
	 * ones only, nearest first), e.g. Highland -> Scotland, Las Palmas -> Canary Islands. Countries are left
	 * out: the panel already shows the country.</li>
	 * <li>{@code names}: those regions' English names and what they are, e.g. ["Canary Islands",
	 * "autonomous community of Spain"].</li>
	 * <li>{@code groups}: the search index's groupings (e.g. "GB|Scotland") matched to their Wikidata id.</li>
	 * </ul>
	 */
	@SuppressWarnings("unchecked")
	static void prepareFlags() throws Exception {
		Path dir = Path.of("src", "main", "resources", "static", "data");
		Set<String> countryIds = new LinkedHashSet<>();
		for (Object f : features(dir.resolve("countries-50m.json"))) {
			addIfId(countryIds, str(properties(f), "wikidata"));
		}
		Map<String, String> subdivisionIso = new LinkedHashMap<>();
		for (Object f : features(dir.resolve("subdivisions.json"))) {
			String q = str(properties(f), "wikidata");
			if (q != null && q.matches("Q\\d+")) {
				subdivisionIso.put(q, str(properties(f), "iso"));
			}
		}
		Set<String> all = new LinkedHashSet<>(countryIds);
		all.addAll(subdivisionIso.keySet());
		Map<String, String> groupIso = new LinkedHashMap<>(); // "GB|Scotland" -> "GB"
		Map<String, Object> index = (Map<String, Object>) Json.parse(Files.readString(dir.resolve("places.json")));
		for (Object p : (List<Object>) index.get("places")) {
			List<Object> place = (List<Object>) p;
			if (place.size() > 10 && place.get(10) instanceof String q) {
				addIfId(all, q);
			}
			if (place.get(3) instanceof String code && code.startsWith("group:")) {
				groupIso.put(code.substring("group:".length()), (String) place.get(4));
			}
		}

		Map<String, String> flags = new TreeMap<>();
		List<String> ids = new ArrayList<>(all);
		for (int i = 0; i < ids.size(); i += 300) {
			List<String> batch = ids.subList(i, Math.min(ids.size(), i + 300));
			for (Map<String, String> row : sparql("SELECT ?item ?flag WHERE { VALUES ?item { " + values(batch) + " } ?item wdt:P41 ?flag . }")) {
				flags.putIfAbsent(qid(row.get("item")), commonsFile(row.get("flag")));
			}
			System.out.printf("  flags: %,d of %,d places checked, %,d flags%n", Math.min(ids.size(), i + 300), ids.size(), flags.size());
		}

		Map<String, List<String>> parents = new TreeMap<>();
		Map<String, List<String>> names = new TreeMap<>();
		Map<String, String> parentIso = new LinkedHashMap<>(); // a region -> the country of a state inside it
		Set<String> level = new LinkedHashSet<>(subdivisionIso.keySet());
		Set<String> seen = new LinkedHashSet<>(level);
		for (int depth = 0; depth < 2 && !level.isEmpty(); depth++) {
			Set<String> next = new LinkedHashSet<>();
			List<String> items = new ArrayList<>(level);
			for (int i = 0; i < items.size(); i += 200) {
				List<String> batch = items.subList(i, Math.min(items.size(), i + 200));
				String query = "SELECT ?item ?parent ?parentLabel ?flag ?kindLabel WHERE { VALUES ?item { " + values(batch) + " }"
						+ " ?item wdt:P131 ?parent . ?parent wdt:P41 ?flag . OPTIONAL { ?parent wdt:P31 ?kind . }"
						+ " SERVICE wikibase:label { bd:serviceParam wikibase:language \"en\". } }";
				for (Map<String, String> row : sparql(query)) {
					String item = qid(row.get("item"));
					String parent = qid(row.get("parent"));
					if (parent == null || countryIds.contains(parent) || parent.equals(item)) {
						continue;
					}
					List<String> list = parents.computeIfAbsent(item, k -> new ArrayList<>());
					if (!list.contains(parent)) {
						list.add(parent);
					}
					flags.putIfAbsent(parent, commonsFile(row.get("flag")));
					String label = row.get("parentLabel");
					if (label != null && !label.matches("Q\\d+")) {
						names.putIfAbsent(parent, List.of(label, firstNonBlank(row.get("kindLabel"), "region")));
					}
					String iso = subdivisionIso.getOrDefault(item, parentIso.get(item));
					if (iso != null) {
						parentIso.putIfAbsent(parent, iso);
					}
					if (seen.add(parent)) {
						next.add(parent);
					}
				}
			}
			System.out.printf("  regions, level %d: %,d with a flagged region above them%n", depth + 1, parents.size());
			level = next;
		}

		Map<String, String> groups = new TreeMap<>();
		groupIso.forEach((key, iso) -> {
			String name = key.substring(key.indexOf('|') + 1);
			names.forEach((q, label) -> {
				if (label.get(0).equalsIgnoreCase(name) && iso != null && iso.equals(parentIso.get(q))) {
					groups.putIfAbsent(key, q);
				}
			});
		});

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("source", "Wikidata (CC0): flag images (P41) on Wikimedia Commons and the regions places sit in (P131); "
				+ "fetched " + LocalDate.now() + " by scripts/PrepareMapData.java");
		out.put("flags", flags);
		out.put("parents", parents);
		out.put("names", names);
		out.put("groups", groups);
		Path target = dir.resolve("flags.json");
		Files.writeString(target, Json.write(out), StandardCharsets.UTF_8);
		System.out.printf("Wrote %,d flags, %,d region links and %,d groups to %s (%,d KB)%n",
				flags.size(), parents.size(), groups.size(), target, Files.size(target) / 1024);
	}

	@SuppressWarnings("unchecked")
	static List<Object> features(Path file) throws IOException {
		return (List<Object>) ((Map<String, Object>) Json.parse(Files.readString(file))).get("features");
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> properties(Object feature) {
		return (Map<String, Object>) ((Map<String, Object>) feature).get("properties");
	}

	static void addIfId(Set<String> ids, String q) {
		if (q != null && q.matches("Q\\d+")) {
			ids.add(q);
		}
	}

	static String values(List<String> ids) {
		return String.join(" ", ids.stream().map(q -> "wd:" + q).toList());
	}

	/** "http://www.wikidata.org/entity/Q90" -> "Q90" */
	static String qid(String uri) {
		return uri == null ? null : uri.substring(uri.lastIndexOf('/') + 1);
	}

	/** "http://commons.wikimedia.org/wiki/Special:FilePath/Flag%20of%20Texas.svg" -> "Flag of Texas.svg" */
	static String commonsFile(String uri) {
		String name = uri.substring(uri.indexOf("Special:FilePath/") + "Special:FilePath/".length());
		return java.net.URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8);
	}

	/** Runs a SPARQL query on Wikidata (POST, so long VALUES lists fit) and returns each row's values by column. */
	@SuppressWarnings("unchecked")
	static List<Map<String, String>> sparql(String query) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(WIKIDATA_SPARQL))
				.header("User-Agent", USER_AGENT)
				.header("Accept", "application/sparql-results+json")
				.header("Content-Type", "application/x-www-form-urlencoded")
				.timeout(Duration.ofSeconds(120))
				.POST(HttpRequest.BodyPublishers.ofString("query=" + java.net.URLEncoder.encode(query, StandardCharsets.UTF_8)))
				.build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		for (int attempt = 2; attempt <= 4 && (response.statusCode() == 429 || response.statusCode() >= 500); attempt++) {
			System.out.println("  Wikidata answered HTTP " + response.statusCode() + "; waiting, then trying again");
			Thread.sleep(10_000L * attempt);
			response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		if (response.statusCode() != 200) {
			throw new IOException("Wikidata answered HTTP " + response.statusCode());
		}
		Thread.sleep(300); // be gentle with a free public service
		List<Map<String, String>> rows = new ArrayList<>();
		Map<String, Object> results = (Map<String, Object>) ((Map<String, Object>) Json.parse(response.body())).get("results");
		for (Object b : (List<Object>) results.get("bindings")) {
			Map<String, String> row = new LinkedHashMap<>();
			((Map<String, Object>) b).forEach((column, cell) -> row.put(column, (String) ((Map<String, Object>) cell).get("value")));
			rows.add(row);
		}
		return rows;
	}

	// ------------------------------------------------------------------ subdivisions and the search gazetteer

	/** Douglas-Peucker tolerance for subdivision outlines, in degrees (~2 km): under 2 pixels at the closest zoom. */
	static final double SUBDIVISION_TOLERANCE = 0.02;

	/**
	 * Writes static/data/subdivisions.json (states, provinces, counties... with their region and country) and
	 * static/data/places.json, the search index: countries, subdivisions and their regions (e.g. Scotland,
	 * Canary Islands), cities, and named geographic features (mountain ranges, deserts, seas, lakes, rivers,
	 * peaks). The index holds names and positions/extents only; no outlines.
	 */
	@SuppressWarnings("unchecked")
	static void preparePlaces() throws Exception {
		List<List<Object>> places = new ArrayList<>();

		// countries, from the already prepared 1:50m file
		Map<String, Object> countries = (Map<String, Object>) Json.parse(
				Files.readString(Path.of("src", "main", "resources", "static", "data", "countries-50m.json")));
		Map<String, String> countryNames = new LinkedHashMap<>();
		for (Object f : (List<Object>) countries.get("features")) {
			Map<String, Object> props = (Map<String, Object>) ((Map<String, Object>) f).get("properties");
			double[] box = bbox(((Map<String, Object>) f).get("geometry"));
			String code = str(props, "code");
			countryNames.put(code, str(props, "name"));
			places.add(withWikidata(place(str(props, "name"), "country", "", code, str(props, "iso"), center(box), box, 0),
					str(props, "wikidata")));
		}

		// subdivisions (admin level 1): outlines for the map, plus search entries for each and for their regions
		Map<String, Object> admin1 = (Map<String, Object>) Json.parse(download(NE_URL + "ne_10m_admin_1_states_provinces.geojson"));
		StringBuilder out = new StringBuilder("{\"type\":\"FeatureCollection\",\"source\":")
				.append(Json.quote("Natural Earth " + NATURAL_EARTH_VERSION + " ne_10m_admin_1_states_provinces (public domain), simplified by scripts/PrepareMapData.java"))
				.append(",\"features\":[");
		Map<String, double[]> groupBoxes = new LinkedHashMap<>();
		Map<String, String[]> groupInfo = new LinkedHashMap<>();
		int written = 0;
		for (Object f : (List<Object>) admin1.get("features")) {
			Map<String, Object> feature = (Map<String, Object>) f;
			Map<String, Object> props = (Map<String, Object>) feature.get("properties");
			String iso = str(props, "iso_a2");
			if (iso == null || !iso.matches("[A-Z]{2}")) {
				continue;
			}
			String name = firstNonBlank(str(props, "name_en"), str(props, "name"));
			if (name == null) {
				continue;
			}
			String type = firstNonBlank(str(props, "type_en"), str(props, "type"), "Subdivision");
			String country = countryNames.getOrDefault(iso, firstNonBlank(str(props, "admin"), iso));
			String region = blankToNull(str(props, "region"));
			if (region != null) {
				region = region.replaceAll("\\bIs\\.(?=$|\\s)", "Islands"); // "Canary Is." -> "Canary Islands"
			}
			String unit = blankToNull(str(props, "geonunit"));
			if (unit != null && unit.equals(str(props, "admin"))) {
				unit = null; // only keep units that differ from the country, e.g. Scotland within the UK
			}
			if (region != null && (region.equals(name) || region.equals(unit) || region.equals(str(props, "admin")) || vague(region))) {
				region = null;
			}
			Object geometry = simplifyGeometry((Map<String, Object>) feature.get("geometry"), SUBDIVISION_TOLERANCE, 3);
			if (geometry == null) {
				continue;
			}
			String code = firstNonBlank(str(props, "adm1_code"), iso + "-" + name);
			Map<String, Object> keep = new LinkedHashMap<>();
			keep.put("code", code);
			keep.put("name", name);
			keep.put("type", type);
			keep.put("region", region);
			keep.put("unit", unit);
			keep.put("iso", iso);
			keep.put("country", country);
			keep.put("wikidata", blankToNull(str(props, "wikidataid")));
			if (written++ > 0) {
				out.append(',');
			}
			out.append("{\"type\":\"Feature\",\"id\":").append(Json.quote(code))
					.append(",\"properties\":").append(Json.write(keep))
					.append(",\"geometry\":").append(Json.write(geometry)).append('}');

			double[] box = bbox(geometry);
			String parent = (unit != null ? unit + ", " : region != null ? region + ", " : "") + country;
			places.add(withWikidata(place(name, kindOf(type), parent, code, iso, center(box), box, 2), (String) keep.get("wikidata")));
			for (String group : new String[] { unit, region }) {
				if (group != null) {
					String key = iso + "|" + group;
					groupBoxes.merge(key, box, PrepareMapData::union);
					groupInfo.putIfAbsent(key, new String[] { group, iso, country, group == unit ? "country within " + country : "region" });
				}
			}
		}
		out.append("]}");
		Path subdivisions = Path.of("src", "main", "resources", "static", "data", "subdivisions.json");
		Files.writeString(subdivisions, out, StandardCharsets.UTF_8);
		System.out.printf("Wrote %d subdivisions to %s (%,d KB)%n", written, subdivisions, Files.size(subdivisions) / 1024);

		groupBoxes.forEach((key, box) -> {
			String[] info = groupInfo.get(key);
			String kind = info[3].startsWith("country within") ? "country" : "region";
			places.add(place(info[0], kind, info[3].startsWith("country within") ? info[2] + " (constituent country)" : info[2],
					"group:" + key, info[1], center(box), box, 1));
		});

		// cities
		// the full file rather than "_simple", which leaves out the Wikidata ids (used to find city flags)
		Map<String, Object> cities = (Map<String, Object>) Json.parse(download(NE_URL + "ne_10m_populated_places.geojson"));
		for (Object f : (List<Object>) cities.get("features")) {
			Map<String, Object> props = new LinkedHashMap<>(); // this file uses UPPERCASE property names
			((Map<String, Object>) ((Map<String, Object>) f).get("properties")).forEach((k, v) -> props.put(k.toLowerCase(Locale.ROOT), v));
			List<Object> xy = (List<Object>) ((Map<String, Object>) ((Map<String, Object>) f).get("geometry")).get("coordinates");
			String name = firstNonBlank(str(props, "nameascii"), str(props, "name"));
			String display = firstNonBlank(str(props, "name"), name);
			String iso = str(props, "iso_a2");
			String cls = String.valueOf(props.get("featurecla"));
			double pop = props.get("pop_max") instanceof Number n ? n.doubleValue() : 0;
			String kind = cls.contains("Admin-0 capital") ? "capital city" : "city";
			String state = firstNonBlank(str(props, "adm1name"));
			String country = firstNonBlank(str(props, "adm0name"));
			String parent = state == null ? (country == null ? "" : country) : country == null ? state : state + ", " + country;
			places.add(withWikidata(place(display, kind, parent, null, iso != null && iso.matches("[A-Z]{2}") ? iso : null,
					new double[] { round(((Number) xy.get(0)).doubleValue(), 3), round(((Number) xy.get(1)).doubleValue(), 3) },
					null, kind.equals("capital city") ? 3 : 4, (long) pop), str(props, "wikidataid")));
		}

		// geographic features
		addFeatures(places, "ne_10m_geography_regions_polys", true);
		addFeatures(places, "ne_10m_geography_marine_polys", true);
		addFeatures(places, "ne_10m_geography_regions_points", false);
		addFeatures(places, "ne_10m_geography_regions_elevation_points", false);
		addFeatures(places, "ne_10m_lakes", true);
		addFeatures(places, "ne_10m_rivers_lake_centerlines", true);

		StringBuilder index = new StringBuilder();
		index.append("{\"source\":").append(Json.quote("Natural Earth " + NATURAL_EARTH_VERSION + " (public domain), indexed by scripts/PrepareMapData.java"))
				.append(",\"fields\":[\"name\",\"kind\",\"parent\",\"code\",\"iso\",\"lon\",\"lat\",\"bbox\",\"rank\",\"population\",\"wikidata\"]")
				.append(",\"places\":[");
		for (int i = 0; i < places.size(); i++) {
			if (i > 0) {
				index.append(",\n");
			}
			index.append(Json.write(places.get(i)));
		}
		index.append("]}");
		Path target = Path.of("src", "main", "resources", "static", "data", "places.json");
		Files.writeString(target, index, StandardCharsets.UTF_8);
		System.out.printf("Wrote %d searchable places to %s (%,d KB)%n", places.size(), target, Files.size(target) / 1024);
	}

	/** Named features from one Natural Earth file; rivers and other lines with the same name nearby are merged. */
	@SuppressWarnings("unchecked")
	static void addFeatures(List<List<Object>> places, String file, boolean extent) throws Exception {
		Map<String, Object> data = (Map<String, Object>) Json.parse(download(NE_URL + file + ".geojson"));
		record Group(String name, String kind, String detail, double[] box, int rank) {
		}
		List<Group> groups = new ArrayList<>();
		for (Object f : (List<Object>) data.get("features")) {
			Map<String, Object> feature = (Map<String, Object>) f;
			// some Natural Earth files use UPPERCASE property names
			Map<String, Object> props = new LinkedHashMap<>();
			((Map<String, Object>) feature.get("properties")).forEach((k, v) -> props.put(k.toLowerCase(Locale.ROOT), v));
			if (feature.get("geometry") == null) {
				continue;
			}
			String kind = kindOf(String.valueOf(props.getOrDefault("featurecla", "feature")));
			String detail = "";
			Object elevation = props.get("elevation");
			if (elevation instanceof Number n && n.doubleValue() > 0) {
				detail = String.format(Locale.ENGLISH, "%,d m", n.longValue());
			}
			double[] box = bbox(feature.get("geometry"));
			int rank = props.get("scalerank") instanceof Number n ? 5 + n.intValue() : 10;
			// Index both the main and the English name when they differ: "Lake Victoria" is "Nyanza" in name_en,
			// while "Pentecost" is "Pentecost Island" there.
			Set<String> names = new LinkedHashSet<>();
			for (String candidate : new String[] { str(props, "name"), str(props, "name_en") }) {
				String clean = firstNonBlank(candidate);
				if (clean != null) {
					names.add(clean);
				}
			}
			for (String name : names) {
				Group near = null;
				for (Group g : groups) {
					if (g.name().equals(name) && g.kind().equals(kind) && near(g.box(), box, 5)) {
						near = g;
						break;
					}
				}
				if (near != null) {
					groups.set(groups.indexOf(near), new Group(name, kind, detail, union(near.box(), box), Math.min(near.rank(), rank)));
				}
				else {
					groups.add(new Group(name, kind, detail, box, rank));
				}
			}
		}
		for (Group g : groups) {
			places.add(place(g.name(), g.kind(), g.detail(), null, null, center(g.box()), extent ? g.box() : null, g.rank()));
		}
		System.out.printf("  %s: %d named features%n", file, groups.size());
	}

	/** Regions named only by a compass direction ("South", "Northeast") say little on their own; they are skipped. */
	static final Set<String> COMPASS_WORDS = Set.of("north", "south", "east", "west", "northeast", "northwest",
			"southeast", "southwest", "central", "midwest", "centre", "center", "northern", "southern", "eastern", "western");

	static boolean vague(String region) {
		for (String word : region.toLowerCase(Locale.ROOT).split("[\\s-]+")) {
			if (!COMPASS_WORDS.contains(word)) {
				return false;
			}
		}
		return true;
	}

	static String kindOf(String featureClass) {
		String c = featureClass.toLowerCase(Locale.ROOT).strip();
		if (c.contains("|")) {
			c = c.substring(0, c.indexOf('|')); // "commune|municipality" -> "commune"
		}
		return switch (c) {
			case "range/mtn" -> "mountain range";
			case "pen/cape" -> "peninsula";
			case "mountain", "peak" -> "peak";
			case "lake centerline" -> "river";
			case "alkaline lake" -> "lake";
			default -> c;
		};
	}

	static List<Object> place(String name, String kind, String parent, String code, String iso, double[] lonLat, double[] box, int rank) {
		return place(name, kind, parent, code, iso, lonLat, box, rank, 0);
	}

	static List<Object> place(String name, String kind, String parent, String code, String iso, double[] lonLat, double[] box,
			int rank, long population) {
		List<Object> p = new ArrayList<>();
		p.add(name);
		p.add(kind);
		p.add(parent == null ? "" : parent);
		p.add(code);
		p.add(iso);
		p.add(round(lonLat[0], 3));
		p.add(round(lonLat[1], 3));
		p.add(box == null ? null : List.of(round(box[0], 2), round(box[1], 2), round(box[2], 2), round(box[3], 2)));
		p.add((double) rank);
		p.add((double) population);
		p.add(null); // Wikidata id, where known (see withWikidata)
		return p;
	}

	/** Sets a place's Wikidata id (e.g. "Q90" for Paris), used to look up its flag. */
	static List<Object> withWikidata(List<Object> place, String wikidata) {
		if (wikidata != null && wikidata.matches("Q\\d+")) {
			place.set(place.size() - 1, wikidata);
		}
		return place;
	}

	@SuppressWarnings("unchecked")
	static double[] bbox(Object geometry) {
		double[] box = { 180, 90, -180, -90 };
		walk(((Map<String, Object>) geometry).get("coordinates"), box);
		return box;
	}

	@SuppressWarnings("unchecked")
	static void walk(Object node, double[] box) {
		List<Object> list = (List<Object>) node;
		if (!list.isEmpty() && list.get(0) instanceof Number) {
			double x = ((Number) list.get(0)).doubleValue();
			double y = ((Number) list.get(1)).doubleValue();
			box[0] = Math.min(box[0], x);
			box[1] = Math.min(box[1], y);
			box[2] = Math.max(box[2], x);
			box[3] = Math.max(box[3], y);
			return;
		}
		for (Object child : list) {
			walk(child, box);
		}
	}

	static double[] union(double[] a, double[] b) {
		return new double[] { Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]), Math.max(a[3], b[3]) };
	}

	static boolean near(double[] a, double[] b, double degrees) {
		return a[0] - degrees <= b[2] && b[0] - degrees <= a[2] && a[1] - degrees <= b[3] && b[1] - degrees <= a[3];
	}

	static double[] center(double[] box) {
		return new double[] { (box[0] + box[2]) / 2, (box[1] + box[3]) / 2 };
	}

	static String firstNonBlank(String... values) {
		for (String v : values) {
			if (v != null && !v.isBlank() && !v.equals("-99")) {
				return v.strip();
			}
		}
		return null;
	}

	static String blankToNull(String v) {
		return firstNonBlank(v);
	}

	/** Douglas-Peucker on each ring, then rounding; rings that collapse are dropped. */
	@SuppressWarnings("unchecked")
	static Object simplifyGeometry(Map<String, Object> geometry, double tolerance, int decimals) {
		if (geometry == null) {
			return null;
		}
		String type = (String) geometry.get("type");
		List<Object> polygons = type.equals("Polygon") ? List.of(geometry.get("coordinates"))
				: type.equals("MultiPolygon") ? (List<Object>) geometry.get("coordinates") : List.of();
		List<Object> kept = new ArrayList<>();
		for (Object polygon : polygons) {
			List<Object> rings = new ArrayList<>();
			for (Object ring : (List<Object>) polygon) {
				List<double[]> pts = new ArrayList<>();
				for (Object p : (List<Object>) ring) {
					List<Object> xy = (List<Object>) p;
					pts.add(new double[] { ((Number) xy.get(0)).doubleValue(), ((Number) xy.get(1)).doubleValue() });
				}
				List<double[]> simple = douglasPeucker(pts, tolerance);
				List<Object> out = new ArrayList<>();
				double[] last = null;
				for (double[] p : simple) {
					double[] r = { round(p[0], decimals), round(p[1], decimals) };
					if (last == null || last[0] != r[0] || last[1] != r[1]) {
						out.add(List.of(r[0], r[1]));
						last = r;
					}
				}
				if (out.size() >= 4) {
					rings.add(out);
				}
				else if (rings.isEmpty()) {
					break; // the outer ring vanished at this scale
				}
			}
			if (!rings.isEmpty()) {
				kept.add(rings);
			}
		}
		if (kept.isEmpty()) {
			return null;
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("type", kept.size() == 1 ? "Polygon" : "MultiPolygon");
		out.put("coordinates", kept.size() == 1 ? kept.get(0) : kept);
		return out;
	}

	static List<double[]> douglasPeucker(List<double[]> pts, double tolerance) {
		int n = pts.size();
		if (n < 4) {
			return pts;
		}
		boolean[] keep = new boolean[n];
		keep[0] = true;
		keep[n - 1] = true;
		java.util.ArrayDeque<int[]> stack = new java.util.ArrayDeque<>();
		stack.push(new int[] { 0, n - 1 });
		while (!stack.isEmpty()) {
			int[] span = stack.pop();
			double max = -1;
			int index = -1;
			for (int i = span[0] + 1; i < span[1]; i++) {
				double d = distance(pts.get(i), pts.get(span[0]), pts.get(span[1]));
				if (d > max) {
					max = d;
					index = i;
				}
			}
			if (index > 0 && max > tolerance) {
				keep[index] = true;
				stack.push(new int[] { span[0], index });
				stack.push(new int[] { index, span[1] });
			}
		}
		List<double[]> out = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			if (keep[i]) {
				out.add(pts.get(i));
			}
		}
		return out;
	}

	/** Distance from p to segment a-b (to point a when a and b coincide, as for a closed ring's ends). */
	static double distance(double[] p, double[] a, double[] b) {
		double dx = b[0] - a[0];
		double dy = b[1] - a[1];
		double len = dx * dx + dy * dy;
		double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len));
		double x = a[0] + t * dx - p[0];
		double y = a[1] + t * dy - p[1];
		return Math.sqrt(x * x + y * y);
	}

	// ------------------------------------------------------------------ currencies

	/**
	 * Which currencies each country uses (and used, back through the 20th century), from CLDR's currencyData.
	 * Each region lists its currencies in CLDR's order with optional from/to dates; at any date, the first
	 * currency in effect is the main one. Entries CLDR marks tender="false" (not legal tender) are left out.
	 */
	static void prepareCurrencies() throws Exception {
		Document supplemental = xml(download(CLDR_URL + "supplemental/supplementalData.xml"));
		Document english = xml(download(CLDR_URL + "main/en.xml"));

		Map<String, String[]> names = new TreeMap<>(); // code -> [name, symbol]
		NodeList currencyNames = english.getElementsByTagName("currency");
		for (int i = 0; i < currencyNames.getLength(); i++) {
			Element c = (Element) currencyNames.item(i);
			if (!c.getParentNode().getNodeName().equals("currencies")) {
				continue;
			}
			String name = null;
			String symbol = null;
			NodeList children = c.getChildNodes();
			for (int j = 0; j < children.getLength(); j++) {
				if (children.item(j) instanceof Element e && !e.hasAttribute("count") && !e.hasAttribute("alt")) {
					if (e.getTagName().equals("displayName") && name == null) {
						name = e.getTextContent().strip();
					}
					if (e.getTagName().equals("symbol") && symbol == null) {
						symbol = e.getTextContent().strip();
					}
				}
			}
			if (name != null) {
				names.put(c.getAttribute("type"), new String[] { name, symbol == null ? "" : symbol });
			}
		}

		Map<String, List<String>> regions = new TreeMap<>();
		Map<String, Boolean> used = new TreeMap<>();
		NodeList regionNodes = supplemental.getElementsByTagName("region");
		for (int i = 0; i < regionNodes.getLength(); i++) {
			Element region = (Element) regionNodes.item(i);
			String iso = region.getAttribute("iso3166");
			if (!region.getParentNode().getNodeName().equals("currencyData") || !iso.matches("[A-Z]{2}")) {
				continue;
			}
			List<String> entries = new ArrayList<>();
			NodeList currencies = region.getElementsByTagName("currency");
			for (int j = 0; j < currencies.getLength(); j++) {
				Element c = (Element) currencies.item(j);
				if ("false".equals(c.getAttribute("tender"))) {
					continue;
				}
				String to = c.getAttribute("to");
				if (!to.isEmpty() && to.compareTo("1900") < 0) {
					continue; // ended before the timeline starts
				}
				String code = c.getAttribute("iso4217");
				used.put(code, true);
				StringBuilder entry = new StringBuilder("{code: ").append(Json.quote(code));
				if (!c.getAttribute("from").isEmpty()) {
					entry.append(", from: ").append(Json.quote(c.getAttribute("from")));
				}
				if (!to.isEmpty()) {
					entry.append(", to: ").append(Json.quote(to));
				}
				entries.add(entry.append('}').toString());
			}
			if (!entries.isEmpty()) {
				regions.put(iso, entries);
			}
		}

		StringBuilder out = new StringBuilder();
		out.append("# GENERATED by scripts/PrepareMapData.java on ").append(LocalDate.now())
				.append(" from Unicode CLDR ").append(CLDR_RELEASE)
				.append(" (supplementalData.xml currencyData, en.xml currency names).\n")
				.append("# Unicode License v3. For each country, currencies in CLDR order with the dates they were legal tender;\n")
				.append("# at any date the first one in effect is the country's main currency.\n\n");
		out.append("regions:\n");
		regions.forEach((iso, entries) -> {
			out.append("  ").append(Json.quote(iso)).append(":\n");
			for (String e : entries) {
				out.append("    - ").append(e).append('\n');
			}
		});
		out.append("\ncurrencies:\n");
		for (String code : used.keySet()) {
			String[] n = names.getOrDefault(code, new String[] { code, "" });
			out.append("  ").append(Json.quote(code)).append(": {name: ").append(Json.quote(n[0]))
					.append(", symbol: ").append(Json.quote(n[1])).append("}\n");
		}

		Path target = Path.of("src", "main", "resources", "data", "currencies.yml");
		Files.createDirectories(target.getParent());
		Files.writeString(target, out, StandardCharsets.UTF_8);
		System.out.printf("Wrote %d regions and %d currencies to %s%n", regions.size(), used.size(), target);
	}

	// ------------------------------------------------------------------ borders

	/**
	 * Keeps only what the map needs from each Natural Earth feature (code, name, Wikidata id) and rounds
	 * coordinates. Natural Earth's 1:110m/1:50m detail is ~1-10 km, so 2-3 decimals (~1 km / ~110 m) lose nothing visible.
	 */
	@SuppressWarnings("unchecked")
	static void prepareBorders(String sourceFile, String outFile, int decimals) throws Exception {
		Map<String, Object> source = (Map<String, Object>) Json.parse(download(NE_URL + sourceFile));
		List<Object> features = (List<Object>) source.get("features");

		StringBuilder out = new StringBuilder();
		out.append("{\"type\":\"FeatureCollection\",\"source\":")
				.append(Json.quote("Natural Earth " + NATURAL_EARTH_VERSION + " " + sourceFile + " (public domain), trimmed by scripts/PrepareMapData.java"))
				.append(",\"features\":[");
		int written = 0;
		for (Object f : features) {
			Map<String, Object> feature = (Map<String, Object>) f;
			Map<String, Object> props = (Map<String, Object>) feature.get("properties");
			String iso = isoCode(props);
			String adm0 = str(props, "ADM0_A3");
			String code = iso != null ? iso : adm0; // a few places (e.g. Northern Cyprus) have no ISO code
			Object geometry = roundGeometry((Map<String, Object>) feature.get("geometry"), decimals);
			if (geometry == null) {
				continue;
			}
			if (written++ > 0) {
				out.append(',');
			}
			Map<String, Object> keep = new LinkedHashMap<>();
			keep.put("code", code);
			keep.put("iso", iso);
			keep.put("name", str(props, "NAME"));
			keep.put("wikidata", str(props, "WIKIDATAID"));
			out.append("{\"type\":\"Feature\",\"id\":").append(Json.quote(code))
					.append(",\"properties\":").append(Json.write(keep))
					.append(",\"geometry\":").append(Json.write(geometry)).append('}');
		}
		out.append("]}");

		Path target = Path.of("src", "main", "resources", "static", "data", outFile);
		Files.createDirectories(target.getParent());
		Files.writeString(target, out, StandardCharsets.UTF_8);
		System.out.printf("Wrote %d countries to %s (%,d KB)%n", written, target, Files.size(target) / 1024);
	}

	/** Natural Earth's ISO_A2 is "-99" for a few countries (France, Norway, Kosovo); ISO_A2_EH fills those in. */
	static String isoCode(Map<String, Object> props) {
		for (String key : List.of("ISO_A2_EH", "ISO_A2")) {
			String value = str(props, key);
			if (value != null && value.matches("[A-Z]{2}")) {
				return value;
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	static Object roundGeometry(Map<String, Object> geometry, int decimals) {
		String type = (String) geometry.get("type");
		List<Object> coords = (List<Object>) geometry.get("coordinates");
		List<Object> polygons = new ArrayList<>();
		if (type.equals("Polygon")) {
			Object p = roundPolygon(coords, decimals);
			if (p != null) {
				polygons.add(p);
			}
		}
		else if (type.equals("MultiPolygon")) {
			for (Object polygon : coords) {
				Object p = roundPolygon((List<Object>) polygon, decimals);
				if (p != null) {
					polygons.add(p);
				}
			}
		}
		if (polygons.isEmpty()) {
			return null;
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("type", polygons.size() == 1 ? "Polygon" : "MultiPolygon");
		out.put("coordinates", polygons.size() == 1 ? polygons.get(0) : polygons);
		return out;
	}

	/** Rounds each ring and drops points that became duplicates. Returns null if the outer ring collapses. */
	@SuppressWarnings("unchecked")
	static Object roundPolygon(List<Object> rings, int decimals) {
		List<Object> out = new ArrayList<>();
		for (int r = 0; r < rings.size(); r++) {
			List<double[]> ring = new ArrayList<>();
			for (Object point : (List<Object>) rings.get(r)) {
				List<Object> xy = (List<Object>) point;
				double[] p = { round(((Number) xy.get(0)).doubleValue(), decimals), round(((Number) xy.get(1)).doubleValue(), decimals) };
				if (ring.isEmpty() || ring.get(ring.size() - 1)[0] != p[0] || ring.get(ring.size() - 1)[1] != p[1]) {
					ring.add(p);
				}
			}
			if (ring.size() < 4) {
				if (r == 0) {
					return null; // outer ring too small to see at this scale
				}
				continue;
			}
			List<Object> pts = new ArrayList<>();
			for (double[] p : ring) {
				pts.add(List.of(p[0], p[1]));
			}
			out.add(pts);
		}
		return out;
	}

	static double round(double v, int decimals) {
		double f = Math.pow(10, decimals);
		return Math.round(v * f) / f;
	}

	static String str(Map<String, Object> map, String key) {
		Object v = map.get(key);
		return v == null ? null : v.toString();
	}

	// ------------------------------------------------------------------ languages

	static void prepareLanguages() throws Exception {
		Document supplemental = xml(download(CLDR_URL + "supplemental/supplementalData.xml"));
		Document english = xml(download(CLDR_URL + "main/en.xml"));

		Map<String, String> names = new TreeMap<>();
		NodeList languageNames = english.getElementsByTagName("language");
		for (int i = 0; i < languageNames.getLength(); i++) {
			Element e = (Element) languageNames.item(i);
			if (e.getParentNode().getNodeName().equals("languages") && !e.hasAttribute("alt")) {
				names.put(e.getAttribute("type"), e.getTextContent().strip());
			}
		}

		// territory -> population, and language -> best entry (variants like zh_Hant fold into zh)
		Map<String, Long> population = new TreeMap<>();
		Map<String, Map<String, String[]>> spoken = new TreeMap<>();
		NodeList territories = supplemental.getElementsByTagName("territory");
		for (int i = 0; i < territories.getLength(); i++) {
			Element t = (Element) territories.item(i);
			if (!t.getParentNode().getNodeName().equals("territoryInfo") || !t.getAttribute("type").matches("[A-Z]{2}")) {
				continue;
			}
			String code = t.getAttribute("type");
			population.put(code, (long) Double.parseDouble(t.getAttribute("population")));
			Map<String, String[]> langs = spoken.computeIfAbsent(code, k -> new LinkedHashMap<>());
			NodeList entries = t.getElementsByTagName("languagePopulation");
			for (int j = 0; j < entries.getLength(); j++) {
				Element l = (Element) entries.item(j);
				String lang = l.getAttribute("type").split("_")[0];
				double percent = Double.parseDouble(l.getAttribute("populationPercent"));
				String status = l.getAttribute("officialStatus");
				String[] previous = langs.get(lang);
				if (previous == null || Double.parseDouble(previous[0]) < percent) {
					String keptStatus = !status.isEmpty() ? status : (previous != null ? previous[1] : "");
					langs.put(lang, new String[] { Double.toString(percent), keptStatus });
				}
				else if (previous[1].isEmpty() && !status.isEmpty()) {
					previous[1] = status;
				}
			}
		}

		StringBuilder out = new StringBuilder();
		out.append("# GENERATED by scripts/PrepareMapData.java on ").append(LocalDate.now())
				.append(" from Unicode CLDR ").append(CLDR_RELEASE)
				.append(" (supplementalData.xml territoryInfo, en.xml language names).\n")
				.append("# Unicode License v3. Percentages are CLDR's estimates of the share of each country's population\n")
				.append("# that speaks the language (people can speak several, so a country's shares can add up to more than 100).\n\n");
		out.append("territories:\n");
		Map<String, Boolean> used = new TreeMap<>();
		for (var entry : spoken.entrySet()) {
			if (entry.getValue().isEmpty()) {
				continue;
			}
			// Codes are quoted: unquoted YAML reads NO (Norway) and no (Norwegian) as the boolean false.
			out.append("  ").append(Json.quote(entry.getKey())).append(":\n");
			out.append("    population: ").append(population.get(entry.getKey())).append('\n');
			out.append("    languages:\n");
			List<Map.Entry<String, String[]>> sorted = new ArrayList<>(entry.getValue().entrySet());
			sorted.sort((a, b) -> Double.compare(Double.parseDouble(b.getValue()[0]), Double.parseDouble(a.getValue()[0])));
			for (var lang : sorted) {
				used.put(lang.getKey(), true);
				out.append("      - {code: ").append(Json.quote(lang.getKey()))
						.append(", percent: ").append(lang.getValue()[0]);
				if (!lang.getValue()[1].isEmpty()) {
					out.append(", status: ").append(lang.getValue()[1]);
				}
				out.append("}\n");
			}
		}
		out.append("\nlanguages:\n");
		for (String code : used.keySet()) {
			out.append("  ").append(Json.quote(code)).append(": ").append(Json.quote(names.getOrDefault(code, code))).append('\n');
		}

		// English names of every territory, including ones that aren't sovereign states (e.g. Puerto Rico)
		Map<String, String> territoryNames = new TreeMap<>();
		NodeList territoryNodes = english.getElementsByTagName("territory");
		for (int i = 0; i < territoryNodes.getLength(); i++) {
			Element e = (Element) territoryNodes.item(i);
			String type = e.getAttribute("type");
			if (e.getParentNode().getNodeName().equals("territories") && !e.hasAttribute("alt") && type.matches("[A-Z]{2}")) {
				territoryNames.put(type, e.getTextContent().strip());
			}
		}
		out.append("\nterritoryNames:\n");
		for (String code : spoken.keySet()) {
			out.append("  ").append(Json.quote(code)).append(": ").append(Json.quote(territoryNames.getOrDefault(code, code))).append('\n');
		}

		Path target = Path.of("src", "main", "resources", "data", "territory-languages.yml");
		Files.createDirectories(target.getParent());
		Files.writeString(target, out, StandardCharsets.UTF_8);
		System.out.printf("Wrote %d territories and %d languages to %s%n", spoken.size(), used.size(), target);
	}

	static Document xml(String text) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
		factory.setExpandEntityReferences(false);
		return factory.newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
	}

	// ------------------------------------------------------------------ helpers

	static String download(String url) throws IOException, InterruptedException {
		System.out.println("Downloading " + url);
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.header("User-Agent", USER_AGENT)
				.timeout(Duration.ofSeconds(120))
				.GET().build();
		HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() != 200) {
			throw new IOException(url + " returned HTTP " + response.statusCode());
		}
		return response.body();
	}

	/** Just enough JSON for GeoJSON: objects, arrays, strings, numbers, booleans, null. */
	static final class Json {
		private final String s;
		private int i;

		private Json(String s) {
			this.s = s;
		}

		static Object parse(String text) {
			Json p = new Json(text);
			Object value = p.value();
			p.ws();
			if (p.i != p.s.length()) {
				throw p.error("trailing characters");
			}
			return value;
		}

		private Object value() {
			ws();
			char c = s.charAt(i);
			switch (c) {
				case '{': return object();
				case '[': return array();
				case '"': return string();
				case 't': expect("true"); return Boolean.TRUE;
				case 'f': expect("false"); return Boolean.FALSE;
				case 'n': expect("null"); return null;
				default: return number();
			}
		}

		private Map<String, Object> object() {
			Map<String, Object> map = new LinkedHashMap<>();
			i++;
			ws();
			if (s.charAt(i) == '}') {
				i++;
				return map;
			}
			while (true) {
				ws();
				String key = string();
				ws();
				if (s.charAt(i++) != ':') {
					throw error("expected ':'");
				}
				map.put(key, value());
				ws();
				char c = s.charAt(i++);
				if (c == '}') {
					return map;
				}
				if (c != ',') {
					throw error("expected ',' or '}'");
				}
			}
		}

		private List<Object> array() {
			List<Object> list = new ArrayList<>();
			i++;
			ws();
			if (s.charAt(i) == ']') {
				i++;
				return list;
			}
			while (true) {
				list.add(value());
				ws();
				char c = s.charAt(i++);
				if (c == ']') {
					return list;
				}
				if (c != ',') {
					throw error("expected ',' or ']'");
				}
			}
		}

		private String string() {
			if (s.charAt(i++) != '"') {
				throw error("expected string");
			}
			StringBuilder sb = new StringBuilder();
			while (true) {
				char c = s.charAt(i++);
				if (c == '"') {
					return sb.toString();
				}
				if (c != '\\') {
					sb.append(c);
					continue;
				}
				char e = s.charAt(i++);
				switch (e) {
					case 'n' -> sb.append('\n');
					case 't' -> sb.append('\t');
					case 'r' -> sb.append('\r');
					case 'b' -> sb.append('\b');
					case 'f' -> sb.append('\f');
					case 'u' -> {
						sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
						i += 4;
					}
					default -> sb.append(e);
				}
			}
		}

		private Number number() {
			int start = i;
			while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
				i++;
			}
			if (start == i) {
				throw error("unexpected character");
			}
			return Double.parseDouble(s.substring(start, i));
		}

		private void expect(String word) {
			if (!s.startsWith(word, i)) {
				throw error("expected " + word);
			}
			i += word.length();
		}

		private void ws() {
			while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
				i++;
			}
		}

		private IllegalStateException error(String message) {
			return new IllegalStateException("JSON " + message + " at offset " + i);
		}

		static String quote(String v) {
			if (v == null) {
				return "null";
			}
			StringBuilder sb = new StringBuilder("\"");
			for (char c : v.toCharArray()) {
				switch (c) {
					case '"' -> sb.append("\\\"");
					case '\\' -> sb.append("\\\\");
					case '\n' -> sb.append("\\n");
					default -> {
						if (c < 0x20) {
							sb.append(String.format("\\u%04x", (int) c));
						}
						else {
							sb.append(c);
						}
					}
				}
			}
			return sb.append('"').toString();
		}

		@SuppressWarnings("unchecked")
		static String write(Object v) {
			if (v == null) {
				return "null";
			}
			if (v instanceof String str) {
				return quote(str);
			}
			if (v instanceof Double d) {
				return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString(d.longValue()) : String.format(Locale.ROOT, "%s", d);
			}
			if (v instanceof Number || v instanceof Boolean) {
				return v.toString();
			}
			if (v instanceof Map<?, ?> map) {
				StringBuilder sb = new StringBuilder("{");
				boolean first = true;
				for (var e : ((Map<String, Object>) map).entrySet()) {
					if (!first) {
						sb.append(',');
					}
					first = false;
					sb.append(quote(e.getKey())).append(':').append(write(e.getValue()));
				}
				return sb.append('}').toString();
			}
			if (v instanceof List<?> list) {
				StringBuilder sb = new StringBuilder("[");
				for (int k = 0; k < list.size(); k++) {
					if (k > 0) {
						sb.append(',');
					}
					sb.append(write(list.get(k)));
				}
				return sb.append(']').toString();
			}
			throw new IllegalArgumentException("Can't write " + v.getClass());
		}
	}
}
