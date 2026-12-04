package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Schedules against the test database (its cache and monthly count) with a stand-in for AeroDataBox: nothing
 * here contacts the real service.
 */
@SpringBootTest
@ActiveProfiles("test")
class SchedulesTest {

	/** AeroDataBox's answer for one flight (its FlightContract, trimmed). */
	static final String LX38 = """
			[{"greatCircleDistance":{"meter":9376180.5,"km":9376.2,"mile":5826.0,"nm":5062.7},
			  "departure":{"airport":{"icao":"LSZH","iata":"ZRH","name":"Zurich","shortName":"Zurich","municipalityName":"Zurich",
			     "location":{"lat":47.4647,"lon":8.54917},"countryCode":"CH","timeZone":"Europe/Zurich"},
			   "scheduledTime":{"utc":"2026-12-20 12:00Z","local":"2026-12-20 13:00+01:00"},
			   "revisedTime":{"utc":"2026-12-20 12:20Z","local":"2026-12-20 13:20+01:00"},
			   "terminal":"E","gate":"E22","checkInDesk":"1-2","quality":["Basic","Live"]},
			  "arrival":{"airport":{"icao":"KSFO","iata":"SFO","name":"San Francisco","municipalityName":"San Francisco",
			     "location":{"lat":37.619,"lon":-122.375},"countryCode":"US","timeZone":"America/Los_Angeles"},
			   "scheduledTime":{"utc":"2026-12-21 00:10Z","local":"2026-12-20 16:10-08:00"},
			   "predictedTime":{"utc":"2026-12-21 00:28Z","local":"2026-12-20 16:28-08:00"},
			   "terminal":"I","baggageBelt":"5","quality":["Basic"]},
			  "lastUpdatedUtc":"2026-12-04 11:00Z","number":"LX 38","callSign":"SWR38","status":"Expected","codeshareStatus":"IsOperator",
			  "isCargo":false,"aircraft":{"model":"Airbus A330-300","reg":"HB-JHA"},"airline":{"name":"Swiss","iata":"LX","icao":"SWR"}}]""";

	private static final String SERVICE = "test-aerodatabox";
	private static final LocalDate DAY = LocalDate.of(2026, 12, 20);

	@Autowired
	private JdbcClient jdbc;

	/** Starts 2026-12-04 12:00 UTC; each look moves it on 2 s, so the rate limit never waits. */
	private final MovingClock clock = new MovingClock(Instant.parse("2026-12-04T12:00:00Z"));
	private final List<String> asked = new ArrayList<>();
	private Schedules.Api answers = path -> new Schedules.Reply(200, LX38);
	private final Schedules.Api api = path -> {
		asked.add(path);
		return answers.get(path);
	};

	@BeforeEach
	void emptyTheCache() {
		jdbc.sql("DELETE FROM flight_schedule").update();
		jdbc.sql("DELETE FROM api_usage WHERE service = :s").param("s", SERVICE).update();
		jdbc.sql("DELETE FROM api_quota WHERE service = :s").param("s", SERVICE).update();
	}

	private Schedules schedules(int monthlyUnits) {
		return new Schedules(jdbc, api, SERVICE, monthlyUnits, clock);
	}

	@Test
	void readsAeroDataBoxsAnswer() {
		Schedules.Answer answer = schedules(380).flights("LX38", DAY);
		assertThat(asked).containsExactly("/flights/number/LX38/2026-12-20?withAircraftImage=false&withLocation=false&dateLocalRole=Departure");
		assertThat(answer.problem()).isNull();
		assertThat(answer.flights()).hasSize(1);
		Schedules.Flight f = answer.flights().get(0);
		assertThat(f.number()).isEqualTo("LX38");
		assertThat(f.callSign()).isEqualTo("SWR38");
		assertThat(f.codeshare()).isFalse();
		assertThat(f.airline()).isEqualTo("Swiss");
		assertThat(f.aircraftModel()).isEqualTo("Airbus A330-300");
		assertThat(f.distanceKm()).isEqualTo(9376.2);
		assertThat(f.departure().airport().timeZone()).isEqualTo("Europe/Zurich");
		assertThat(f.departure().airport().lat()).isEqualTo(47.4647);
		assertThat(f.departure().scheduled().utc()).isEqualTo(Instant.parse("2026-12-20T12:00:00Z"));
		assertThat(f.departure().scheduled().local()).isEqualTo("2026-12-20T13:00");
		assertThat(f.departure().revised().utc()).isEqualTo(Instant.parse("2026-12-20T12:20:00Z"));
		assertThat(f.departure().gate()).isEqualTo("E22");
		assertThat(f.departure().checkInDesk()).isEqualTo("1-2");
		assertThat(f.arrival().scheduled().local()).isEqualTo("2026-12-20T16:10");
		assertThat(f.arrival().baggageBelt()).isEqualTo("5");
		assertThat(f.arrival().predicted().local()).isEqualTo("2026-12-20T16:28");
		assertThat(f.arrival().revised()).isNull();
		assertThat(f.arrival().gate()).isNull();
	}

