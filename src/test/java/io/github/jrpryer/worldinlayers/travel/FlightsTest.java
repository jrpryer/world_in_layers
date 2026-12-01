package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class FlightsTest {

	private static final String ROUTE = """
			{"response":{"flightroute":{"callsign":"AA100","callsign_icao":"AAL100","callsign_iata":"AA100",
			 "airline":{"name":"American Airlines","icao":"AAL","iata":"AA","country":"United States","callsign":"AMERICAN"},
			 "origin":{"country_iso_name":"US","country_name":"United States","iata_code":"JFK","icao_code":"KJFK","latitude":40.6398,"longitude":-73.7789,"municipality":"New York","name":"John F Kennedy International Airport"},
			 "destination":{"country_iso_name":"GB","country_name":"United Kingdom","iata_code":"LHR","icao_code":"EGLL","latitude":51.4706,"longitude":-0.46194,"municipality":"London","name":"London Heathrow Airport"}}}}""";

	private static final String LIVE = """
			{"ac":[{"hex":"a1b2c3","flight":"AAL100  ","r":"N101NN","t":"B77W","alt_baro":36000,"gs":520.4,"track":61.2,"baro_rate":0,"lat":50.1,"lon":-30.2,"seen_pos":3.1},
			       {"hex":"a1b2c3","flight":"AAL100  ","alt_baro":"ground","lat":40.6,"lon":-73.7,"seen_pos":40}]}""";

	private static final String AIRCRAFT = """
			{"response":{"aircraft":{"type":"777 323ER","icao_type":"B77W","manufacturer":"Boeing","mode_s":"A1B2C3","registration":"N101NN",
			 "registered_owner_country_name":"United States","registered_owner":"American Airlines"}}}""";

	private final List<String> asked = new ArrayList<>();

	private final HttpFetcher fake = uri -> {
		String url = uri.toString();
		asked.add(url);
		String body;
		if (url.contains("callsign/AA100") || url.contains("adsbdb.com/v0/callsign/AAL100")) {
			body = ROUTE;
		}
		else if (url.contains("adsb.lol/v2/callsign/AAL100")) {
			body = LIVE;
		}
		else if (url.contains("aircraft/a1b2c3")) {
			body = AIRCRAFT;
		}
		else {
			throw new IOException("api.adsbdb.com answered HTTP 404");
		}
		return body.getBytes(StandardCharsets.UTF_8);
	};

	private final Flights flights = new Flights(fake, false, Clock.systemUTC());

	@Test
	void flightNumbersAreTidied() {
		assertThat(Flights.normalise("aa 100")).isEqualTo("AA100");
		assertThat(Flights.normalise("U2-1234")).isEqualTo("U21234");
		assertThat(Flights.normalise("AAL100")).isEqualTo("AAL100");
		assertThat(Flights.normalise("BA1A")).isEqualTo("BA1A");
		assertThat(Flights.normalise("ezy53mf")).isEqualTo("EZY53MF");
		assertThat(Flights.isFlightNumber("EZY53MF")).isTrue();
		assertThat(Flights.normalise("GETET")).isEqualTo("GETET"); // a registration as callsign: live position only
		assertThat(Flights.isFlightNumber("GETET")).isFalse();
		assertThat(Flights.normalise("../etc")).isNull();
		assertThat(Flights.normalise("AB")).isNull();
	}

	@Test
	void findsTheRouteAndAirline() {
		Flights.Route route = flights.route("aa100").orElseThrow();
		assertThat(route.callsignIcao()).isEqualTo("AAL100");
		assertThat(route.airline().name()).isEqualTo("American Airlines");
		assertThat(route.origin().iata()).isEqualTo("JFK");
		assertThat(route.destination().city()).isEqualTo("London");
		flights.route("AA100");
		assertThat(asked).hasSize(1); // kept, not asked again
	}

	@Test
	void anUnknownFlightIsRememberedAsUnknown() {
		assertThat(flights.route("ZZ9999")).isEmpty();
		assertThat(flights.route("ZZ9999")).isEmpty();
		assertThat(asked).hasSize(1);
	}

	@Test
	void thePositionHeardMostRecentlyWins() {
		Flights.Position p = flights.position("AAL100").orElseThrow();
		assertThat(p.altitudeFt()).isEqualTo(36000);
		assertThat(p.onGround()).isFalse();
		assertThat(p.registration()).isEqualTo("N101NN");
		assertThat(p.track()).isEqualTo(61.2);
		Flights.Aircraft craft = flights.aircraft(p.hex()).orElseThrow();
		assertThat(craft.manufacturer()).isEqualTo("Boeing");
		assertThat(craft.owner()).isEqualTo("American Airlines");
	}

	@Test
	void planesNearAPlaceLeaveOutStalePositions() {
		HttpFetcher area = uri -> """
				{"ac":[{"hex":"a1","flight":"JBU123 ","alt_baro":2400,"track":40,"lat":40.6,"lon":-73.7,"seen_pos":1.0},
				       {"hex":"a2","alt_baro":"ground","lat":40.64,"lon":-73.78,"seen_pos":5.0},
				       {"hex":"a3","flight":"OLD1","alt_baro":9000,"lat":40.7,"lon":-73.6,"seen_pos":300}]}""".getBytes(StandardCharsets.UTF_8);
		List<Flights.Nearby> planes = new Flights(area, false, Clock.systemUTC()).around(40.64, -73.78, 25);
		assertThat(planes).extracting(Flights.Nearby::callsign).containsExactly("JBU123", null);
		assertThat(planes.get(1).position().onGround()).isTrue();
	}

	@Test
	void offlineMeansNoRequests() {
		Flights off = new Flights(fake, true, Clock.systemUTC());
		assertThat(off.route("AA100")).isEmpty();
		assertThat(off.position("AAL100")).isEmpty();
		assertThat(asked).isEmpty();
	}

	@Test
	void greatCircleDistance() {
		// New York JFK to London Heathrow is about 5,540 km
		assertThat(FlightController.km(40.6398, -73.7789, 51.4706, -0.46194)).isCloseTo(5540, within(15.0));
	}
}
