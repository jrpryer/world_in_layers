package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The weather at an airport now (METAR) and its forecast (TAF), from the US National Weather Service's
 * Aviation Weather Center Data API (aviationweather.gov, public domain, no key), put into plain words for
 * the airport card. Each airport's answer is kept for 10 minutes: METARs come out about once an hour.
 */
@Service
public class AviationWeather {

	private static final Logger log = LoggerFactory.getLogger(AviationWeather.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String API = "https://aviationweather.gov/api/data/";
	private static final Duration KEEP = Duration.ofMinutes(10);
	public static final String SOURCE = "NOAA Aviation Weather Center (aviationweather.gov)";

	/**
	 * @param observed  when the report was made (ISO instant)
	 * @param category  flight category: VFR, MVFR, IFR or LIFR (null if not given)
	 * @param summary   the category in words, e.g. "Good visibility and high cloud"
	 * @param forecast  the raw TAF, or null
	 */
	public record Weather(String station, String observed, String category, String summary, String conditions, String wind,
			String visibility, String clouds, String temperature, String pressure, String raw, String forecast) {
	}

	private record Cached(Optional<Weather> weather, Instant until) {
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private final Map<String, Cached> cache = new ConcurrentHashMap<>();

	/** @param offline never contact aviationweather.gov ({@code aviation.offline=true}, as the tests do) */
	@Autowired
	public AviationWeather(@Value("${aviation.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(15)), offline, Clock.systemUTC());
	}

	AviationWeather(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** The latest report for an ICAO station such as "KJFK", or empty if there is none or it can't be fetched. */
	public Optional<Weather> at(String icao) {
		if (offline || icao == null || !icao.matches("[A-Z0-9]{4}")) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		Cached cached = cache.get(icao);
		if (cached != null && cached.until().isAfter(now)) {
			return cached.weather();
		}
		Optional<Weather> weather;
		try {
			JsonNode metars = JSON.readTree(fetcher.get(URI.create(API + "metar?ids=" + icao + "&format=json")));
			String taf = null;
			try {
				JsonNode tafs = JSON.readTree(fetcher.get(URI.create(API + "taf?ids=" + icao + "&format=json")));
				taf = tafs.isArray() && !tafs.isEmpty() ? tafs.get(0).path("rawTAF").asString(null) : null;
			}
			catch (IOException | RuntimeException e) {
				// the observation is still worth showing without the forecast
			}
			weather = metars.isArray() && !metars.isEmpty() ? Optional.of(decode(metars.get(0), taf)) : Optional.empty();
		}
		catch (IOException | RuntimeException e) {
			log.info("Weather for {} unavailable: {}", icao, e.getMessage());
			weather = Optional.empty();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
		cache.put(icao, new Cached(weather, now.plus(KEEP)));
		return weather;
	}

	static Weather decode(JsonNode m, String taf) {
		String category = m.path("fltCat").asString(null);
		return new Weather(m.path("icaoId").asString(""), m.path("reportTime").asString(null), category, category(category),
				conditions(m.path("wxString").asString(null)), wind(m.path("wdir"), m.path("wspd"), m.path("wgst")),
				visibility(m.path("visib")), clouds(m.path("clouds")), temperature(m.path("temp"), m.path("dewp")),
				pressure(m.path("altim")), m.path("rawOb").asString(null), taf);
	}

	static String category(String code) {
		if (code == null) {
			return null;
		}
		return switch (code) {
			case "VFR" -> "Good: clear of low cloud, good visibility";
			case "MVFR" -> "Marginal: lowish cloud or haze";
			case "IFR" -> "Poor: low cloud or poor visibility";
			case "LIFR" -> "Very poor: very low cloud or fog";
			default -> null;
		};
	}

	private static final String[] COMPASS = { "north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest" };

	/** "From the northwest (300°) at 13 kt (24 km/h), gusting 22 kt", "Calm", "Variable at 4 kt (7 km/h)" */
	static String wind(JsonNode dir, JsonNode speed, JsonNode gust) {
		if (speed.isMissingNode() || speed.isNull()) {
			return null;
		}
		int kt = speed.asInt();
		if (kt == 0) {
			return "Calm";
		}
		String from = dir.isNumber()
				? "From the " + COMPASS[(int) Math.round(dir.asInt() / 45.0) % 8] + " (" + dir.asInt() + "°)"
				: "Variable";
		String text = from + " at " + kt + " kt (" + Math.round(kt * 1.852) + " km/h)";
		if (gust.isNumber() && gust.asInt() > kt) {
			text += ", gusting " + gust.asInt() + " kt";
		}
		return text;
	}

	/** Statute miles, "10+" or a number: "10+ miles (16+ km)", "0.5 miles (0.8 km)". */
	static String visibility(JsonNode visib) {
		if (visib.isMissingNode() || visib.isNull()) {
			return null;
		}
		String raw = visib.asString().strip();
		boolean plus = raw.endsWith("+");
		try {
			double miles = Double.parseDouble(plus ? raw.substring(0, raw.length() - 1) : raw);
			String km = miles * 1.609 >= 10 ? String.valueOf(Math.round(miles * 1.609)) : String.format(Locale.ROOT, "%.1f", miles * 1.609);
			return trim(miles) + (plus ? "+" : "") + (miles == 1 && !plus ? " mile" : " miles") + " (" + km + (plus ? "+" : "") + " km)";
		}
		catch (NumberFormatException e) {
			return raw;
		}
	}

	private static String trim(double v) {
		return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
	}

	/** "Broken at 4,700 ft; overcast at 9,000 ft", "Clear" */
	static String clouds(JsonNode clouds) {
		if (!clouds.isArray() || clouds.isEmpty()) {
			return null;
		}
		List<String> parts = new ArrayList<>();
		for (JsonNode c : clouds) {
			String cover = c.path("cover").asString("");
			String word = switch (cover) {
				case "FEW" -> "A few clouds";
				case "SCT" -> "Scattered clouds";
				case "BKN" -> "Broken cloud";
				case "OVC" -> "Overcast";
				case "VV", "OVX" -> "Sky obscured";
				case "CLR", "SKC", "NSC", "NCD", "CAVOK" -> "Clear";
				default -> cover;
			};
			if (!parts.isEmpty()) {
				word = word.toLowerCase(Locale.ROOT); // "Broken cloud at 4,700 ft; overcast at 9,000 ft"
			}
			parts.add(c.path("base").isNumber() ? word + " at " + String.format(Locale.ROOT, "%,d", c.path("base").asInt()) + " ft" : word);
		}
		String text = String.join("; ", parts);
		return text.isEmpty() ? null : Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	/** "7 °C (45 °F), dew point −3 °C" */
	static String temperature(JsonNode temp, JsonNode dew) {
		if (!temp.isNumber()) {
			return null;
		}
		String text = celsius(temp.asDouble()) + " (" + Math.round(temp.asDouble() * 9 / 5 + 32) + " °F)";
		return dew.isNumber() ? text + ", dew point " + celsius(dew.asDouble()) : text;
	}

	private static String celsius(double c) {
		long v = Math.round(c);
		return (v < 0 ? "−" + -v : String.valueOf(v)) + " °C";
	}

	/** Altimeter setting in hectopascals: "1020 hPa (30.12 inHg)" */
	static String pressure(JsonNode altim) {
		if (!altim.isNumber()) {
			return null;
		}
		return Math.round(altim.asDouble()) + " hPa (" + String.format(Locale.ROOT, "%.2f", altim.asDouble() / 33.8639) + " inHg)";
	}

	private static final Map<String, String> WEATHER = Map.ofEntries(
			Map.entry("RA", "rain"), Map.entry("SN", "snow"), Map.entry("DZ", "drizzle"), Map.entry("GR", "hail"),
			Map.entry("GS", "small hail"), Map.entry("PL", "ice pellets"), Map.entry("SG", "snow grains"), Map.entry("IC", "ice crystals"),
			Map.entry("UP", "precipitation"), Map.entry("BR", "mist"), Map.entry("FG", "fog"), Map.entry("HZ", "haze"),
			Map.entry("FU", "smoke"), Map.entry("DU", "dust"), Map.entry("SA", "sand"), Map.entry("VA", "volcanic ash"),
			Map.entry("SQ", "squalls"), Map.entry("FC", "funnel cloud"), Map.entry("SS", "sandstorm"), Map.entry("DS", "duststorm"),
			Map.entry("PO", "dust whirls"));

	/** "-RA BR" -> "Light rain, mist"; "+TSRA" -> "Heavy thunderstorm with rain"; "VCSH" -> "Showers nearby" */
	static String conditions(String wx) {
		if (wx == null || wx.isBlank()) {
			return null;
		}
		List<String> parts = new ArrayList<>();
		for (String token : wx.strip().split("\\s+")) {
			String t = token;
			String intensity = "";
			if (t.startsWith("-")) {
				intensity = "light ";
				t = t.substring(1);
			}
			else if (t.startsWith("+")) {
				intensity = "heavy ";
				t = t.substring(1);
			}
			boolean nearby = t.startsWith("VC");
			if (nearby) {
				t = t.substring(2);
			}
			List<String> words = new ArrayList<>();
			String descriptor = "";
			for (String d : List.of("MI", "PR", "BC", "DR", "BL", "SH", "TS", "FZ")) {
				if (t.startsWith(d)) {
					descriptor = d;
					t = t.substring(2);
					break;
				}
			}
			for (int i = 0; i + 2 <= t.length(); i += 2) {
				String w = WEATHER.get(t.substring(i, i + 2));
				if (w != null) {
					words.add(w);
				}
			}
			String what = String.join(" and ", words);
			String phrase = switch (descriptor) {
				case "SH" -> what.isEmpty() ? "showers" : what + " showers";
				case "TS" -> what.isEmpty() ? "thunderstorm" : "thunderstorm with " + what;
				case "FZ" -> "freezing " + what;
				case "BL" -> "blowing " + what;
				case "DR" -> "drifting " + what;
				case "MI" -> "shallow " + what;
				case "BC" -> "patches of " + what;
				case "PR" -> "partial " + what;
				default -> what;
			};
			if (!phrase.isBlank()) {
				parts.add((intensity + phrase + (nearby ? " nearby" : "")).strip());
			}
		}
		String text = String.join(", ", parts);
		return text.isEmpty() ? wx : Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}
}
