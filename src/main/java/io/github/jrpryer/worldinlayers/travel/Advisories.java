package io.github.jrpryer.worldinlayers.travel;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Travel advice from four governments, each about the rest of the world, put on one 1-4 scale:
 * <ol>
 * <li>normal precautions;</li>
 * <li>increased caution (or advice against travel to parts);</li>
 * <li>reconsider travel / avoid non-essential travel (or against all travel to parts);</li>
 * <li>do not travel.</li>
 * </ol>
 * Sources (all free, no keys): the US State Department's advisories feed (public domain); the UK Foreign,
 * Commonwealth & Development Office's travel advice via the GOV.UK Content API (Open Government Licence; one
 * request per country, so it's fetched slowly in the background); Global Affairs Canada's open data (Open
 * Government Licence - Canada); and the German Federal Foreign Office's open data. Refreshed twice a day in
 * the background; until the first refresh finishes there's simply no advice to show.
 */
@Service
public class Advisories implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(Advisories.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** A government that publishes travel advice, by its ISO code. */
	public enum Issuer {
		US("United States", "US Department of State", "https://travel.state.gov/content/travel/en/traveladvisories/traveladvisories.html"),
		GB("United Kingdom", "UK Foreign, Commonwealth & Development Office", "https://www.gov.uk/foreign-travel-advice"),
		CA("Canada", "Global Affairs Canada", "https://travel.gc.ca/travelling/advisories"),
		DE("Germany", "German Federal Foreign Office", "https://www.auswaertiges-amt.de/de/service/laender");

		public final String country;
		public final String office;
		public final String home;

		Issuer(String country, String office, String home) {
			this.country = country;
			this.office = office;
			this.home = home;
		}
	}

	/** @param text the issuer's own words, e.g. "Level 4: Do Not Travel" */
	public record Advisory(String iso, int level, String text, String url) {
	}

	public static final String[] LEVELS = { "", "Normal precautions", "Increased caution", "Reconsider travel", "Do not travel" };

	private final HttpFetcher fetcher;
	private final boolean offline;
	private volatile Map<Issuer, Map<String, Advisory>> advice = Map.of();
	private volatile Instant updated;
	private final ScheduledExecutorService background;

	/** @param offline never fetch advice ({@code advisories.offline=true}, as the tests do) */
	@Autowired
	public Advisories(@Value("${advisories.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(30)), offline);
	}

	Advisories(HttpFetcher fetcher, boolean offline) {
		this.fetcher = fetcher;
		this.offline = offline;
		if (offline) {
			background = null;
			return;
		}
		background = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "travel-advisories");
			t.setDaemon(true);
			return t;
		});
		background.scheduleWithFixedDelay(this::refresh, 10, Duration.ofHours(12).toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public void destroy() {
		if (background != null) {
			background.shutdownNow();
		}
	}

	/** What one government advises, by destination ISO code (empty until loaded). */
	public Map<String, Advisory> from(Issuer issuer) {
		return advice.getOrDefault(issuer, Map.of());
	}

	public Instant updated() {
		return updated;
	}

	/** Fetches every source; one that fails keeps its previous advice. */
	public void refresh() {
		Map<Issuer, Map<String, Advisory>> next = new LinkedHashMap<>(advice);
		for (Issuer issuer : Issuer.values()) {
			try {
				Map<String, Advisory> fetched = switch (issuer) {
					case US -> unitedStates();
					case GB -> unitedKingdom();
					case CA -> canada();
					case DE -> germany();
				};
				if (!fetched.isEmpty()) {
					next.put(issuer, Map.copyOf(fetched));
					advice = Map.copyOf(next); // each source shows as soon as it's in
				}
				log.info("Travel advice from {}: {} destinations", issuer, fetched.size());
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			catch (Exception e) {
				log.info("Travel advice from {} unavailable: {}", issuer, e.getMessage());
			}
		}
		updated = Instant.now();
	}

	// ---------------------------------------------------------------- the sources

	private static final Pattern US_ITEM = Pattern.compile(
			"<item>\\s*<title>([^<]*?)\\s*-\\s*Level\\s*(\\d)\\s*:\\s*([^<]*)</title>\\s*<link>([^<]*)</link>", Pattern.DOTALL);
	private static final Pattern US_CODE = Pattern.compile("destination\\.([a-z]{3})\\.html");

	/** "Japan - Level 1: Exercise Normal Precautions", linked to destination.jpn.html (ISO 3166 alpha-3). */
	Map<String, Advisory> unitedStates() throws Exception {
		String rss = new String(fetcher.get(URI.create("https://travel.state.gov/_res/rss/TAsTWs.xml")), StandardCharsets.UTF_8);
		Map<String, Advisory> out = new HashMap<>();
		Matcher m = US_ITEM.matcher(rss);
		while (m.find()) {
			Matcher code = US_CODE.matcher(m.group(4));
			String iso = code.find() ? ISO3.get(code.group(1)) : null;
			if (iso == null) {
				iso = isoForName(m.group(1));
			}
			if (iso != null) {
				int level = Integer.parseInt(m.group(2));
				out.put(iso, new Advisory(iso, level, "Level " + level + ": " + m.group(3).strip(), m.group(4).strip()));
			}
		}
		return out;
	}

	/** GOV.UK: the list of countries, then each one's alert_status (a list; the strongest counts). */
	Map<String, Advisory> unitedKingdom() throws Exception {
		JsonNode index = JSON.readTree(fetcher.get(URI.create("https://www.gov.uk/api/content/foreign-travel-advice")));
		Map<String, Advisory> out = new HashMap<>();
		for (JsonNode child : index.path("links").path("children")) {
			String name = child.path("details").path("country").path("name").asString("");
			String path = child.path("base_path").asString("");
			String iso = isoForName(name);
			if (iso == null || path.isEmpty()) {
				continue;
			}
			Thread.sleep(150); // gently: one request per country, in the background
			JsonNode page = JSON.readTree(fetcher.get(URI.create("https://www.gov.uk/api/content" + path)));
			int level = 1;
			String text = "No advice against travel";
			for (JsonNode status : page.path("details").path("alert_status")) {
				String s = status.asString("");
				int l = switch (s) {
					case "avoid_all_travel_to_whole_country" -> 4;
					case "avoid_all_travel_to_parts", "avoid_all_but_essential_travel_to_whole_country" -> 3;
					case "avoid_all_but_essential_travel_to_parts" -> 2;
					default -> 1;
				};
				if (l > level) {
					level = l;
					text = "Advise against " + s.replace("avoid_", "").replace("_to_whole_country", "").replace("_to_parts", " to parts of the country")
							.replace("all_but_essential_travel", "all but essential travel").replace("all_travel", "all travel");
				}
			}
			out.put(iso, new Advisory(iso, level, text, "https://www.gov.uk" + path));
		}
		return out;
	}

	/** Canada: advisory-state 0 (normal precautions) to 3 (avoid all travel). */
	Map<String, Advisory> canada() throws Exception {
		JsonNode data = JSON.readTree(fetcher.get(URI.create("https://data.international.gc.ca/travel-voyage/index-alpha-eng.json"))).path("data");
		Map<String, Advisory> out = new HashMap<>();
		for (Map.Entry<String, JsonNode> e : data.properties()) {
			JsonNode c = e.getValue();
			String iso = c.path("country-iso").asString(e.getKey());
			int level = Math.max(1, Math.min(4, c.path("advisory-state").asInt(0) + 1));
			String text = c.path("eng").path("advisory-text").asString(LEVELS[level]);
			String slug = c.path("eng").path("url-slug").asString("");
			out.put(iso, new Advisory(iso, level, text, slug.isEmpty() ? Issuer.CA.home : "https://travel.gc.ca/destinations/" + slug));
		}
		return out;
	}

	/** Germany: travel warnings (Reisewarnung) for the whole country or parts, and advice against travel. */
	Map<String, Advisory> germany() throws Exception {
		JsonNode response = JSON.readTree(fetcher.get(URI.create("https://www.auswaertiges-amt.de/opendata/travelwarning"))).path("response");
		Map<String, Advisory> out = new HashMap<>();
		for (Map.Entry<String, JsonNode> e : response.properties()) {
			JsonNode c = e.getValue();
			String iso = c.path("countryCode").asString("");
			if (!iso.matches("[A-Z]{2}")) {
				continue;
			}
			int level;
			String text;
			if (c.path("warning").asBoolean()) {
				level = 4;
				text = "Travel warning: do not travel";
			}
			else if (c.path("partialWarning").asBoolean()) {
				level = 3;
				text = "Travel warning for parts of the country";
			}
			else if (c.path("situationWarning").asBoolean()) {
				level = 3;
				text = "Travel advised against";
			}
			else if (c.path("situationPartWarning").asBoolean()) {
				level = 2;
				text = "Travel to parts advised against";
			}
			else {
				level = 1;
				text = "No travel warning";
			}
			out.put(iso, new Advisory(iso, level, text, Issuer.DE.home));
		}
		return out;
	}

	// ---------------------------------------------------------------- country names and codes

	/** ISO 3166 alpha-3 (lower case) -> alpha-2. */
	static final Map<String, String> ISO3 = new HashMap<>();
	/** Folded English country names -> alpha-2. */
	static final Map<String, String> NAMES = new HashMap<>();

	static {
		for (String iso2 : Locale.getISOCountries()) {
			Locale l = Locale.of("", iso2);
			try {
				ISO3.put(l.getISO3Country().toLowerCase(Locale.ROOT), iso2);
			}
			catch (Exception e) {
				// a few codes have no alpha-3
			}
			NAMES.put(fold(l.getDisplayCountry(Locale.ENGLISH)), iso2);
		}
		ISO3.put("kos", "XK");
		ISO3.put("xkx", "XK");
		// names the sources use that differ from Java's English names
		Map<String, String> aliases = Map.ofEntries(
				Map.entry("the gambia", "GM"), Map.entry("gambia", "GM"), Map.entry("ivory coast", "CI"), Map.entry("cote d ivoire", "CI"),
				Map.entry("democratic republic of the congo", "CD"), Map.entry("congo", "CG"), Map.entry("republic of the congo", "CG"),
				Map.entry("burma", "MM"), Map.entry("burma myanmar", "MM"), Map.entry("myanmar", "MM"), Map.entry("macao", "MO"), Map.entry("hong kong", "HK"),
				Map.entry("the occupied palestinian territories", "PS"), Map.entry("palestinian territories", "PS"), Map.entry("kosovo", "XK"),
				Map.entry("north korea", "KP"), Map.entry("south korea", "KR"), Map.entry("russia", "RU"), Map.entry("syria", "SY"),
				Map.entry("vietnam", "VN"), Map.entry("laos", "LA"), Map.entry("iran", "IR"), Map.entry("taiwan", "TW"), Map.entry("tanzania", "TZ"),
				Map.entry("bolivia", "BO"), Map.entry("venezuela", "VE"), Map.entry("moldova", "MD"), Map.entry("czech republic", "CZ"),
				Map.entry("turkey", "TR"), Map.entry("turkiye", "TR"), Map.entry("micronesia", "FM"), Map.entry("brunei", "BN"),
				Map.entry("cape verde", "CV"), Map.entry("eswatini", "SZ"), Map.entry("curacao", "CW"), Map.entry("vatican city", "VA"),
				Map.entry("bonaire st eustatius saba", "BQ"), Map.entry("saint helena ascension and tristan da cunha", "SH"),
				Map.entry("pitcairn island", "PN"), Map.entry("british virgin islands", "VG"), Map.entry("us virgin islands", "VI"),
				Map.entry("south georgia and the south sandwich islands", "GS"), Map.entry("british antarctic territory", "AQ"),
				Map.entry("antarctica", "AQ"), Map.entry("western sahara", "EH"), Map.entry("north macedonia", "MK"),
				Map.entry("the bahamas", "BS"), Map.entry("bahamas", "BS"), Map.entry("timor leste", "TL"), Map.entry("east timor", "TL"),
				Map.entry("saint martin", "MF"), Map.entry("sint maarten", "SX"), Map.entry("saint maarten", "SX"),
				Map.entry("falkland islands", "FK"), Map.entry("british indian ocean territory", "IO"), Map.entry("mainland china", "CN"),
				Map.entry("china", "CN"), Map.entry("united states", "US"), Map.entry("usa", "US"), Map.entry("uk", "GB"));
		aliases.forEach((name, iso) -> NAMES.put(fold(name), iso));
	}

	static String isoForName(String name) {
		return name == null ? null : NAMES.get(fold(name));
	}

	/** "Saint Kitts & Nevis", "St Kitts and Nevis" and "St. Kitts and Nevis" all fold the same way. */
	static String fold(String name) {
		String s = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
				.replace("&", " and ").replaceAll("\\bst\\.?\\s", "saint ").replaceAll("[^a-z ]+", " ").replaceAll("\\s+", " ").strip();
		if (s.startsWith("the ") && !s.equals("the gambia") && !s.equals("the bahamas")) {
			s = s.substring(4);
		}
		return s;
	}
}
