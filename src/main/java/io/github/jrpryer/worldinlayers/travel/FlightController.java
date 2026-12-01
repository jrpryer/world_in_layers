package io.github.jrpryer.worldinlayers.travel;

import java.time.Duration;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.travel.Flights.Place;
import io.github.jrpryer.worldinlayers.travel.Flights.Position;
import io.github.jrpryer.worldinlayers.travel.Flights.Route;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code GET /api/flights/{number}}: a flight's card, as close to a flight-tracking app as free data allows:
 * the route and airline, each end's weather and (in the US) FAA delays, the great-circle distance, and while
 * airborne the plane's position, altitude, speed and progress, and the aircraft itself.
 */
@RestController
class FlightController {

	/**
	 * @param airport our airport record for this end, when it's in our file (for its card and runways)
	 * @param status  FAA delays, US airports only
	 */
	record End(Place place, Airports.Airport airport, AviationWeather.Weather weather, FaaStatus.Status status) {
	}

	/** @param progress share of the great-circle distance flown, 0-1, while airborne */
	record Live(Position position, Double progress, Double flownKm) {
	}

	record FlightCard(String number, String callsign, Flights.Airline airline, End origin, End destination, Double distanceKm,
			Live live, Flights.Aircraft aircraft) {
	}

	private final Flights flights;
	private final Airports airports;
	private final AviationWeather weather;
	private final FaaStatus faa;

	FlightController(Flights flights, Airports airports, AviationWeather weather, FaaStatus faa) {
		this.flights = flights;
		this.airports = airports;
		this.weather = weather;
		this.faa = faa;
	}

	@GetMapping("/api/flights/{number}")
	ResponseEntity<FlightCard> flight(@PathVariable String number) {
		String n = Flights.normalise(number);
		if (n == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a flight number or callsign: try something like AA100 or BA117");
		}
		Route known = flights.route(n).orElse(null);
		// no route on record (e.g. a shuttle or charter callsign): still show the plane if it's broadcasting
		Route route = known != null ? known : new Route(n, n, null, null, null);
		Optional<Position> position = flights.position(route.callsignIcao());
		if (known == null && position.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND,
					"No route known for " + n + ", and no plane is broadcasting it now. The free route data covers most airlines' regular flights, but not all.");
		}
		End origin = end(route.origin());
		End destination = end(route.destination());
		Double distance = origin != null && destination != null ? km(route.origin(), route.destination()) : null;
		Live live = position.map(p -> {
			if (distance == null || route.origin() == null) {
				return new Live(p, null, null);
			}
			double flown = km(route.origin().lat(), route.origin().lon(), p.lat(), p.lon());
			double left = km(p.lat(), p.lon(), route.destination().lat(), route.destination().lon());
			return new Live(p, Math.max(0, Math.min(1, flown / (flown + left))), flown);
		}).orElse(null);
		Flights.Aircraft craft = position.flatMap(p -> flights.aircraft(p.hex())).orElse(null);
		return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(15)))
				.body(new FlightCard(route.number(), route.callsignIcao(), route.airline(), origin, destination, distance, live, craft));
	}

	private End end(Place place) {
		if (place == null) {
			return null;
		}
		Airports.Airport ours = airports.find(place.icao()).or(() -> airports.find(place.iata())).orElse(null);
		String iso = place.iso();
		return new End(place, ours, weather.at(place.icao()).orElse(null),
				iso != null && AirportController.FAA_COUNTRIES.contains(iso) && place.iata() != null ? faa.of(place.iata()) : null);
	}

	static double km(Place a, Place b) {
		return km(a.lat(), a.lon(), b.lat(), b.lon());
	}

	/** Great-circle distance (haversine, mean Earth radius 6,371 km). */
	static double km(double lat1, double lon1, double lat2, double lon2) {
		double p1 = Math.toRadians(lat1);
		double p2 = Math.toRadians(lat2);
		double dp = p2 - p1;
		double dl = Math.toRadians(lon2 - lon1);
		double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
		return 2 * 6371 * Math.asin(Math.min(1, Math.sqrt(h)));
	}
}
