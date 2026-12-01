package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
 * A flight by its number, from free community data (no keys, no accounts; the user chose free data only):
 * <ul>
 * <li>route and airline: adsbdb (api.adsbdb.com), which knows the usual route flown under a callsign and
 * takes the airline's IATA form ("AA100") or ICAO form ("AAL100");</li>
 * <li>live position while airborne: adsb.lol (api.adsb.lol, data under the ODbL), a network of volunteer
 * ADS-B receivers, looked up by the ICAO callsign;</li>
 * <li>the aircraft's type, maker and owner: adsbdb's aircraft records, by the transponder's hex code.</li>
 * </ul>
 * Answers are cached: routes for 12 hours, aircraft for a day, positions for 15 seconds. Scheduled and actual
 * times, gates and baggage aren't in free data, so they aren't here.
 */
@Service
public class Flights {

	private static final Logger log = LoggerFactory.getLogger(Flights.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String ADSBDB = "https://api.adsbdb.com/v0/";
	private static final String ADSB_LOL = "https://api.adsb.lol/v2/";
	public static final String SOURCE = "adsbdb (routes, aircraft), adsb.lol (live positions, ODbL)";

	/** "AA100", "AA 100", "AAL100", "U2 1234", "BA1A": an airline code of 2-3 letters or digits, then 1-4 digits and an optional letter. */
	public static final String NUMBER = "[A-Z0-9]{2,3}\\d{1,4}[A-Z]{0,2}";

	/** Anything a plane may broadcast as its callsign (flight numbers, "EZY53MF", or a registration such as "GETET"). */
	public static final String CALLSIGN = "[A-Z0-9]{3,8}";

	public record Airline(String name, String iata, String icao, String radioCallsign) {
	}

	/** An airport as adsbdb gives it (it may be one our airports file doesn't list). */
	public record Place(String icao, String iata, String name, String city, String iso, String country, double lon, double lat) {
	}

	/** @param callsignIcao what the plane broadcasts, e.g. "AAL100" */
	public record Route(String number, String callsignIcao, Airline airline, Place origin, Place destination) {
	}

	/**
	 * @param altitudeFt barometric altitude, null on the ground
	 * @param seenSeconds how long ago a receiver last heard the position
	 */
	public record Position(double lon, double lat, Integer altitudeFt, boolean onGround, Double speedKt, Double track,
			Integer verticalRateFpm, String registration, String type, String hex, double seenSeconds) {
	}

	public record Aircraft(String registration, String type, String icaoType, String manufacturer, String owner, String ownerCountry) {
	}

	/** A plane heard near a place: its callsign (null if it isn't broadcasting one) and where it is. */
	public record Nearby(String callsign, Position position) {
	}

	private record Cached<T>(Optional<T> value, Instant until) {
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private final Map<String, Cached<Route>> routes = new ConcurrentHashMap<>();
	private final Map<String, Cached<Position>> positions = new ConcurrentHashMap<>();
	private final Map<String, Cached<Aircraft>> aircraft = new ConcurrentHashMap<>();

	/** @param offline never contact adsbdb or adsb.lol ({@code aviation.offline=true}, as the tests do) */
	@Autowired
	public Flights(@Value("${aviation.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(15)), offline, Clock.systemUTC());
	}

	Flights(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** "aa 100" -> "AA100"; null when it isn't shaped like a flight number. */
	public static String normalise(String number) {
		if (number == null) {
			return null;
		}
		String n = number.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
		return n.matches(CALLSIGN) ? n : null;
	}

	/** Whether a normalised code is shaped like a flight number, the only kind the route data knows. */
	public static boolean isFlightNumber(String n) {
		return n != null && n.matches(NUMBER);
	}

	public Optional<Route> route(String number) {
		String n = normalise(number);
		if (!isFlightNumber(n)) {
			return Optional.empty();
		}
		return cached(routes, n, Duration.ofHours(12), Duration.ofHours(1), key -> {
			JsonNode r = get(ADSBDB + "callsign/" + key).path("response").path("flightroute");
			if (r.isMissingNode()) {
				return Optional.empty();
			}
			JsonNode a = r.path("airline");
			Airline airline = a.isObject()
					? new Airline(a.path("name").asString(null), a.path("iata").asString(null), a.path("icao").asString(null), a.path("callsign").asString(null))
					: null;
			return Optional.of(new Route(r.path("callsign_iata").asString(key), r.path("callsign_icao").asString(key), airline,
					place(r.path("origin")), place(r.path("destination"))));
		});
	}

	public Optional<Position> position(String callsignIcao) {
		if (callsignIcao == null || !callsignIcao.matches("[A-Z0-9]{3,8}")) {
			return Optional.empty();
		}
		return cached(positions, callsignIcao, Duration.ofSeconds(15), Duration.ofSeconds(15), key -> {
			JsonNode list = get(ADSB_LOL + "callsign/" + key).path("ac");
			JsonNode best = null;
			for (JsonNode ac : list) {
				if (ac.path("lat").isNumber() && (best == null || ac.path("seen_pos").asDouble(99) < best.path("seen_pos").asDouble(99))) {
					best = ac;
				}
			}
			return Optional.ofNullable(best).map(Flights::position);
		});
	}

	private final Map<String, Cached<java.util.List<Nearby>>> around = new ConcurrentHashMap<>();

	/** Planes within {@code nm} nautical miles of a point (e.g. an airport), heard in the last minute; kept 15 s. */
	public java.util.List<Nearby> around(double lat, double lon, int nm) {
		String key = String.format(Locale.ROOT, "%.3f/%.3f/%d", lat, lon, nm);
		return cached(around, key, Duration.ofSeconds(15), Duration.ofSeconds(15), k -> {
			java.util.List<Nearby> planes = new java.util.ArrayList<>();
			JsonNode list = get(String.format(Locale.ROOT, "%spoint/%.4f/%.4f/%d", ADSB_LOL, lat, lon, nm)).path("ac");
			for (JsonNode ac : list) {
				if (ac.path("lat").isNumber() && ac.path("seen_pos").asDouble(99) < 60) {
					String callsign = blank(ac.path("flight").asString(null));
					planes.add(new Nearby(callsign, position(ac)));
				}
			}
			return Optional.of(java.util.List.copyOf(planes));
		}).orElse(java.util.List.of());
	}

	public Optional<Aircraft> aircraft(String hex) {
		if (hex == null || !hex.matches("[0-9a-fA-F]{6}")) {
			return Optional.empty();
		}
		return cached(aircraft, hex.toLowerCase(Locale.ROOT), Duration.ofDays(1), Duration.ofHours(6), key -> {
			JsonNode a = get(ADSBDB + "aircraft/" + key).path("response").path("aircraft");
			if (a.isMissingNode()) {
				return Optional.empty();
			}
			return Optional.of(new Aircraft(a.path("registration").asString(null), a.path("type").asString(null),
					a.path("icao_type").asString(null), a.path("manufacturer").asString(null), a.path("registered_owner").asString(null),
					a.path("registered_owner_country_name").asString(null)));
		});
	}

	static Position position(JsonNode ac) {
		JsonNode alt = ac.path("alt_baro");
		boolean ground = "ground".equals(alt.asString(""));
		return new Position(ac.path("lon").asDouble(), ac.path("lat").asDouble(), alt.isNumber() ? alt.asInt() : null, ground,
				ac.path("gs").isNumber() ? ac.path("gs").asDouble() : null, ac.path("track").isNumber() ? ac.path("track").asDouble() : null,
				ac.path("baro_rate").isNumber() ? ac.path("baro_rate").asInt() : null, blank(ac.path("r").asString(null)),
				blank(ac.path("t").asString(null)), ac.path("hex").asString(null), ac.path("seen_pos").asDouble(0));
	}

	static Place place(JsonNode p) {
		if (!p.isObject()) {
			return null;
		}
		return new Place(p.path("icao_code").asString(null), p.path("iata_code").asString(null), p.path("name").asString(null),
				p.path("municipality").asString(null), p.path("country_iso_name").asString(null), p.path("country_name").asString(null),
				p.path("longitude").asDouble(), p.path("latitude").asDouble());
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

	private JsonNode get(String url) throws IOException, InterruptedException {
		return JSON.readTree(fetcher.get(URI.create(url)));
	}

	@FunctionalInterface
	private interface Lookup<T> {
		Optional<T> fetch(String key) throws IOException, InterruptedException;
	}

	/** One answer per key, kept for {@code keep}; "not found" (HTTP 404) is remembered for {@code keepMissing}. */
	private <T> Optional<T> cached(Map<String, Cached<T>> cache, String key, Duration keep, Duration keepMissing, Lookup<T> lookup) {
		if (offline) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		Cached<T> hit = cache.get(key);
		if (hit != null && hit.until().isAfter(now)) {
			return hit.value();
		}
		Optional<T> value;
		Duration ttl;
		try {
			value = lookup.fetch(key);
			ttl = value.isPresent() ? keep : keepMissing;
		}
		catch (IOException | RuntimeException e) {
			boolean missing = String.valueOf(e.getMessage()).contains("HTTP 404");
			if (!missing) {
				log.info("Flight data for {} unavailable: {}", key, e.getMessage());
			}
			value = Optional.empty();
			ttl = missing ? keepMissing : Duration.ofMinutes(1);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
		if (cache.size() > 5000) {
			cache.clear(); // a crude bound; real use is a handful of flights
		}
		cache.put(key, new Cached<>(value, now.plus(ttl)));
		return value;
	}
}
