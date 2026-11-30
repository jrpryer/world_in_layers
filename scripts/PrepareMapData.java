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