	@Test
	void anAnswerIsKeptAndCountedOnce() {
		Schedules schedules = schedules(380);
		schedules.flights("LX38", DAY);
		Schedules.Answer again = schedules.flights("LX38", DAY);
		assertThat(asked).hasSize(1);
		assertThat(again.flights()).hasSize(1);
		assertThat(again.asOf()).isBefore(clock.instant());
		assertThat(schedules.usage()).containsExactly(2, 380);
		// a flight 16 days ahead is kept a week; asked again after that
		clock.skip(Duration.ofDays(8));
		schedules.flights("LX38", DAY);
		assertThat(asked).hasSize(2);
	}

	@Test
	void noFlightThatDayIsKeptTooButAskedAgainSooner() {
		answers = path -> new Schedules.Reply(204, "");
		Schedules schedules = schedules(380);
		Schedules.Answer none = schedules.flights("LX38", DAY);
		assertThat(none.flights()).isEmpty();
		assertThat(none.problem()).isNull();
		schedules.flights("LX38", DAY);
		assertThat(asked).hasSize(1);
		clock.skip(Duration.ofHours(25));
		schedules.flights("LX38", DAY);
		assertThat(asked).hasSize(2);
	}

	@Test
	void lookupsStopAtTheMonthsAllowance() {
		Schedules schedules = schedules(4); // two lookups
		schedules.flights("LX38", DAY);
		schedules.flights("LX40", DAY);
		Schedules.Answer third = schedules.flights("LX52", DAY);
		assertThat(third.problem()).isEqualTo(Schedules.USED_UP);
		assertThat(asked).hasSize(2);
		assertThat(schedules.usage()).containsExactly(4, 4);
		// what was already looked up is still answered
		assertThat(schedules.flights("LX38", DAY).flights()).hasSize(1);
		// a new month, a new allowance
		clock.skip(Duration.ofDays(30));
		assertThat(schedules.flights("LX52", DAY).problem()).isNull();
	}

	@Test
	void aFailedLookupCostsNothing() {
		answers = path -> new Schedules.Reply(500, "{\"message\":\"oops\"}");
		Schedules schedules = schedules(380);
		assertThat(schedules.flights("LX38", DAY).problem()).isEqualTo(Schedules.FAILED);
		answers = path -> {
			throw new IOException("timed out");
		};
		assertThat(schedules.flights("LX38", DAY).problem()).isEqualTo(Schedules.FAILED);
		assertThat(schedules.usage()).containsExactly(0, 380);
		assertThat(asked).hasSize(2); // a failure isn't kept: asked again
	}

	@Test
	void whenAeroDataBoxSaysTheMonthIsUsedUpItIs() {
		answers = path -> new Schedules.Reply(402, "{\"message\":\"Your plan is expired and/or included monthly API units ... exhausted\"}");
		Schedules schedules = schedules(380);
		assertThat(schedules.flights("LX38", DAY).problem()).isEqualTo(Schedules.USED_UP);
		assertThat(schedules.usage()).containsExactly(380, 380);
		answers = path -> new Schedules.Reply(200, LX38);
		assertThat(schedules.flights("LX40", DAY).problem()).isEqualTo(Schedules.USED_UP);
		assertThat(asked).hasSize(1);
	}

	@Test
	void lookupsLeftFollowThePlansCountAndWarnWhenFew() {
		Schedules schedules = schedules(380);
		assertThat(schedules.budget()).isEqualTo(new Schedules.Budget(190, 0, 380, false));
		// the key is also used elsewhere: after this lookup the plan says 50 of its 400 units are left
		answers = path -> new Schedules.Reply(200, LX38, new Schedules.Quota(400, 50, 86_400));
		schedules.flights("LX38", DAY);
		assertThat(schedules.budget()).isEqualTo(new Schedules.Budget(15, 350, 380, false));
		answers = path -> new Schedules.Reply(200, LX38, new Schedules.Quota(400, 40, 86_400));
		schedules.flights("LX40", DAY);
		assertThat(schedules.budget()).isEqualTo(new Schedules.Budget(10, 360, 380, true));
		answers = path -> new Schedules.Reply(200, LX38, new Schedules.Quota(400, 22, 86_400));
		schedules.flights("LX52", DAY);
		assertThat(schedules.budget().lookupsLeft()).isEqualTo(1);
		answers = path -> new Schedules.Reply(200, LX38, new Schedules.Quota(400, 20, 86_400));
		schedules.flights("LX54", DAY);
		assertThat(schedules.budget()).isEqualTo(new Schedules.Budget(0, 380, 380, true));
		// none left by the plan's count: not asked
		assertThat(schedules.flights("LX56", DAY).problem()).isEqualTo(Schedules.USED_UP);
		assertThat(asked).hasSize(4);
		// once the plan's month starts again, its old count no longer holds (this site's own count does)
		clock.skip(Duration.ofDays(2));
		assertThat(schedules.budget()).isEqualTo(new Schedules.Budget(186, 8, 380, false));
	}

