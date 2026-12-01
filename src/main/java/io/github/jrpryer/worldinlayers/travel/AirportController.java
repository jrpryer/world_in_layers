package io.github.jrpryer.worldinlayers.travel;

import java.time.Duration;
import java.util.Set;

import io.github.jrpryer.worldinlayers.travel.Airports.Airport;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/airports/{code}}: an airport's card by IATA (JFK) or ICAO (KJFK) code: its facts and
 * runways (OurAirports), the weather now and forecast (aviationweather.gov), and for US airports the FAA's
 * delays and ground stops.
 */
@RestController
class AirportController {

	/** Where the FAA's status feed applies: the US and its territories. */
	static final Set<String> FAA_COUNTRIES = Set.of("US", "PR", "GU", "VI", "AS", "MP");

	/** @param status null outside the FAA's area */
	record AirportCard(Airport airport, AviationWeather.Weather weather, FaaStatus.Status status) {
	}

	private final Airports airports;
	private final AviationWeather weather;
	private final FaaStatus faa;
	private final Flights flights;

	AirportController(Airports airports, AviationWeather weather, FaaStatus faa, Flights flights) {
		this.airports = airports;
		this.weather = weather;
		this.faa = faa;
		this.flights = flights;
	}

	/** Within this many nautical miles of an airport, planes count as its traffic (arrivals line up from about 15 nm). */
	static final int TRAFFIC_NM = 25;

	/**
	 * {@code GET /api/airports/{code}/traffic}: the planes near an airport now, in the air and on the ground, from
	 * volunteer ADS-B receivers (adsb.lol). Empty when nothing is heard or the data can't be fetched.
	 */
	@GetMapping("/api/airports/{code:[A-Za-z0-9]{3,4}}/traffic")
	ResponseEntity<java.util.List<Flights.Nearby>> traffic(@PathVariable String code) {
		return airports.find(code)
				.map(a -> ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofSeconds(15)))
						.body(flights.around(a.lat(), a.lon(), TRAFFIC_NM)))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@GetMapping("/api/airports/{code:[A-Za-z0-9]{3,4}}")
	ResponseEntity<AirportCard> airport(@PathVariable String code) {
		return airports.find(code)
				.map(a -> ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)))
						.body(new AirportCard(a, weather.at(a.icao()).orElse(null),
								FAA_COUNTRIES.contains(a.iso()) ? faa.of(a.iata()) : null)))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}
}
