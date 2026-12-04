package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import io.github.jrpryer.worldinlayers.travel.Airports.Airport;
import io.github.jrpryer.worldinlayers.travel.Airports.Size;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TripsTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);
	private static final HttpFetcher NOTHING = uri -> {
		throw new IOException("no network in tests");
	};

	private static Airport airport(String icao, String iata, String iso, double lon, double lat) {
		return new Airport(icao, iata, iata + " Airport", Size.LARGE, lon, lat, 0, iso, iso + "-X", iata + " City", null, List.of());
	}

	private static final Airports AIRPORTS = new Airports(List.of(
			airport("EGLL", "LHR", "GB", -0.4614, 51.4775),
			airport("LSZH", "ZRH", "CH", 8.5492, 47.4647),
			airport("KSFO", "SFO", "US", -122.375, 37.619),
			airport("KJFK", "JFK", "US", -73.7789, 40.6398),
			airport("KORD", "ORD", "US", -87.9048, 41.9786)));

	private static final AirportZones ZONES = new AirportZones(Map.of(
			"EGLL", ZoneId.of("Europe/London"), "LHR", ZoneId.of("Europe/London"),
			"LSZH", ZoneId.of("Europe/Zurich"), "ZRH", ZoneId.of("Europe/Zurich"),
			"KSFO", ZoneId.of("America/Los_Angeles"), "SFO", ZoneId.of("America/Los_Angeles"),
			"KJFK", ZoneId.of("America/New_York"), "JFK", ZoneId.of("America/New_York"),
			"KORD", ZoneId.of("America/Chicago"), "ORD", ZoneId.of("America/Chicago")));

	/** A site without a schedule key: every leg's times come from the booking. */
	private static final Schedules NO_SCHEDULES = new Schedules(null, null, "test", 0, CLOCK);

	private static Trips trips(Schedules schedules) {
		return new Trips(schedules, new Flights(NOTHING, true, CLOCK), AIRPORTS, ZONES, new AviationWeather(NOTHING, true, CLOCK),
				new FaaStatus(NOTHING, true, CLOCK), CLOCK);
	}

	private static Trips.TripCard trip(String legs) {
		return trips(NO_SCHEDULES).trip(Trips.parse(legs));
	}

	// ---------------------------------------------------------------- the link

	@Test
	void readsEveryPartOfALeg() {
		List<Trips.LegRequest> legs = Trips.parse("lx317@2026-12-20~dt0715~at10:00~dgA1~agB07~dmT2~am1~frlhr~toZRH,BA286@2027-03-12");
		assertThat(legs).hasSize(2);
		Trips.LegRequest first = legs.get(0);
		assertThat(first.number()).isEqualTo("LX317");
		assertThat(first.date()).isEqualTo(LocalDate.of(2026, 12, 20));
		assertThat(first.departs()).isEqualTo(LocalTime.of(7, 15));
		assertThat(first.arrives()).isEqualTo(LocalTime.of(10, 0));
		assertThat(first.departureGate()).isEqualTo("A1");
		assertThat(first.arrivalGate()).isEqualTo("B07");
		assertThat(first.departureTerminal()).isEqualTo("T2");
		assertThat(first.arrivalTerminal()).isEqualTo("1");
		assertThat(first.from()).isEqualTo("LHR");
		assertThat(first.to()).isEqualTo("ZRH");
		assertThat(legs.get(1).departs()).isNull();
		assertThat(legs.get(1).departureGate()).isNull();
	}

	@Test
	void saysWhatIsWrongWithALink() {
		assertThatThrownBy(() -> Trips.parse("")).hasMessageContaining("No flights");
		assertThatThrownBy(() -> Trips.parse("LX317")).hasMessageContaining("Not a flight on a date");
		assertThatThrownBy(() -> Trips.parse("LX317@2026-13-40")).hasMessageContaining("Not a date");
		assertThatThrownBy(() -> Trips.parse("LX317@2026-12-20~dt2460")).hasMessageContaining("Not a time");
		assertThatThrownBy(() -> Trips.parse("LX317@2026-12-20~zz1")).hasMessageContaining("Unknown field");
		assertThatThrownBy(() -> Trips.parse("LX317@2026-12-20~dgTOOLONGGATE")).hasMessageContaining("Not a gate");
		assertThatThrownBy(() -> Trips.parse("LX317@2026-12-20~frLONDON")).hasMessageContaining("Not an airport code");
		assertThatThrownBy(() -> Trips.parse(String.join(",", java.util.Collections.nCopies(9, "LX38@2026-12-20"))))
				.hasMessageContaining("at most 8");
	}

	// ---------------------------------------------------------------- times typed from a booking

	@Test
	void timesTypedFromABookingBecomeExactMomentsWithEachAirportsClock() {
		Trips.TripCard card = trip("LX317@2026-12-20~frLHR~toZRH~dt0715~at1000~agB07,LX38@2026-12-20~frZRH~toSFO~dt1300~at1610~dgA62");
		assertThat(card.schedules()).isFalse();
		assertThat(card.scheduleNote()).isEqualTo(Schedules.NO_KEY);
		Trips.LegCard first = card.legs().get(0);
		assertThat(first.source()).isEqualTo("booking");
		assertThat(first.from().scheduled().utc()).isEqualTo(Instant.parse("2026-12-20T07:15:00Z")); // London is on GMT in December
		assertThat(first.to().scheduled().utc()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z")); // Zurich is an hour ahead
		assertThat(first.minutes()).isEqualTo(105);
		assertThat(first.zoneChange()).isEqualTo(60);
		Trips.LegCard second = card.legs().get(1);
		assertThat(second.minutes()).isEqualTo(12 * 60 + 10);
		assertThat(second.zoneChange()).isEqualTo(-9 * 60);
		assertThat(second.notes()).noneMatch(n -> n.startsWith("The times typed"));

		Trips.Connection c = card.connections().get(0);
		assertThat(c.airport()).isEqualTo("ZRH");
		assertThat(c.minutes()).isEqualTo(180);
		assertThat(c.level()).isEqualTo("ok");
		assertThat(c.international()).isTrue();
		assertThat(c.arrivalGate()).isEqualTo("B07");
		assertThat(c.departureGate()).isEqualTo("A62");
	}

	@Test
	void aMissedConnectionShowsAsMissedNotReordered() {
		// the second flight leaves before the first lands: the legs stay in the order typed
		Trips.TripCard card = trip("LX317@2026-12-20~frLHR~toZRH~dt1015~at1330,LX38@2026-12-20~frZRH~toSFO~dt1300~at1610");
		assertThat(card.legs()).extracting(Trips.LegCard::number).containsExactly("LX317", "LX38");
		assertThat(card.connections().get(0).level()).isEqualTo("missed");
		assertThat(card.connections().get(0).minutes()).isEqualTo(-30);
		assertThat(card.connections().get(0).advice()).contains("30 min before this one lands");
	}

	@Test
	void aFlightOnAnEarlierDayGoesFirst() {
		Trips.TripCard card = trip("LX38@2026-12-21~frZRH~toSFO,LX317@2026-12-20~frLHR~toZRH");
		assertThat(card.legs()).extracting(Trips.LegCard::number).containsExactly("LX317", "LX38");
		assertThat(card.legs()).extracting(Trips.LegCard::request).containsExactly(1, 0); // still pointing at their part of the link
	}

	@Test
	void connectionsAreWarnedAboutByHowShortTheyAre() {
		// international (London to Zurich, then on to San Francisco): tight under 90 minutes, very tight under 60
		assertThat(level("LX317@2026-12-20~frLHR~toZRH~dt0715~at1000,LX38@2026-12-20~frZRH~toSFO~dt1115~at1400")).isEqualTo("tight");
		assertThat(level("LX317@2026-12-20~frLHR~toZRH~dt0715~at1000,LX38@2026-12-20~frZRH~toSFO~dt1045~at1400")).isEqualTo("very tight");
		// domestic (New York to Chicago to San Francisco): tight under 45, very tight under 30
		assertThat(level("AA1@2026-12-20~frJFK~toORD~dt0800~at0930,AA2@2026-12-20~frORD~toSFO~dt1010~at1230")).isEqualTo("tight");
		assertThat(level("AA1@2026-12-20~frJFK~toORD~dt0800~at0930,AA2@2026-12-20~frORD~toSFO~dt0955~at1230")).isEqualTo("very tight");
		assertThat(level("AA1@2026-12-20~frJFK~toORD~dt0800~at0930,AA2@2026-12-20~frORD~toSFO~dt1100~at1330")).isEqualTo("ok");
		assertThat(level("AA1@2026-12-20~frJFK~toORD~dt0800~at0930,AA2@2026-12-21~frORD~toSFO~dt0800~at1030")).isEqualTo("long");
		// landing at one airport and leaving from another
		assertThat(level("LX317@2026-12-20~frLHR~toZRH~dt0715~at1000,AA2@2026-12-20~frORD~toSFO~dt1100~at1330")).isEqualTo("change airports");
		// a time missing
		assertThat(level("LX317@2026-12-20~frLHR~toZRH,LX38@2026-12-20~frZRH~toSFO")).isEqualTo("unknown");
	}

	private static String level(String legs) {
		return trip(legs).connections().get(0).level();
	}

	@Test
	void anUnlikelyFlightTimeIsPointedOut() {
		// London to Zurich in no time at all (the arrival typed as the departure's clock time there): a day, the
		// only positive reading, and a note to check
		Trips.LegCard leg = trip("LX317@2026-12-20~frLHR~toZRH~dt1115~at1215").legs().get(0);
		assertThat(leg.minutes()).isEqualTo(24 * 60);
		assertThat(leg.notes()).anyMatch(n -> n.startsWith("The times typed give 24 h in the air; about 1 h 30 min is usual"));
		assertThat(Trips.unusualFlightTime(Instant.parse("2026-12-20T07:15:00Z"), Instant.parse("2026-12-20T09:00:00Z"), 788.0)).isNull();
		assertThat(Trips.unusualFlightTime(Instant.parse("2026-12-20T07:15:00Z"), Instant.parse("2026-12-20T07:15:00Z"), 788.0))
				.startsWith("The times typed give no time in the air");
		assertThat(Trips.unusualFlightTime(Instant.parse("2026-12-20T07:15:00Z"), null, 788.0)).isNull();
	}

	@Test
	void anArrivalTimeLandsOnTheDayThatFitsTheFlight() {
		// overnight, New York to London: the next morning
		Instant leaves = ZonedDateTime.of(2026, 12, 20, 22, 0, 0, 0, ZoneId.of("America/New_York")).toInstant();
		assertThat(Trips.arrival(leaves, LocalDate.of(2026, 12, 20), LocalTime.of(10, 5), ZoneId.of("Europe/London"), 5540.0).toLocalDate())
				.isEqualTo(LocalDate.of(2026, 12, 21));
		// across the date line eastwards, Auckland to Honolulu: the day before it left
		Instant auckland = ZonedDateTime.of(2026, 12, 21, 0, 30, 0, 0, ZoneId.of("Pacific/Auckland")).toInstant();
		assertThat(Trips.arrival(auckland, LocalDate.of(2026, 12, 21), LocalTime.of(11, 0), ZoneId.of("Pacific/Honolulu"), 7080.0).toLocalDate())
				.isEqualTo(LocalDate.of(2026, 12, 20));
		// no departure time: the date itself
		assertThat(Trips.arrival(null, LocalDate.of(2026, 12, 20), LocalTime.of(6, 0), ZoneId.of("Europe/London"), 5540.0).toLocalDate())
				.isEqualTo(LocalDate.of(2026, 12, 20));
	}

	@Test
	void theClockChangeFollowsSummerTimeOnBothSides() {
		// in the weeks when America has changed its clocks and Europe hasn't, New York is 4 hours behind London
		Instant start = Instant.parse("2027-03-20T10:00:00Z");
		Instant end = Instant.parse("2027-03-20T18:00:00Z");
		assertThat(Trips.zoneChange("Europe/London", "America/New_York", start, end, LocalDate.of(2027, 3, 20))).isEqualTo(-4 * 60);
		assertThat(Trips.zoneChange("Europe/London", "America/New_York", null, null, LocalDate.of(2027, 1, 20))).isEqualTo(-5 * 60);
		assertThat(Trips.zoneChange(null, "America/New_York", start, end, LocalDate.of(2027, 3, 20))).isNull();
	}

	@Test
	void liveDetailsAreShownOnlyAroundTheFlight() {
		Instant leaves = Instant.parse("2026-12-20T07:15:00Z");
		Instant lands = Instant.parse("2026-12-20T09:00:00Z");
		LocalDate date = LocalDate.of(2026, 12, 20);
		assertThat(Trips.near(leaves, lands, date, "Europe/London", Instant.parse("2026-12-19T02:00:00Z"))).isTrue(); // 29 h before
		assertThat(Trips.near(leaves, lands, date, "Europe/London", Instant.parse("2026-12-19T00:00:00Z"))).isFalse(); // 31 h before
		assertThat(Trips.near(leaves, lands, date, "Europe/London", Instant.parse("2026-12-20T09:59:00Z"))).isTrue();
		assertThat(Trips.near(leaves, lands, date, "Europe/London", Instant.parse("2026-12-20T10:01:00Z"))).isFalse();
		// no times: the day itself, in the departure airport's time zone
		assertThat(Trips.near(null, null, date, "Pacific/Auckland", Instant.parse("2026-12-19T12:00:00Z"))).isTrue(); // already the 20th there
		assertThat(Trips.near(null, null, date, "Europe/London", Instant.parse("2026-12-19T12:00:00Z"))).isFalse();
	}

	@Test
	void aWarningWhenTheMonthsLookupsRunLow() {
		assertThat(Trips.budgetWarning(null, null)).isNull(); // no key
		assertThat(Trips.budgetWarning(new Schedules.Budget(11, 358, 380, false), null)).isNull();
		assertThat(Trips.budgetWarning(new Schedules.Budget(10, 360, 380, true), null))
				.startsWith("Only 10 free schedule lookups are left this month on this site.");
		assertThat(Trips.budgetWarning(new Schedules.Budget(1, 378, 380, true), null)).startsWith("Only 1 free schedule lookup is left");
		assertThat(Trips.budgetWarning(new Schedules.Budget(0, 380, 380, true), null)).startsWith("This month's free schedule lookups are used up");
		// said once: the schedule note already says it
		assertThat(Trips.budgetWarning(new Schedules.Budget(0, 380, 380, true), Schedules.USED_UP)).isNull();
		// a site without a key gives no count and no warning
		Trips.TripCard card = trip("LX317@2026-12-20~frLHR~toZRH");
		assertThat(card.lookupsLeft()).isNull();
		assertThat(card.budgetWarning()).isNull();
	}

	// ---------------------------------------------------------------- from a schedule

	private static Schedules.Movement end(String icao, String iata, String zone, String utc, String local, String terminal, String gate) {
		return new Schedules.Movement(new Schedules.Airport(icao, iata, null, null, null, null, null, zone),
				new Schedules.Time(Instant.parse(utc), local), null, null, null, terminal, gate, null, null);
	}

	/** One number flying two legs that day, London to Zurich to San Francisco. */
	private static final List<Schedules.Flight> TWO_LEGS = List.of(
			new Schedules.Flight("LX38", "SWR38", "Expected", false, false, "Swiss", "LX", "SWR",
					end("LSZH", "ZRH", "Europe/Zurich", "2026-12-20T12:00:00Z", "2026-12-20T13:00", "E", "E 22"),
					end("KSFO", "SFO", "America/Los_Angeles", "2026-12-21T00:10:00Z", "2026-12-20T16:10", "I", null), "A330-300", null, 9376.0),
			new Schedules.Flight("LX38", "SWR38", "Expected", false, false, "Swiss", "LX", "SWR",
					end("EGLL", "LHR", "Europe/London", "2026-12-20T07:15:00Z", "2026-12-20T07:15", "2", "A1"),
					end("LSZH", "ZRH", "Europe/Zurich", "2026-12-20T09:00:00Z", "2026-12-20T10:00", "1", "B07"), "A220-300", null, 788.0));

	private static Trips withSchedule(List<Schedules.Flight> flights) {
		Schedules schedules = new Schedules(null, null, "test", 0, CLOCK) {
			@Override
			public synchronized Answer flights(String number, LocalDate date) {
				return new Answer(flights, null, CLOCK.instant());
			}

			@Override
			public boolean configured() {
				return true;
			}
		};
		return trips(schedules);
	}

	@Test
	void aScheduleGivesEveryLegOfTheNumberInOrder() {
		Trips.TripCard card = withSchedule(TWO_LEGS).trip(Trips.parse("LX38@2026-12-20"));
		assertThat(card.schedules()).isTrue();
		assertThat(card.scheduleNote()).isNull();
		assertThat(card.legs()).hasSize(2);
		assertThat(card.legs()).extracting(l -> l.from().place().iata()).containsExactly("LHR", "ZRH");
		assertThat(card.legs()).allMatch(l -> l.source().equals("schedule") && l.request() == 0);
		assertThat(card.legs().get(0).from().place().name()).isEqualTo("LHR Airport"); // filled in from our airports file
		assertThat(card.connections().get(0).minutes()).isEqualTo(180);
		assertThat(card.connections().get(0).departureGate()).isEqualTo("E 22");
	}

	@Test
	void theLegsBetweenTheAirportsTypedArePicked() {
		Trips.TripCard card = withSchedule(TWO_LEGS).trip(Trips.parse("LX38@2026-12-20~frZRH"));
		assertThat(card.legs()).hasSize(1);
		assertThat(card.legs().get(0).to().place().iata()).isEqualTo("SFO");
		assertThat(card.legs().get(0).minutes()).isEqualTo(12 * 60 + 10);
	}

	@Test
	void aForecastIsShownApartAndNeverChangesTheTimetable() {
		// AeroDataBox forecasts the London flight lands 25 minutes late, as it usually does
		Schedules.Flight first = TWO_LEGS.get(1);
		Schedules.Movement a = first.arrival();
		Schedules.Movement late = new Schedules.Movement(a.airport(), a.scheduled(), null, null,
				new Schedules.Time(Instant.parse("2026-12-20T09:25:00Z"), "2026-12-20T10:25"), a.terminal(), a.gate(), null, null);
		Schedules.Flight forecast = new Schedules.Flight(first.number(), first.callSign(), first.status(), false, false, first.airline(),
				first.airlineIata(), first.airlineIcao(), first.departure(), late, first.aircraftModel(), null, first.distanceKm());
		Trips.TripCard card = withSchedule(List.of(TWO_LEGS.get(0), forecast)).trip(Trips.parse("LX38@2026-12-20"));
		Trips.Stop landed = card.legs().get(0).to();
		assertThat(landed.expected()).isNull();
		assertThat(landed.predicted().source()).isEqualTo("forecast");
		assertThat(landed.predicted().local()).isEqualTo("2026-12-20T10:25");
		assertThat(card.legs().get(0).minutes()).isEqualTo(105); // the timetable's, not the forecast's
		Trips.Connection c = card.connections().get(0);
		assertThat(c.minutes()).isEqualTo(180);
		assertThat(c.level()).isEqualTo("ok");
		assertThat(c.advice()).endsWith("This flight usually lands about 25 min late (AeroDataBox's forecast from past flights), "
				+ "which would leave 2 h 35 min.");
	}

	@Test
	void theSchedulesGateWinsButADifferentTypedOneIsMentioned() {
		Trips.LegCard leg = withSchedule(TWO_LEGS).trip(Trips.parse("LX38@2026-12-20~frZRH~dgE21")).legs().get(0);
		assertThat(leg.from().gate()).isEqualTo("E 22");
		assertThat(leg.notes()).contains("Departure gate E 22 is the latest; your booking said E21.");
		// the same gate written differently is no difference
		Trips.LegCard same = withSchedule(TWO_LEGS).trip(Trips.parse("LX38@2026-12-20~frZRH~dgE022")).legs().get(0);
		assertThat(same.notes()).noneMatch(n -> n.contains("your booking said"));
	}
}