	@Test
	void thePlansCountIsReadFromRapidApisHeaders() {
		java.util.function.BiPredicate<String, String> all = (a, b) -> true;
		assertThat(Schedules.quota(java.net.http.HttpHeaders.of(java.util.Map.of(
				"x-ratelimit-api-units-limit", List.of("400"), "X-RateLimit-API-Units-Remaining", List.of("396"),
				"X-RateLimit-API-Units-Reset", List.of("2678077"), "X-RateLimit-Requests-Remaining", List.of("1598")), all)))
				.isEqualTo(new Schedules.Quota(400, 396, 2_678_077));
		assertThat(Schedules.quota(java.net.http.HttpHeaders.of(java.util.Map.of("X-RateLimit-Requests-Remaining", List.of("1598")), all))).isNull();
		assertThat(Schedules.quota(java.net.http.HttpHeaders.of(java.util.Map.of(
				"X-RateLimit-API-Units-Limit", List.of("lots"), "X-RateLimit-API-Units-Remaining", List.of("396"),
				"X-RateLimit-API-Units-Reset", List.of("10")), all))).isNull();
	}

	@Test
	void schedulesReachAYearEitherWay() {
		Schedules schedules = schedules(380);
		assertThat(schedules.flights("LX38", LocalDate.of(2028, 1, 1)).problem()).isEqualTo(Schedules.OUT_OF_REACH);
		assertThat(schedules.flights("LX38", LocalDate.of(2025, 11, 1)).problem()).isEqualTo(Schedules.OUT_OF_REACH);
		assertThat(asked).isEmpty();
	}

	@Test
	void withoutAKeyThereAreNoLookups() {
		Schedules none = new Schedules(jdbc, null, SERVICE, 380, clock);
		assertThat(none.configured()).isFalse();
		assertThat(none.flights("LX38", DAY).problem()).isEqualTo(Schedules.NO_KEY);
		assertThat(none.budget()).isNull();
	}

	@Test
	void answersStayFreshForLongerTheFurtherAwayTheFlightIs() {
		LocalDate today = LocalDate.of(2026, 12, 4);
		assertThat(Schedules.freshFor(today, today, true)).isEqualTo(Duration.ofHours(1));
		assertThat(Schedules.freshFor(today.plusDays(3), today, true)).isEqualTo(Duration.ofHours(12));
		assertThat(Schedules.freshFor(today.plusDays(10), today, true)).isEqualTo(Duration.ofDays(2));
		assertThat(Schedules.freshFor(today.plusDays(60), today, true)).isEqualTo(Duration.ofDays(7));
		assertThat(Schedules.freshFor(today.minusDays(5), today, true)).isEqualTo(Duration.ofDays(7));
		assertThat(Schedules.freshFor(today, today, false)).isEqualTo(Duration.ofHours(3));
		assertThat(Schedules.freshFor(today.plusDays(20), today, false)).isEqualTo(Duration.ofHours(24));
	}

	@Test
	void theKeySaysWhichMarketplaceSoldIt() {
		assertThat(Schedules.Via.of("auto", "0f8fad5b-d9cb-469f-a165-70867728950e")).isEqualTo(Schedules.Via.DIRECT);
		assertThat(Schedules.Via.of("", "a".repeat(50))).isEqualTo(Schedules.Via.RAPIDAPI);
		assertThat(Schedules.Via.of("api.market", "anything")).isEqualTo(Schedules.Via.APIMARKET);
		assertThat(Schedules.Via.of("rapidapi", "0f8fad5b-d9cb-469f-a165-70867728950e")).isEqualTo(Schedules.Via.RAPIDAPI);
		// the usage count is per key, never named by the key itself
		assertThat(Schedules.service("secret-key")).startsWith("aerodatabox-").doesNotContain("secret");
		assertThat(Schedules.service("one")).isNotEqualTo(Schedules.service("two"));
	}

	@Test
	void timesAreReadInEitherOfAeroDataBoxsForms() {
		assertThat(Schedules.moment("2027-03-12 11:05Z").toInstant()).isEqualTo(Instant.parse("2027-03-12T11:05:00Z"));
		assertThat(Schedules.moment("2027-03-12 11:05+01:00").toInstant()).isEqualTo(Instant.parse("2027-03-12T10:05:00Z"));
		assertThat(Schedules.moment("2027-03-12T11:05:00-08:00").toInstant()).isEqualTo(Instant.parse("2027-03-12T19:05:00Z"));
		assertThat(Schedules.parse(null)).isEmpty();
		assertThat(Schedules.parse("[]")).isEmpty();
	}

	/** A clock that moves on 2 seconds each time it's read, and can skip ahead. */
	static final class MovingClock extends Clock {
		private Instant now;

		MovingClock(Instant start) {
			this.now = start;
		}

		void skip(Duration d) {
			now = now.plus(d);
		}

		@Override
		public synchronized Instant instant() {
			now = now.plusSeconds(2);
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}
}
