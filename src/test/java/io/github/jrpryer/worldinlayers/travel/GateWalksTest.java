package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class GateWalksTest {

	/*
	 * A made-up terminal at 47.45 N, where 0.001 degrees of longitude is about 75 m and 0.0002 of latitude 22 m.
	 * A corridor (no floor given) runs east through points 1, 2, 3 and 4, 150 m apart. Gate A1 is 22 m north of
	 * point 1, with a dead-end stub nearer still; D1 is on point 3; A05 is 22 m north of point 4; F3, G1;G2 and E7 are
	 * 22 m south of points 2, 3 and 4. A kilometre further east, a walkway on floor 1 (points 20 and 21) that
	 * doesn't join the corridor: gate C1 (floor 1) and gate B1 (floor 0) beside it, and a second E7.
	 */
	private static final String TERMINAL = """
			{"elements":[
			 {"type":"way","id":1000,"nodes":[1,2,3,4],"tags":{"highway":"corridor"},
			  "geometry":[{"lat":47.45,"lon":8.55},{"lat":47.45,"lon":8.552},{"lat":47.45,"lon":8.554},{"lat":47.45,"lon":8.556}]},
			 {"type":"way","id":1001,"nodes":[10,11],"tags":{"highway":"footway"},
			  "geometry":[{"lat":47.45025,"lon":8.55},{"lat":47.45025,"lon":8.5499}]},
			 {"type":"way","id":1002,"nodes":[20,21],"tags":{"highway":"corridor","level":"1"},
			  "geometry":[{"lat":47.45,"lon":8.57},{"lat":47.45,"lon":8.571}]},
			 {"type":"node","id":100,"lat":47.4502,"lon":8.55,"tags":{"aeroway":"gate","ref":"A1"}},
			 {"type":"node","id":101,"lat":47.4502,"lon":8.556,"tags":{"aeroway":"gate","ref":"A05"}},
			 {"type":"node","id":3,"lat":47.45,"lon":8.554,"tags":{"aeroway":"gate","ref":"D1"}},
			 {"type":"node","id":102,"lat":47.4502,"lon":8.57,"tags":{"aeroway":"gate","ref":"B1","level":"0"}},
			 {"type":"node","id":103,"lat":47.4502,"lon":8.571,"tags":{"aeroway":"gate","ref":"C1","level":"1"}},
			 {"type":"node","id":105,"lat":47.4498,"lon":8.556,"tags":{"aeroway":"gate","ref":"E7"}},
			 {"type":"node","id":106,"lat":47.4498,"lon":8.5705,"tags":{"aeroway":"gate","ref":"E7"}},
			 {"type":"node","id":107,"lat":47.4498,"lon":8.552,"tags":{"aeroway":"gate","name":"F3"}},
			 {"type":"node","id":108,"lat":47.4498,"lon":8.554,"tags":{"aeroway":"gate","ref":"G1;G2"}}
			]}""";

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC);

	/** What the fake Overpass servers were asked: "host | query". */
	private final List<String> asked = new ArrayList<>();
	private HttpFetcher overpass = uri -> TERMINAL.getBytes(StandardCharsets.UTF_8);
	private final HttpFetcher fetcher = uri -> {
		String query = URLDecoder.decode(uri.getRawQuery().substring("data=".length()), StandardCharsets.UTF_8);
		asked.add(uri.getHost() + " | " + query);
		return overpass.get(uri);
	};
	private final GateWalks walks = new GateWalks(fetcher, false, CLOCK);

	private GateWalks.Answer walk(String from, String to) {
		return walks.walk("XXXX", 47.45, 8.55, from, to);
	}

	@Test
	void walksAlongTheCorridorFromGateToGate() {
		GateWalks.Answer answer = walk("Gate A 1", "a05");
		assertThat(answer.problem()).isNull();
		GateWalks.Walk walk = answer.walk();
		// 22 m to the corridor (counted a quarter more, being off the map's walkways), 451 m along it, 22 m to the gate
		assertThat(walk.meters()).isCloseTo(507, within(3));
		assertThat(walk.minutes()).isEqualTo(7);
		assertThat(walk.path()).hasSize(6);
		assertThat(walk.path().get(0)).containsExactly(8.55, 47.4502);
		assertThat(walk.path().get(5)).containsExactly(8.556, 47.4502);
		assertThat(walk.note()).isNull();
		assertThat(asked).hasSize(1); // the airport's walkways, once
		walk("A1", "D1");
		assertThat(asked).hasSize(1); // kept
	}

	@Test
	void aGateOnAWalkwayStartsThereAndGatesMayBeNamedOrShareAPoint() {
		assertThat(walk("D1", "A5").walk().meters()).isCloseTo(178, within(3));
		GateWalks.Answer named = walk("F3", "G2");
		assertThat(named.problem()).isNull();
		assertThat(named.walk().meters()).isCloseTo(206, within(3));
	}

	@Test
	void aGateOnlyJoinsWalkwaysOnItsOwnFloor() {
		// B1 (floor 0) is beside the floor-1 walkway, which is all there is near it
		assertThat(walk("B1", "C1").problem()).contains("no walkway joining these gates");
		// C1 is on that walkway, but it doesn't join the corridor
		assertThat(walk("C1", "A1").problem()).contains("no walkway joining these gates");
	}

	@Test
	void saysWhichGatesArentMapped() {
		assertThat(walk("Z9", "A1").problem()).startsWith("Gate Z9 isn't on OpenStreetMap's map");
		assertThat(walk("A1", "Z9").problem()).startsWith("Gate Z9 isn't");
		assertThat(walk("Z8", "Z9").problem()).startsWith("Gates Z8 and Z9 aren't");
		assertThat(walk("A1", " ").problem()).isEqualTo("Both gates are needed for the walk between them.");
	}

	@Test
	void theSameGateIsNoWalk() {
		GateWalks.Walk walk = walk("A1", "A01").walk();
		assertThat(walk.meters()).isZero();
		assertThat(walk.note()).isEqualTo("The same gate.");
	}

	@Test
	void twoGatesOfOneNameAreMentioned() {
		GateWalks.Walk walk = walk("E7", "A1").walk();
		assertThat(walk.note()).contains("more than one gate named E7");
		assertThat(walk.meters()).isCloseTo(507, within(3)); // from the E7 that's joined to the corridor
	}

	@Test
	void triesTheSecondServerAndTheAreaAroundTheAirport() {
		// the main server is busy; the other finds no outline for the airport, so the area around it is asked
		overpass = uri -> {
			if (uri.getHost().equals("overpass-api.de")) {
				throw new IOException("overpass-api.de answered HTTP 504");
			}
			String query = URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8);
			return (query.contains("map_to_area") ? "{\"elements\":[]}" : TERMINAL).getBytes(StandardCharsets.UTF_8);
		};
		assertThat(walk("A1", "A5").walk()).isNotNull();
		assertThat(asked).extracting(a -> a.substring(0, a.indexOf(" |"))).containsExactly("overpass-api.de", "overpass.kumi.systems",
				"overpass-api.de", "overpass.kumi.systems");
		assertThat(asked.get(0)).contains("[icao=\"XXXX\"]").contains("map_to_area");
		assertThat(asked.get(3)).contains("around:5000,47.45000,8.55000");
	}

	@Test
	void busyServersAreAskedAgainNextTime() {
		overpass = uri -> {
			throw new IOException("answered HTTP 502");
		};
		GateWalks.Answer busy = walk("A1", "A5");
		assertThat(busy.walk()).isNull();
		assertThat(busy.temporary()).isTrue();
		assertThat(busy.problem()).contains("couldn't be fetched just now");
		overpass = uri -> TERMINAL.getBytes(StandardCharsets.UTF_8);
		assertThat(walk("A1", "A5").walk()).isNotNull();
	}

	@Test
	void anAirportWithoutMappedGatesSaysSo() {
		overpass = uri -> "{\"elements\":[]}".getBytes(StandardCharsets.UTF_8);
		GateWalks.Answer answer = walk("A1", "A5");
		assertThat(answer.problem()).startsWith("OpenStreetMap has no gates mapped");
		assertThat(answer.temporary()).isFalse();
	}

	@Test
	void offlineNothingIsFetched() {
		GateWalks offline = new GateWalks(fetcher, true, CLOCK);
		assertThat(offline.walk("XXXX", 47.45, 8.55, "A1", "A5").problem()).contains("aren't available here");
		assertThat(asked).isEmpty();
	}

	@Test
	void gatesAreComparedByLettersAndNumber() {
		assertThat(GateWalks.gateKey("Gate B 022")).isEqualTo("B22");
		assertThat(GateWalks.gateKey("b22")).isEqualTo("B22");
		assertThat(GateWalks.gateKey("A05")).isEqualTo("A5");
		assertThat(GateWalks.gateKey("12")).isEqualTo("12");
		assertThat(GateWalks.gateKey("221A")).isEqualTo("221A");
		assertThat(GateWalks.gateKey("E-22")).isEqualTo("E22");
		assertThat(GateWalks.gateKey(" ")).isNull();
		assertThat(GateWalks.gateKey(null)).isNull();
	}

	@Test
	void asksForWalkwaysJetBridgesAndGates() {
		String query = GateWalks.query("", "around:5000,1,2");
		assertThat(query).startsWith("[out:json]")
				.contains("way(around:5000,1,2)[highway~\"^(footway|corridor|steps|pedestrian|path|elevator)$\"];")
				.contains("way(around:5000,1,2)[aeroway=jet_bridge];")
				.contains("node(around:5000,1,2)[aeroway=gate];")
				.endsWith("out body geom qt;");
	}
}
