package io.github.jrpryer.worldinlayers.travel;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.jrpryer.worldinlayers.travel.Flights.Place;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Dated flights and trips (survey D37): one or more flights, each a number on a date ("BA286@2027-03-12"), strung
 * together. Each leg's airports and times come from AeroDataBox's schedule ({@link Schedules}) where there is one;
 * otherwise from the route usually flown under the number (adsbdb) and the times the visitor typed from their
 * booking, turned into moments with the airports' time zones ({@link AirportZones}, summer time included).
 * Between legs: the connection time, with a warning when it's short.
 * <p>
 * A trip lives in the link: {@code trip=BA286@2027-03-12,BA117@2027-03-13~dg22~ag5}. After a leg's number and
 * date, "~" and a two-letter key add what the visitor typed: {@code dt} / {@code at} departure and arrival time
 * ("1105"), {@code dg} / {@code ag} gates, {@code dm} / {@code am} terminals, {@code fr} / {@code to} airports.
 */
@Service
public class Trips {

	static final int MAX_LEGS = 8;
	static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
	/** Live position, weather and delays are shown from this long before a leg until this long after. */
	static final Duration BEFORE = Duration.ofHours(30);
	static final Duration AFTER = Duration.ofHours(1);

	/** What one part of the link asks for: a number on a date, and anything typed from the booking. */
	public record LegRequest(String number, LocalDate date, LocalTime departs, LocalTime arrives, String departureGate, String arrivalGate,
			String departureTerminal, String arrivalTerminal, String from, String to) {
	}

	/**
	 * A time at one end of a leg.
	 *
	 * @param local  the airport's own date and time, "2027-03-12T11:05"
	 * @param source "schedule" (AeroDataBox) or "booking" (typed by the visitor)
	 */
	public record Moment(Instant utc, String local, String source) {
	}

	/**
	 * One end of a leg.
	 *
	 * @param airport  our airport record, when it's in our file (for its card)
	 * @param expected  the latest expected gate time, when the airline or airport has revised it
	 * @param predicted AeroDataBox's forecast from how this flight usually runs (source "forecast"): only a
	 *                  guess, so it never stands in for the scheduled or expected time
	 * @param actual    the actual take-off or landing time, once it's happened
	 * @param weather   only around the day of travel (the forecast reaches about a day ahead)
	 * @param status    FAA delays, US airports, around the day of travel
	 */
	public record Stop(Place place, Airports.Airport airport, String timeZone, Moment scheduled, Moment expected, Moment predicted,
			Moment actual, String terminal, String gate, String checkInDesk, String baggageBelt, AviationWeather.Weather weather,
			FaaStatus.Status status) {
	}

	/**
	 * One flight of the trip.
	 *
	 * @param request    which part of the link it comes from (one number can fly several legs on a day)
	 * @param source     where its airports and times come from: "schedule", "booking" or "usual route"
	 * @param status     the schedule's word for it (Expected, Boarding, Departed, Delayed, Arrived, Canceled...)
	 * @param minutes    from departure to arrival
	 * @param zoneChange the clock change on arrival, in minutes
	 */
	public record LegCard(int request, String number, LocalDate date, String callsign, Flights.Airline airline, String source, String status,
			boolean codeshare, Stop from, Stop to, Long minutes, Integer zoneChange, Double distanceKm, FlightController.Live live, String aircraft,
			String registration, Instant scheduleAsOf, List<String> notes) {
	}

	/**
	 * The time between two legs.
	 *
	 * @param after  the leg it follows (index into the trip's legs)
	 * @param level  "ok", "tight", "very tight", "missed", "long", "unknown" (a time is missing) or "change airports"
	 * @param advice one line saying why
	 */
	public record Connection(int after, String airport, Long minutes, String level, String advice, boolean international,
			String arrivalGate, String departureGate) {
	}

	/**
	 * @param schedules     whether this site looks schedules up (has an AeroDataBox key)
	 * @param scheduleNote  why some leg has no schedule, when one hasn't (no key, lookups used up, not found)
	 * @param lookupsLeft   this month's schedule lookups left on the site, or null without a key
	 * @param budgetWarning a word when few or none are left ({@code aerodatabox.warn-lookups-left}), else null
	 */
	public record TripCard(List<LegCard> legs, List<Connection> connections, boolean schedules, String scheduleNote, Integer lookupsLeft,
			String budgetWarning) {
	}

