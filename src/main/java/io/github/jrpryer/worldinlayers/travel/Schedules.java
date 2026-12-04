package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A flight number's flights on one date, with their scheduled and expected times, terminals, gates and baggage
 * belts, from AeroDataBox (survey D37; the user chose its free Basic plan for dated flights, 2026-12-04). The plan
 * allows 400 units a month and a lookup costs 2, and this is a public site, so:
 * <ul>
 * <li>answers are kept in the database ({@code flight_schedule}) and asked again only when they may have changed
 * (hourly around the day of travel, every few days for flights weeks ahead), and deleted after 7 days, as the
 * plan's terms allow;</li>
 * <li>units are counted per month ({@code api_usage}) and lookups stop at {@code aerodatabox.monthly-units} (380,
 * below the plan's 400 because its month starts on the day of subscribing, not the 1st);</li>
 * <li>calls are at least a second apart (the plan's rate limit).</li>
 * </ul>
 * Without a key ({@code aerodatabox.key}) there are no lookups and a trip's times come from the visitor.
 */
@Service
public class Schedules {

	private static final Logger log = LoggerFactory.getLogger(Schedules.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	public static final String SOURCE = "AeroDataBox";
	/** The usage row's name: per key (a short hash, never the key), so a new key starts with its own count. */
	static String service(String key) {
		return "aerodatabox-" + Integer.toHexString(key.strip().hashCode());
	}
	/** Units per flight-on-a-date lookup (a "Tier 2" call). */
	static final int COST = 2;
	/** How far back and ahead the free plan's schedules reach. */
	static final int REACH_DAYS = 365;
	/** How long the plan's terms let answers be kept. */
	static final Duration KEEP = Duration.ofDays(7);

	public static final String NO_KEY = "Scheduled times aren't available on this site: type them from your booking.";
	public static final String USED_UP = "This month's free schedule lookups are used up: type the times from your booking.";
	public static final String FAILED = "The schedule service didn't answer: try again later, or type the times from your booking.";
	public static final String OUT_OF_REACH = "Schedules reach a year back and a year ahead.";

	/** The marketplaces that sell AeroDataBox, each with its own address and key header. */
	public enum Via {
		RAPIDAPI("https://aerodatabox.p.rapidapi.com"), DIRECT("https://api.aerodatabox.com"),
		APIMARKET("https://prod.api.market/api/v1/aedbx/aerodatabox");

		final String base;

		Via(String base) {
			this.base = base;
		}

		/** "auto" reads the key: AeroDataBox's own keys are UUIDs; RapidAPI's are 50 letters and digits. */
		static Via of(String setting, String key) {
			if (setting == null || setting.isBlank() || setting.equalsIgnoreCase("auto")) {
				return key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}") ? DIRECT : RAPIDAPI;
			}
			return valueOf(setting.strip().toUpperCase(Locale.ROOT).replace(".", "").replace("-", ""));
		}
	}

	/** One call to the API: a path under its address, answered with an HTTP status and body. */
	@FunctionalInterface
	interface Api {
		Reply get(String path) throws IOException, InterruptedException;
	}

	/** @param quota what the plan says is left, when the reply says (RapidAPI's do); else null */
	record Reply(int status, String body, Quota quota) {

		Reply(int status, String body) {
			this(status, body, null);
		}
	}

	/**
	 * The plan's own count of units, from a reply's {@code X-RateLimit-API-Units-*} headers: it includes calls
	 * made with the same key from anywhere else.
	 *
	 * @param resetSeconds how long until the plan's month starts again
	 */
	record Quota(int limit, int remaining, long resetSeconds) {
	}

	/**
	 * What's left of this month's lookups: the smaller of what the plan says (while its month lasts) and this
	 * site's own count.
	 *
	 * @param low at or under {@code aerodatabox.warn-lookups-left}
	 */
	public record Budget(int lookupsLeft, int unitsUsed, int monthlyUnits, boolean low) {
	}

	/** @param local the airport's own date and time, "2027-03-12T11:05" */
	public record Time(Instant utc, String local) {
	}

	/** @param timeZone IANA name, e.g. "Europe/London" */
	public record Airport(String icao, String iata, String name, String city, String countryCode, Double lat, Double lon, String timeZone) {
	}

	/**
	 * One end of a flight.
	 *
	 * @param revised   the latest expected (or actual) gate time
	 * @param runway    the expected or actual take-off / landing time
	 * @param predicted AeroDataBox's own forecast from how the flight has run before (given even weeks ahead)
	 */
	public record Movement(Airport airport, Time scheduled, Time revised, Time runway, Time predicted, String terminal, String gate,
			String checkInDesk, String baggageBelt) {
	}

	/**
	 * @param status    AeroDataBox's word for it: Expected, CheckIn, Boarding, GateClosed, Departed, EnRoute, Delayed,
	 *                  Approaching, Arrived, Canceled, Diverted, CanceledUncertain or Unknown
	 * @param codeshare sold under this number but flown by another airline's flight
	 */
	public record Flight(String number, String callSign, String status, boolean codeshare, boolean cargo, String airline, String airlineIata,
			String airlineIcao, Movement departure, Movement arrival, String aircraftModel, String aircraftReg, Double distanceKm) {
	}

	/**
	 * @param problem why there's nothing to go on (no key, the month's lookups used up, the service failed); null
	 *                when AeroDataBox answered, even if with no flights that day
	 * @param asOf    when AeroDataBox gave this answer
	 */
	public record Answer(List<Flight> flights, String problem, Instant asOf) {

		static Answer because(String problem) {
			return new Answer(List.of(), problem, null);
		}
	}

	private final JdbcClient jdbc;
	private final Api api;
	private final String service;
	private final int monthlyUnits;
	private final int warnLookupsLeft;
	private final Clock clock;
	private Instant lastCall = Instant.EPOCH;

	@Autowired
	public Schedules(JdbcClient jdbc, @Value("${aerodatabox.key:}") String key, @Value("${aerodatabox.via:auto}") String via,
			@Value("${aerodatabox.monthly-units:380}") int monthlyUnits, @Value("${aerodatabox.warn-lookups-left:10}") int warnLookupsLeft,
			@Value("${aviation.offline:false}") boolean offline) {
		this(jdbc, offline || key.isBlank() ? null : http(Via.of(via, key.strip()), key.strip()), service(key), monthlyUnits, warnLookupsLeft,
				Clock.systemUTC());
	}

	Schedules(JdbcClient jdbc, Api api, String service, int monthlyUnits, Clock clock) {
		this(jdbc, api, service, monthlyUnits, 10, clock);
	}

	Schedules(JdbcClient jdbc, Api api, String service, int monthlyUnits, int warnLookupsLeft, Clock clock) {
		this.jdbc = jdbc;
		this.api = api;
		this.service = service;
		this.monthlyUnits = monthlyUnits;
		this.warnLookupsLeft = warnLookupsLeft;
		this.clock = clock;
	}

	/** Whether there's a key to look schedules up with. */
	public boolean configured() {
		return api != null;
	}

	/**
	 * The flights numbered {@code number} ("BA286") that depart on {@code date} (the departure airport's own
	 * date): usually one, more where one number flies several legs.
	 */
	public synchronized Answer flights(String number, LocalDate date) {
		if (api == null) {
			return Answer.because(NO_KEY);
		}
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
		if (date.isBefore(today.minusDays(REACH_DAYS)) || date.isAfter(today.plusDays(REACH_DAYS))) {
			return Answer.because(OUT_OF_REACH);
		}
		jdbc.sql("DELETE FROM flight_schedule WHERE fetched_at < :old").param("old", at(now.minus(KEEP))).update();
		Optional<Stored> kept = jdbc.sql("SELECT fetched_at, body FROM flight_schedule WHERE number = :n AND date_local = :d")
				.param("n", number).param("d", date)
				.query((rs, i) -> new Stored(rs.getObject("fetched_at", OffsetDateTime.class).toInstant(), rs.getString("body")))
				.optional();
		if (kept.isPresent() && kept.get().fetched().plus(freshFor(date, today, kept.get().body() != null)).isAfter(now)) {
			return kept.get().answer();
		}
		if (unitsUsed(now) + COST > monthlyUnits || !charge(COST)) {
			// out of lookups: an older answer (at most a week old) beats none
			return kept.map(Stored::answer).orElse(Answer.because(USED_UP));
		}
		Reply reply;
		try {
			waitForRateLimit();
			reply = api.get("/flights/number/" + URLEncoder.encode(number, StandardCharsets.UTF_8) + "/" + date
					+ "?withAircraftImage=false&withLocation=false&dateLocalRole=Departure");
		}
		catch (IOException e) {
			refund(COST);
			log.info("AeroDataBox unavailable for {} on {}: {}", number, date, e.getMessage());
			return kept.map(Stored::answer).orElse(Answer.because(FAILED));
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			refund(COST);
			return Answer.because(FAILED);
		}
		if (reply.quota() != null) {
			storeQuota(reply.quota(), now);
		}
		switch (reply.status()) {
			case 200, 204 -> {
				String body = reply.status() == 200 && reply.body() != null && !reply.body().isBlank() ? reply.body() : null;
				List<Flight> flights;
				try {
					flights = parse(body);
				}
				catch (RuntimeException e) {
					log.warn("AeroDataBox's answer for {} on {} couldn't be read: {}", number, date, e.getMessage());
					return Answer.because(FAILED);
				}
				store(number, date, now, flights.isEmpty() ? null : body);
				Budget left = budget();
				if (left.low()) {
					log.warn("AeroDataBox: {} schedule lookups left this month ({} of {} units used)", left.lookupsLeft(), left.unitsUsed(),
							left.monthlyUnits());
				}
				return new Answer(flights, null, now);
			}
			case 402 -> {
				// the plan's own count says the month is used up (its month may start mid-way through ours)
				exhaust();
				log.warn("AeroDataBox says this month's units are used up");
				return kept.map(Stored::answer).orElse(Answer.because(USED_UP));
			}
			default -> {
				refund(COST);
				log.warn("AeroDataBox answered HTTP {} for {} on {}: {}", reply.status(), number, date,
						reply.body() == null ? "" : reply.body().substring(0, Math.min(200, reply.body().length())));
				return kept.map(Stored::answer).orElse(Answer.because(FAILED));
			}
		}
	}

	/** Units spent this month by this site's own count, and the most there may be. */
	public int[] usage() {
		int used = jdbc.sql("SELECT units FROM api_usage WHERE service = :s AND month = :m").param("s", service).param("m", month())
				.query(Integer.class).optional().orElse(0);
		return new int[] { used, monthlyUnits };
	}

	/** What's left of this month's lookups, or null without a key. */
	public Budget budget() {
		if (api == null) {
			return null;
		}
		int used = Math.min(monthlyUnits, unitsUsed(clock.instant()));
		int left = (monthlyUnits - used) / COST;
		return new Budget(left, used, monthlyUnits, left <= warnLookupsLeft);
	}

	/**
	 * Units used this month: the plan's own count while its month lasts (it includes the key's use from anywhere),
	 * or this site's, whichever is more.
	 */
	private int unitsUsed(Instant now) {
		int ours = usage()[0];
		int plans = jdbc.sql("SELECT units_limit - units_remaining FROM api_quota WHERE service = :s AND resets_at > :now")
				.param("s", service).param("now", at(now)).query(Integer.class).optional().orElse(0);
		return Math.max(ours, plans);
	}

	private void storeQuota(Quota quota, Instant now) {
		jdbc.sql("""
				INSERT INTO api_quota (service, units_limit, units_remaining, resets_at, seen_at) VALUES (:s, :l, :r, :reset, :now)
				ON CONFLICT (service) DO UPDATE SET units_limit = EXCLUDED.units_limit, units_remaining = EXCLUDED.units_remaining,
				  resets_at = EXCLUDED.resets_at, seen_at = EXCLUDED.seen_at""")
				.param("s", service).param("l", quota.limit()).param("r", quota.remaining())
				.param("reset", at(now.plusSeconds(quota.resetSeconds()))).param("now", at(now)).update();
	}

	/**
	 * How long an answer stays good: an hour around the day of travel (delays, gates), longer the further away
	 * the flight is, a week once it's past. "None that day" is asked again sooner, in case the schedule is loaded
	 * late.
	 */
	static Duration freshFor(LocalDate date, LocalDate today, boolean found) {
		long days = ChronoUnit.DAYS.between(today, date);
		if (days < -1) {
			return KEEP;
		}
		if (!found) {
			return days > 1 ? Duration.ofHours(24) : Duration.ofHours(3);
		}
		if (days <= 1) {
			return Duration.ofHours(1);
		}
		if (days <= 3) {
			return Duration.ofHours(12);
		}
		return days <= 14 ? Duration.ofDays(2) : KEEP;
	}

	private record Stored(Instant fetched, String body) {

		Answer answer() {
			return new Answer(parse(body), null, fetched);
		}
	}

	private void store(String number, LocalDate date, Instant now, String body) {
		jdbc.sql("""
				INSERT INTO flight_schedule (number, date_local, fetched_at, body) VALUES (:n, :d, :t, :b)
				ON CONFLICT (number, date_local) DO UPDATE SET fetched_at = EXCLUDED.fetched_at, body = EXCLUDED.body""")
				.param("n", number).param("d", date).param("t", at(now)).param("b", body).update();
	}

	/** Takes {@code cost} units from this month's allowance, or says there aren't enough left. */
	private boolean charge(int cost) {
		return jdbc.sql("""
				INSERT INTO api_usage (service, month, units) VALUES (:s, :m, :c)
				ON CONFLICT (service, month) DO UPDATE SET units = api_usage.units + :c WHERE api_usage.units + :c <= :limit
				RETURNING units""")
				.param("s", service).param("m", month()).param("c", cost).param("limit", monthlyUnits)
				.query(Integer.class).optional().isPresent();
	}

	/** Gives back units for a call that didn't use any (refused, failed). */
	private void refund(int cost) {
		jdbc.sql("UPDATE api_usage SET units = greatest(0, units - :c) WHERE service = :s AND month = :m")
				.param("c", cost).param("s", service).param("m", month()).update();
	}

	private void exhaust() {
		jdbc.sql("""
				INSERT INTO api_usage (service, month, units) VALUES (:s, :m, :limit)
				ON CONFLICT (service, month) DO UPDATE SET units = greatest(api_usage.units, :limit)""")
				.param("s", service).param("m", month()).param("limit", monthlyUnits).update();
	}

	private LocalDate month() {
		return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).withDayOfMonth(1);
	}

	private void waitForRateLimit() throws InterruptedException {
		long wait = Duration.between(clock.instant(), lastCall.plusMillis(1100)).toMillis();
		if (wait > 0) {
			Thread.sleep(wait);
		}
		lastCall = clock.instant();
	}

	private static OffsetDateTime at(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}

	// ------------------------------------------------------------------ AeroDataBox's answer

	/** A list of flights as AeroDataBox gives them (FlightContract); none for a null body. */
	static List<Flight> parse(String body) {
		if (body == null) {
			return List.of();
		}
		JsonNode list = JSON.readTree(body);
		List<Flight> flights = new ArrayList<>();
		for (JsonNode f : list.isArray() ? list : JSON.createArrayNode()) {
			JsonNode a = f.path("airline");
			JsonNode craft = f.path("aircraft");
			JsonNode km = f.path("greatCircleDistance").path("km");
			flights.add(new Flight(text(f, "number") == null ? null : text(f, "number").replace(" ", ""), text(f, "callSign"),
					text(f, "status"), "IsCodeshared".equals(text(f, "codeshareStatus")), f.path("isCargo").asBoolean(false),
					text(a, "name"), text(a, "iata"), text(a, "icao"), movement(f.path("departure")), movement(f.path("arrival")),
					text(craft, "model"), text(craft, "reg"), km.isNumber() ? km.asDouble() : null));
		}
		return flights;
	}

	private static Movement movement(JsonNode m) {
		if (!m.isObject()) {
			return null;
		}
		JsonNode a = m.path("airport");
		JsonNode where = a.path("location");
		Airport airport = new Airport(text(a, "icao"), text(a, "iata"), text(a, "name"), text(a, "municipalityName"), text(a, "countryCode"),
				where.path("lat").isNumber() ? where.path("lat").asDouble() : null, where.path("lon").isNumber() ? where.path("lon").asDouble() : null,
				text(a, "timeZone"));
		return new Movement(airport, time(m.path("scheduledTime")), time(m.path("revisedTime")), time(m.path("runwayTime")),
				time(m.path("predictedTime")), text(m, "terminal"), text(m, "gate"), text(m, "checkInDesk"), text(m, "baggageBelt"));
	}

	private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

	/** {"utc": "2027-03-12 11:05Z", "local": "2027-03-12 11:05+00:00"}, or null. */
	static Time time(JsonNode t) {
		String local = text(t, "local");
		String utc = text(t, "utc");
		if (local == null && utc == null) {
			return null;
		}
		try {
			OffsetDateTime there = local != null ? moment(local) : null;
			Instant instant = utc != null ? moment(utc).toInstant() : there.toInstant();
			return new Time(instant, there != null ? there.format(LOCAL) : null);
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}

	/** "2027-03-12 11:05Z", "2027-03-12 11:05+01:00" or ISO "2027-03-12T11:05:00+01:00". */
	static OffsetDateTime moment(String text) {
		return OffsetDateTime.parse(text.strip().replace(' ', 'T'));
	}

	private static String text(JsonNode node, String field) {
		JsonNode v = node.path(field);
		return v.isString() && !v.asString().isBlank() ? v.asString().strip() : null;
	}

	// ------------------------------------------------------------------ HTTP

	static Api http(Via via, String key) {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
		return path -> {
			HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(via.base + path))
					.header("User-Agent", HttpFetcher.USER_AGENT)
					.header("Accept", "application/json")
					.timeout(Duration.ofSeconds(25))
					.GET();
			switch (via) {
				case RAPIDAPI -> request.header("X-RapidAPI-Key", key).header("X-RapidAPI-Host", "aerodatabox.p.rapidapi.com");
				case DIRECT -> request.header("X-Api-Key", key);
				case APIMARKET -> request.header("x-api-market-key", key);
			}
			HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			return new Reply(response.statusCode(), response.body(), quota(response.headers()));
		};
	}

	/** The plan's unit count from RapidAPI's headers (X-RateLimit-API-Units-Limit, -Remaining, -Reset), or null. */
	static Quota quota(HttpHeaders headers) {
		try {
			OptionalLong limit = headers.firstValueAsLong("X-RateLimit-API-Units-Limit");
			OptionalLong remaining = headers.firstValueAsLong("X-RateLimit-API-Units-Remaining");
			OptionalLong reset = headers.firstValueAsLong("X-RateLimit-API-Units-Reset");
			if (limit.isEmpty() || remaining.isEmpty() || reset.isEmpty()) {
				return null;
			}
			return new Quota((int) limit.getAsLong(), (int) Math.max(0, remaining.getAsLong()), reset.getAsLong());
		}
		catch (NumberFormatException e) {
			return null;
		}
	}
}
