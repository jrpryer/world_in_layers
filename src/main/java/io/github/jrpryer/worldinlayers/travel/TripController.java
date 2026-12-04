package io.github.jrpryer.worldinlayers.travel;

import java.time.Duration;
import java.util.List;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Dated flights and trips (survey D37):
 * <ul>
 * <li>{@code GET /api/trips?legs=BA286@2027-03-12,BA117@2027-03-13~dg22}: each leg's airports, times, terminals and
 * gates, its status and (around the day) live position and weather, and the connections between legs;</li>
 * <li>{@code GET /api/airports/{code}/walk?from=B22&to=A5}: the walk between two gates, from OpenStreetMap.</li>
 * </ul>
 */
@RestController
class TripController {

	/**
	 * The walk between two gates, or why there isn't one.
	 *
	 * @param temporary asking again later may give a walk (OpenStreetMap's servers were busy)
	 */
	record WalkAnswer(String airport, String from, String to, GateWalks.Walk walk, String problem, boolean temporary, String source) {
	}

	private final Trips trips;
	private final Airports airports;
	private final GateWalks walks;

	TripController(Trips trips, Airports airports, GateWalks walks) {
		this.trips = trips;
		this.airports = airports;
		this.walks = walks;
	}

	@GetMapping("/api/trips")
	ResponseEntity<Trips.TripCard> trip(@RequestParam String legs) {
		List<Trips.LegRequest> requests;
		try {
			requests = Trips.parse(legs);
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}
		return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(15))).body(trips.trip(requests));
	}

	@GetMapping("/api/airports/{code}/walk")
	ResponseEntity<WalkAnswer> walk(@PathVariable String code, @RequestParam String from, @RequestParam String to) {
		if (!from.matches("[A-Za-z0-9 -]{1,10}") || !to.matches("[A-Za-z0-9 -]{1,10}")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Gates are letters and numbers, like B22");
		}
		Airports.Airport airport = airports.find(code)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No airport " + code));
		GateWalks.Answer answer = walks.walk(airport.icao(), airport.lat(), airport.lon(), from.strip(), to.strip());
		return ResponseEntity.ok().cacheControl(answer.temporary() ? CacheControl.noStore() : CacheControl.maxAge(Duration.ofHours(1)))
				.body(new WalkAnswer(airport.iata(), from.strip(), to.strip(), answer.walk(), answer.problem(), answer.temporary(), GateWalks.SOURCE));
	}
}