	private final Schedules schedules;
	private final Flights flights;
	private final Airports airports;
	private final AirportZones zones;
	private final AviationWeather weather;
	private final FaaStatus faa;
	private final Clock clock;

	@Autowired
	public Trips(Schedules schedules, Flights flights, Airports airports, AirportZones zones, AviationWeather weather, FaaStatus faa) {
		this(schedules, flights, airports, zones, weather, faa, Clock.systemUTC());
	}

	Trips(Schedules schedules, Flights flights, Airports airports, AirportZones zones, AviationWeather weather, FaaStatus faa, Clock clock) {
		this.schedules = schedules;
		this.flights = flights;
		this.airports = airports;
		this.zones = zones;
		this.weather = weather;
		this.faa = faa;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ the link

	private static final Pattern LEG = Pattern.compile("([A-Za-z0-9]{2,3}\\d{1,4}[A-Za-z]{0,2})@(\\d{4}-\\d{2}-\\d{2})((?:~[a-z]{2}[^~,]*)*)");
	private static final Pattern FIELD = Pattern.compile("~([a-z]{2})([^~,]*)");
	private static final Pattern TIME = Pattern.compile("(\\d{1,2}):?(\\d{2})");
	private static final Pattern GATE = Pattern.compile("[A-Za-z0-9-]{1,8}");
	private static final Pattern AIRPORT = Pattern.compile("[A-Za-z0-9]{3,4}");

	/** The link's legs ("BA286@2027-03-12,BA117@2027-03-13~dt0950"), or an error saying what's wrong. */
	public static List<LegRequest> parse(String legs) {
		if (legs == null || legs.isBlank()) {
			throw new IllegalArgumentException("No flights in the trip");
		}
		String[] parts = legs.strip().split(",");
		if (parts.length > MAX_LEGS) {
			throw new IllegalArgumentException("A trip has at most " + MAX_LEGS + " flights");
		}
		List<LegRequest> out = new ArrayList<>();
		for (String part : parts) {
			Matcher m = LEG.matcher(part.strip());
			if (!m.matches()) {
				throw new IllegalArgumentException("Not a flight on a date: \"" + part.strip() + "\" (like BA286@2027-03-12)");
			}
			LocalDate date;
			try {
				date = LocalDate.parse(m.group(2));
			}
			catch (DateTimeParseException e) {
				throw new IllegalArgumentException("Not a date: " + m.group(2));
			}
			LocalTime departs = null;
			LocalTime arrives = null;
			String dg = null, ag = null, dm = null, am = null, fr = null, to = null;
			Matcher f = FIELD.matcher(m.group(3));
			while (f.find()) {
				String value = f.group(2);
				switch (f.group(1)) {
					case "dt" -> departs = time(value);
					case "at" -> arrives = time(value);
					case "dg" -> dg = matching(value, GATE, "a gate");
					case "ag" -> ag = matching(value, GATE, "a gate");
					case "dm" -> dm = matching(value, GATE, "a terminal");
					case "am" -> am = matching(value, GATE, "a terminal");
					case "fr" -> fr = matching(value, AIRPORT, "an airport code").toUpperCase(Locale.ROOT);
					case "to" -> to = matching(value, AIRPORT, "an airport code").toUpperCase(Locale.ROOT);
					default -> throw new IllegalArgumentException("Unknown field ~" + f.group(1));
				}
			}
			out.add(new LegRequest(m.group(1).toUpperCase(Locale.ROOT), date, departs, arrives, dg, ag, dm, am, fr, to));
		}
		return out;
	}

	private static LocalTime time(String value) {
		Matcher t = TIME.matcher(value);
		if (!t.matches() || Integer.parseInt(t.group(1)) > 23 || Integer.parseInt(t.group(2)) > 59) {
			throw new IllegalArgumentException("Not a time: \"" + value + "\" (like 1105 for 11:05)");
		}
		return LocalTime.of(Integer.parseInt(t.group(1)), Integer.parseInt(t.group(2)));
	}

	private static String matching(String value, Pattern pattern, String what) {
		if (!pattern.matcher(value).matches()) {
			throw new IllegalArgumentException("Not " + what + ": \"" + value + "\"");
		}
		return value;
	}

	// ------------------------------------------------------------------ the card

	public TripCard trip(List<LegRequest> requests) {
		Instant now = clock.instant();
		List<LegCard> legs = new ArrayList<>();
		String scheduleNote = null;
		for (int i = 0; i < requests.size(); i++) {
			LegRequest r = requests.get(i);
			Schedules.Answer answer = schedules.flights(r.number(), r.date());
			List<Schedules.Flight> found = pick(answer.flights(), r);
			if (!found.isEmpty()) {
				for (Schedules.Flight f : found) {
					legs.add(fromSchedule(i, r, f, answer, now));
				}
			}
			else {
				if (answer.problem() != null) {
					scheduleNote = scheduleNote == null ? answer.problem() : scheduleNote;
				}
				legs.add(fromBooking(i, r, answer, now));
			}
		}
		// a flight added for an earlier day goes before the later days' ones; on one day they stay as the link lists
		// them, so a connection that's missed (the next flight leaving before this one lands) shows as missed
		legs.sort(Comparator.comparing(LegCard::date));
		List<Connection> connections = new ArrayList<>();
		for (int i = 0; i + 1 < legs.size(); i++) {
			connections.add(connection(i, legs.get(i), legs.get(i + 1)));
		}
		Schedules.Budget budget = schedules.budget();
		return new TripCard(List.copyOf(legs), List.copyOf(connections), schedules.configured(), scheduleNote,
				budget == null ? null : budget.lookupsLeft(), budgetWarning(budget, scheduleNote));
	}

	/** "Only 8 schedule lookups are left…" when the month's lookups are running low or out, else null. */
	static String budgetWarning(Schedules.Budget budget, String scheduleNote) {
		if (budget == null || !budget.low()) {
			return null;
		}
		int n = budget.lookupsLeft();
		if (n == 0) {
			return Schedules.USED_UP.equals(scheduleNote) ? null
					: "This month's free schedule lookups are used up: flights not already looked up need their times typed from the booking.";
		}
		return "Only " + n + " free schedule lookup" + (n == 1 ? " is" : "s are") + " left this month on this site. "
				+ "After that, flights' times are typed from the booking until the month's allowance starts again.";
	}

	/**
	 * The legs of the number that the visitor means: all of that day's, or (with "from" or "to" typed) those
	 * from that airport to that one.
	 */
	static List<Schedules.Flight> pick(List<Schedules.Flight> flights, LegRequest r) {
		List<Schedules.Flight> legs = flights.stream().filter(f -> f.departure() != null && f.arrival() != null)
				.sorted(Comparator.comparing((Schedules.Flight f) -> f.departure().scheduled() == null ? null : f.departure().scheduled().utc(),
						Comparator.nullsLast(Comparator.naturalOrder())))
				.toList();
		int first = 0;
		int last = legs.size() - 1;
		if (r.from() != null) {
			for (int i = 0; i < legs.size(); i++) {
				if (is(legs.get(i).departure().airport(), r.from())) {
					first = i;
					break;
				}
			}
		}
		if (r.to() != null) {
			for (int i = legs.size() - 1; i >= first; i--) {
				if (is(legs.get(i).arrival().airport(), r.to())) {
					last = i;
					break;
				}
			}
		}
		return first <= last ? legs.subList(first, last + 1) : legs;
	}

	private static boolean is(Schedules.Airport a, String code) {
		return a != null && (code.equalsIgnoreCase(a.iata()) || code.equalsIgnoreCase(a.icao()));
	}

	private LegCard fromSchedule(int request, LegRequest r, Schedules.Flight f, Schedules.Answer answer, Instant now) {
		List<String> notes = new ArrayList<>();
		Schedules.Movement d = f.departure();
		Schedules.Movement a = f.arrival();
		Place from = place(d.airport());
		Place to = place(a.airport());
		String fromZone = d.airport().timeZone() != null ? d.airport().timeZone() : zoneName(from);
		String toZone = a.airport().timeZone() != null ? a.airport().timeZone() : zoneName(to);
		Moment dep = moment(d.scheduled());
		Moment arr = moment(a.scheduled());
		Moment depExpected = moment(d.revised());
		Moment arrExpected = moment(a.revised());
		// a gate the schedule gives wins over a typed one (it's the latest word), but the difference is worth saying
		String depGate = typedOr(d.gate(), r.departureGate(), "Departure gate", notes);
		String arrGate = typedOr(a.gate(), r.arrivalGate(), "Arrival gate", notes);
		Instant start = best(dep, depExpected);
		Instant end = best(arr, arrExpected);
		boolean near = near(start, end, r.date(), fromZone, now);
		Stop fromStop = stop(from, fromZone, dep, depExpected, forecast(d.predicted()), moment(d.runway()),
				d.terminal() != null ? d.terminal() : r.departureTerminal(), depGate, d.checkInDesk(), null, near);
		Stop toStop = stop(to, toZone, arr, arrExpected, forecast(a.predicted()), moment(a.runway()),
				a.terminal() != null ? a.terminal() : r.arrivalTerminal(), arrGate, null, a.baggageBelt(), near);
		String callsign = f.callSign() != null ? f.callSign() : flights.route(r.number()).map(Flights.Route::callsignIcao).orElse(null);
		Double km = f.distanceKm() != null ? f.distanceKm() : distance(from, to);
		FlightController.Live live = near ? live(callsign, from, to, km) : null;
		Flights.Airline airline = new Flights.Airline(f.airline(), f.airlineIata(), f.airlineIcao(), null);
		if (f.codeshare()) {
			notes.add("Sold under this number, flown by another airline's flight.");
		}
		return new LegCard(request, f.number() != null ? f.number() : r.number(), r.date(), callsign, airline, "schedule", f.status(),
				f.codeshare(), fromStop, toStop, minutes(start, end), zoneChange(fromZone, toZone, start, end, r.date()), km, live, f.aircraftModel(),
				f.aircraftReg(), answer.asOf(), List.copyOf(notes));
	}

	private LegCard fromBooking(int request, LegRequest r, Schedules.Answer answer, Instant now) {
		List<String> notes = new ArrayList<>();
		Optional<Flights.Route> route = flights.route(r.number());
		Place from = r.from() != null ? ourPlace(r.from()).orElse(null) : route.map(Flights.Route::origin).orElse(null);
		Place to = r.to() != null ? ourPlace(r.to()).orElse(null) : route.map(Flights.Route::destination).orElse(null);
		if (r.from() != null && from == null) {
			notes.add("Airport " + r.from() + " isn't one we know.");
		}
		if (r.to() != null && to == null) {
			notes.add("Airport " + r.to() + " isn't one we know.");
		}
		if (from == null || to == null) {
			notes.add("The route isn't known: type the airports from your booking.");
		}
		else if (r.from() == null || r.to() == null) {
			notes.add("The airports are the ones usually flown under this number; a different day's route may differ.");
		}
		String fromZone = zoneName(from);
		String toZone = zoneName(to);
		Double km = distance(from, to);
		Moment dep = null;
		Moment arr = null;
		if (r.departs() != null && fromZone != null) {
			ZonedDateTime t = ZonedDateTime.of(r.date(), r.departs(), ZoneId.of(fromZone));
			dep = new Moment(t.toInstant(), t.toLocalDateTime().format(LOCAL), "booking");
		}
		if (r.arrives() != null && toZone != null) {
			ZonedDateTime t = arrival(dep == null ? null : dep.utc(), r.date(), r.arrives(), ZoneId.of(toZone), km);
			arr = new Moment(t.toInstant(), t.toLocalDateTime().format(LOCAL), "booking");
		}
		if (dep == null || arr == null) {
			notes.add("Type the departure and arrival times from your booking to time the flight and its connections.");
		}
		Instant start = dep == null ? null : dep.utc();
		Instant end = arr == null ? null : arr.utc();
		String odd = unusualFlightTime(start, end, km);
		if (odd != null) {
			notes.add(odd);
		}
		boolean near = near(start, end, r.date(), fromZone, now);
		Stop fromStop = from == null ? null : stop(from, fromZone, dep, null, null, null, r.departureTerminal(), r.departureGate(), null, null, near);
		Stop toStop = to == null ? null : stop(to, toZone, arr, null, null, null, r.arrivalTerminal(), r.arrivalGate(), null, null, near);
		String callsign = route.map(Flights.Route::callsignIcao).orElse(r.number());
		FlightController.Live live = near ? live(callsign, from, to, km) : null;
		Flights.Airline airline = route.map(Flights.Route::airline).orElse(null);
		String source = dep != null || arr != null ? "booking" : "usual route";
		return new LegCard(request, r.number(), r.date(), callsign, airline, source, null, false, fromStop, toStop, minutes(start, end),
				zoneChange(fromZone, toZone, start, end, r.date()), km, live, live != null ? live.position().type() : null,
				live != null ? live.position().registration() : null, null, List.copyOf(notes));
	}

	/**
	 * The arrival typed as a local time: on the departure date, the day before or one of the two after,
	 * whichever gives a flight time nearest what the distance suggests (about 800 km/h plus half an hour for
	 * taxiing and climbing), or the shortest that's after departure when the distance is unknown.
	 */
	static ZonedDateTime arrival(Instant departs, LocalDate date, LocalTime at, ZoneId zone, Double km) {
		ZonedDateTime best = null;
		double bestScore = Double.MAX_VALUE;
		for (int shift = -1; shift <= 2; shift++) {
			ZonedDateTime t = ZonedDateTime.of(date.plusDays(shift), at, zone);
			if (departs == null) {
				if (shift == 0) {
					return t;
				}
				continue;
			}
			double hours = Duration.between(departs, t.toInstant()).toMinutes() / 60.0;
			if (hours <= 0 || hours > 24) {
				continue;
			}
			double score = km != null ? Math.abs(hours - (km / 800 + 0.5)) : hours;
			if (score < bestScore) {
				bestScore = score;
				best = t;
			}
		}
		return best != null ? best : ZonedDateTime.of(date, at, zone);
	}

	/**
	 * A word when the typed times give a flight far longer or shorter than the distance suggests (a time or
	 * airport typed wrong, most likely), or null.
	 */
	static String unusualFlightTime(Instant start, Instant end, Double km) {
		if (start == null || end == null || km == null) {
			return null;
		}
		long minutes = Duration.between(start, end).toMinutes();
		double usual = (km / 800 + 0.5) * 60;
		if (minutes > 0 && minutes >= usual * 0.5 && minutes <= usual * 1.6 + 60) {
			return null;
		}
		return "The times typed give " + (minutes <= 0 ? "no time" : duration(minutes)) + " in the air; about "
				+ duration(Math.round(usual / 5) * 5) + " is usual for " + Math.round(km) + " km. Check the times and the airports.";
	}

	private Stop stop(Place place, String zone, Moment scheduled, Moment expected, Moment predicted, Moment actual, String terminal, String gate,
			String desk, String belt, boolean near) {
		Airports.Airport ours = airports.find(place.icao()).or(() -> airports.find(place.iata())).orElse(null);
		AviationWeather.Weather w = near && place.icao() != null ? weather.at(place.icao()).orElse(null) : null;
		FaaStatus.Status s = near && place.iso() != null && AirportController.FAA_COUNTRIES.contains(place.iso()) && place.iata() != null
				? faa.of(place.iata()) : null;
		return new Stop(place, ours, zone, scheduled, expected, predicted, actual, terminal, gate, desk, belt, w, s);
	}

	private FlightController.Live live(String callsign, Place from, Place to, Double km) {
		return flights.position(callsign).map(p -> {
			if (from == null || to == null || km == null) {
				return new FlightController.Live(p, null, null);
			}
			double flown = FlightController.km(from.lat(), from.lon(), p.lat(), p.lon());
			double left = FlightController.km(p.lat(), p.lon(), to.lat(), to.lon());
			return new FlightController.Live(p, Math.max(0, Math.min(1, flown / (flown + left))), flown);
		}).orElse(null);
	}

	/**
	 * Whether now is within the leg's live window: from 30 hours before departure to an hour after landing, or
	 * without any times, the day itself in the departure airport's time zone.
	 */
	static boolean near(Instant start, Instant end, LocalDate date, String zone, Instant now) {
		if (start == null && end == null) {
			return date.equals(LocalDate.ofInstant(now, zone != null ? ZoneId.of(zone) : ZoneOffset.UTC));
		}
		Instant from = start != null ? start : end.minus(Duration.ofHours(12));
		Instant to = end != null ? end : start.plus(Duration.ofHours(20));
		return !now.isBefore(from.minus(BEFORE)) && !now.isAfter(to.plus(AFTER));
	}

	// ------------------------------------------------------------------ connections

	/** Rough minimum connection times (minutes): airports set their own, often 45-60 at home and 60-90 abroad. */
	static final int INTERNATIONAL_TIGHT = 90, INTERNATIONAL_VERY_TIGHT = 60, DOMESTIC_TIGHT = 45, DOMESTIC_VERY_TIGHT = 30;

	static Connection connection(int after, LegCard in, LegCard out) {
		Stop landed = in.to();
		Stop leaving = out.from();
		String code = landed != null ? code(landed.place()) : leaving != null ? code(leaving.place()) : null;
		String arrivalGate = landed != null ? landed.gate() : null;
		String departureGate = leaving != null ? leaving.gate() : null;
		if (landed == null || leaving == null) {
			return new Connection(after, code, null, "unknown", "The airports aren't known, so the connection can't be timed.", false,
					arrivalGate, departureGate);
		}
		boolean international = !same(landed.place().iso(), in.from() == null ? null : in.from().place().iso())
				|| !same(leaving.place().iso(), out.to() == null ? null : out.to().place().iso());
		if (!sameAirport(landed.place(), leaving.place())) {
			return new Connection(after, code, minutes(arrival(in).orElse(null), departure(out).orElse(null)), "change airports",
					"You land at " + code(landed.place()) + " and leave from " + code(leaving.place()) + ": allow for getting between the airports.",
					international, arrivalGate, departureGate);
		}
		Optional<Instant> lands = arrival(in);
		Optional<Instant> leaves = departure(out);
		if (lands.isEmpty() || leaves.isEmpty()) {
			return new Connection(after, code, null, "unknown", "Add both flights' times to time the connection.", international,
					arrivalGate, departureGate);
		}
		long minutes = Duration.between(lands.get(), leaves.get()).toMinutes();
		String kind = international ? "an international" : "a domestic";
		int tight = international ? INTERNATIONAL_TIGHT : DOMESTIC_TIGHT;
		int veryTight = international ? INTERNATIONAL_VERY_TIGHT : DOMESTIC_VERY_TIGHT;
		String level;
		String advice;
		if (minutes < 0) {
			level = "missed";
			advice = "The next flight leaves " + duration(-minutes) + " before this one lands.";
		}
		else if (minutes < veryTight) {
			level = "very tight";
			advice = "Very tight for " + kind + " connection. Airports set their own minimum times; check this one's.";
		}
		else if (minutes < tight) {
			level = "tight";
			advice = "Tight for " + kind + " connection. Airports set their own minimum times; check this one's.";
		}
		else if (minutes >= 12 * 60) {
			level = "long";
			advice = "A long wait: " + duration(minutes) + ".";
		}
		else {
			level = "ok";
			advice = "Usually enough for " + kind + " connection.";
		}
		// the level goes by the timetable; a first flight that usually lands late is worth a word
		Moment usually = landed.predicted();
		if (usually != null && landed.actual() == null && landed.expected() == null && minutes >= 0) {
			long late = Duration.between(lands.get(), usually.utc()).toMinutes();
			if (late >= 10) {
				long left = minutes - late;
				advice += " This flight usually lands about " + duration(late) + " late (AeroDataBox's forecast from past flights), which would "
						+ (left >= 0 ? "leave " + duration(left) + "." : "miss the next one.");
			}
		}
		return new Connection(after, code, minutes, level, advice, international, arrivalGate, departureGate);
	}

	/** When a leg leaves: actual, else expected, else scheduled (or typed). */
	static Optional<Instant> departure(LegCard leg) {
		return leg.from() == null ? Optional.empty() : Optional.ofNullable(best(leg.from()));
	}

	static Optional<Instant> arrival(LegCard leg) {
		return leg.to() == null ? Optional.empty() : Optional.ofNullable(best(leg.to()));
	}

	private static Instant best(Stop s) {
		return s.actual() != null ? s.actual().utc() : best(s.scheduled(), s.expected());
	}

	private static Instant best(Moment scheduled, Moment expected) {
		return expected != null ? expected.utc() : scheduled != null ? scheduled.utc() : null;
	}

	static String duration(long minutes) {
		long h = minutes / 60;
		long m = minutes % 60;
		return h == 0 ? m + " min" : m == 0 ? h + " h" : h + " h " + m + " min";
	}

	// ------------------------------------------------------------------ helpers

	private static Long minutes(Instant start, Instant end) {
		return start == null || end == null ? null : Duration.between(start, end).toMinutes();
	}

	/** The clock change from one airport to the other, at departure and arrival (else midday that date), in minutes. */
	static Integer zoneChange(String fromZone, String toZone, Instant start, Instant end, LocalDate date) {
		if (fromZone == null || toZone == null) {
			return null;
		}
		Instant midday = date.atTime(12, 0).toInstant(ZoneOffset.UTC);
		Instant a = start != null ? start : end != null ? end : midday;
		Instant b = end != null ? end : a;
		int before = ZoneId.of(fromZone).getRules().getOffset(a).getTotalSeconds();
		int after = ZoneId.of(toZone).getRules().getOffset(b).getTotalSeconds();
		return (after - before) / 60;
	}

	private static Moment moment(Schedules.Time t) {
		return moment(t, "schedule");
	}

	/** AeroDataBox's forecast from how the flight usually runs. */
	private static Moment forecast(Schedules.Time t) {
		return moment(t, "forecast");
	}

	private static Moment moment(Schedules.Time t, String source) {
		return t == null ? null : new Moment(t.utc(), t.local() != null ? t.local() : LocalDateTime.ofInstant(t.utc(), ZoneOffset.UTC).format(LOCAL),
				source);
	}

	private static String typedOr(String scheduled, String typed, String what, List<String> notes) {
		if (scheduled != null && typed != null && !java.util.Objects.equals(GateWalks.gateKey(scheduled), GateWalks.gateKey(typed))) {
			notes.add(what + " " + scheduled + " is the latest; your booking said " + typed + ".");
		}
		return scheduled != null ? scheduled : typed;
	}

	private Place place(Schedules.Airport a) {
		Airports.Airport ours = airports.find(a.icao()).or(() -> airports.find(a.iata())).orElse(null);
		double lat = a.lat() != null ? a.lat() : ours != null ? ours.lat() : 0;
		double lon = a.lon() != null ? a.lon() : ours != null ? ours.lon() : 0;
		String iso = a.countryCode() != null ? a.countryCode().toUpperCase(Locale.ROOT) : ours != null ? ours.iso() : null;
		return new Place(a.icao(), a.iata(), a.name() != null ? a.name() : ours != null ? ours.name() : null,
				a.city() != null ? a.city() : ours != null ? ours.city() : null, iso, countryName(iso), lon, lat);
	}

	/** An airport typed by its code, from our airports file. */
	private Optional<Place> ourPlace(String code) {
		return airports.find(code).map(a -> new Place(a.icao(), a.iata(), a.name(), a.city(), a.iso(), countryName(a.iso()), a.lon(), a.lat()));
	}

	private String zoneName(Place p) {
		if (p == null) {
			return null;
		}
		return zones.of(p.icao()).or(() -> zones.of(p.iata())).map(ZoneId::getId).orElse(null);
	}

	private static Double distance(Place a, Place b) {
		return a == null || b == null ? null : FlightController.km(a, b);
	}

	private static String countryName(String iso) {
		if (iso == null) {
			return null;
		}
		String name = Locale.of("", iso).getDisplayCountry(Locale.ENGLISH);
		return name.isBlank() || name.equals(iso) ? null : name;
	}

	private static String code(Place p) {
		return p.iata() != null ? p.iata() : p.icao();
	}

	private static boolean same(String a, String b) {
		return a == null || b == null || a.equalsIgnoreCase(b);
	}

	private static boolean sameAirport(Place a, Place b) {
		return (a.icao() != null && a.icao().equalsIgnoreCase(b.icao())) || (a.iata() != null && a.iata().equalsIgnoreCase(b.iata()));
	}
}
