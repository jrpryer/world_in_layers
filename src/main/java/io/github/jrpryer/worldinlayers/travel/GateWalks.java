package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The walk between two gates of an airport (survey D37), along the walkways OpenStreetMap maps inside it:
 * footways, corridors, steps and jet bridges, joined where they share a point, with the gates
 * ({@code aeroway=gate}, by their {@code ref}) joined to the nearest of them. The shortest way is found
 * (Dijkstra) and timed at 75 m a minute, a usual airport walking pace. Security, passport control, airport trains
 * and waiting aren't counted, and where OpenStreetMap's map of a terminal is incomplete there may be no way
 * through: the answer then says so rather than guessing.
 * <p>
 * The airport's walkways come from the Overpass API (overpass-api.de, OpenStreetMap data under the ODbL), asked
 * once per airport and kept for a week.
 */
@Service
public class GateWalks {

	private static final Logger log = LoggerFactory.getLogger(GateWalks.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	/** Public Overpass servers, tried in turn: the main one is often busy (HTTP 502/504). */
	static final List<String> OVERPASS = List.of("https://overpass-api.de/api/interpreter?data=",
			"https://overpass.kumi.systems/api/interpreter?data=");
	public static final String SOURCE = "© OpenStreetMap contributors (ODbL), via the Overpass API";
	/** Metres walked per minute: about 4.5 km/h, a usual pace through a terminal. */
	static final double PACE = 75;
	/** How far a gate may be from the nearest mapped walkway and still be joined to it. */
	static final double REACH_M = 150;
	/** How much further than the nearest walkway point a gate may join one (a nearest point may be a dead-end stub). */
	static final double SLACK_M = 75;
	static final Duration KEEP = Duration.ofDays(7);
	static final String WALKWAYS = "^(footway|corridor|steps|pedestrian|path|elevator)$";

	/**
	 * @param path [lon, lat] points from gate to gate
	 * @param note anything to know: which of two same-named gates was taken
	 */
	public record Walk(int meters, int minutes, List<double[]> path, String note) {
	}

	/**
	 * @param problem   why there's no walk (gates not mapped, no way through, OpenStreetMap unreachable)
	 * @param temporary the problem may go away if asked again later (OpenStreetMap's servers were busy)
	 */
	public record Answer(Walk walk, String problem, boolean temporary) {

		Answer(Walk walk, String problem) {
			this(walk, problem, false);
		}
	}

	/** @param level the floor OpenStreetMap puts it on ("0", "1"), or null */
	record Gate(String ref, long node, double lon, double lat, String level) {
	}

	/** An airport's walkways: points by OpenStreetMap node id, who joins whom, and which floors they're on. */
	static final class Graph {
		final Map<Long, double[]> points = new HashMap<>();
		final Map<Long, List<Long>> links = new HashMap<>();
		/** Floors of each point's walkways; "*" for a walkway with no floor given (outdoors, or not tagged). */
		final Map<Long, java.util.Set<String>> levels = new HashMap<>();
		final List<Gate> gates = new ArrayList<>();

		void link(long a, long b) {
			links.computeIfAbsent(a, k -> new ArrayList<>()).add(b);
			links.computeIfAbsent(b, k -> new ArrayList<>()).add(a);
		}
	}

	private record Kept(Graph graph, String problem, Instant until, boolean temporary) {

		Kept(Graph graph, String problem, Instant until) {
			this(graph, problem, until, false);
		}
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private final Map<String, Kept> airports = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<String, Kept> eldest) {
			return size() > 12; // a big airport's walkways are a few MB in memory
		}
	});

	@Autowired
	public GateWalks(@Value("${aviation.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(120)), offline, Clock.systemUTC());
	}

	GateWalks(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/**
	 * The walk from gate {@code from} to gate {@code to} ("B22", "A5") at the airport {@code icao}, whose position
	 * ({@code lat}, {@code lon}) is used where OpenStreetMap doesn't outline the airport.
	 */
	public Answer walk(String icao, double lat, double lon, String from, String to) {
		String a = gateKey(from);
		String b = gateKey(to);
		if (a == null || b == null) {
			return new Answer(null, "Both gates are needed for the walk between them.");
		}
		Kept kept = graph(icao, lat, lon);
		if (kept.problem() != null) {
			return new Answer(null, kept.problem(), kept.temporary());
		}
		Graph graph = kept.graph();
		List<Gate> starts = graph.gates.stream().filter(g -> a.equals(gateKey(g.ref()))).toList();
		List<Gate> ends = graph.gates.stream().filter(g -> b.equals(gateKey(g.ref()))).toList();
		if (starts.isEmpty() || ends.isEmpty()) {
			String missing = starts.isEmpty() && ends.isEmpty() ? "Gates " + from + " and " + to + " aren't"
					: "Gate " + (starts.isEmpty() ? from : to) + " isn't";
			return new Answer(null, missing + " on OpenStreetMap's map of this airport, so the walk can't be worked out.");
		}
		if (a.equals(b)) {
			Gate g = starts.get(0);
			return new Answer(new Walk(0, 0, List.of(new double[] { g.lon(), g.lat() }), "The same gate."), null);
		}
		Walk walk = shortest(graph, starts, ends);
		if (walk == null) {
			return new Answer(null, "OpenStreetMap shows no walkway joining these gates (they may be linked by a train or bus, "
					+ "or the map of the terminal is incomplete).");
		}
		String note = null;
		if (spread(starts) > 300 || spread(ends) > 300) {
			note = "This airport has more than one gate named " + (spread(starts) > 300 ? from : to) + ": the walk is between the nearest pair.";
		}
		return new Answer(new Walk(walk.meters(), walk.minutes(), walk.path(), note), null);
	}

	/** "Gate B 22", "b22", "B022" -> "B22": letters and the number without leading zeros. */
	static String gateKey(String gate) {
		if (gate == null) {
			return null;
		}
		String g = gate.toUpperCase(Locale.ROOT).replaceFirst("^\\s*GATE\\s*", "").replaceAll("[\\s\\-_.]", "");
		if (g.isEmpty()) {
			return null;
		}
		Matcher m = Pattern.compile("^([A-Z]*)0*(\\d+)([A-Z]*)$").matcher(g);
		return m.matches() ? m.group(1) + m.group(2) + m.group(3) : g;
	}

	private Kept graph(String icao, double lat, double lon) {
		Instant now = clock.instant();
		Kept kept = airports.get(icao);
		if (kept != null && kept.until().isAfter(now)) {
			return kept;
		}
		if (offline) {
			return new Kept(null, "OpenStreetMap's walkways aren't available here.", now);
		}
		try {
			// the airport's outline where OpenStreetMap has one, else 5 km around its position
			Graph graph = read(fetch(query("(way[aeroway=aerodrome][icao=\"" + icao + "\"];relation[aeroway=aerodrome][icao=\"" + icao
					+ "\"];)->.ad;.ad map_to_area->.airport;", "area.airport")));
			if (graph.gates.isEmpty()) {
				graph = read(fetch(query("", String.format(Locale.ROOT, "around:5000,%.5f,%.5f", lat, lon))));
			}
			kept = new Kept(graph, graph.gates.isEmpty() ? "OpenStreetMap has no gates mapped at this airport, so walks can't be worked out." : null,
					now.plus(KEEP));
		}
		catch (IOException | RuntimeException e) {
			log.info("Walkways for {} unavailable: {}", icao, e.getMessage());
			return new Kept(null, "OpenStreetMap's walkways couldn't be fetched just now: try again in a few minutes.", now, true);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return new Kept(null, "Interrupted", now);
		}
		airports.put(icao, kept);
		return kept;
	}

	static String query(String setup, String filter) {
		return "[out:json][timeout:90];" + setup + "("
				+ "way(" + filter + ")[highway~\"" + WALKWAYS + "\"];"
				+ "way(" + filter + ")[aeroway=jet_bridge];"
				+ "node(" + filter + ")[aeroway=gate];"
				+ ");out body geom qt;";
	}

	private String fetch(String query) throws IOException, InterruptedException {
		IOException last = null;
		for (String server : OVERPASS) {
			try {
				return fetcher.getString(URI.create(server + URLEncoder.encode(query, StandardCharsets.UTF_8)));
			}
			catch (IOException e) {
				last = e;
			}
		}
		throw last;
	}

	/** Overpass's answer ({@code out body geom}: each way's node ids with their positions) as a graph. */
	static Graph read(String json) {
		Graph graph = new Graph();
		for (JsonNode e : JSON.readTree(json).path("elements")) {
			if ("way".equals(e.path("type").asString(""))) {
				JsonNode ids = e.path("nodes");
				JsonNode geometry = e.path("geometry");
				String level = e.path("tags").path("level").asString(null);
				List<String> floors = level == null || level.isBlank() ? List.of("*") : List.of(level.split(";"));
				long previous = -1;
				for (int i = 0; i < ids.size() && i < geometry.size(); i++) {
					long id = ids.get(i).asLong();
					JsonNode p = geometry.get(i);
					if (!p.path("lat").isNumber()) {
						previous = -1; // a point outside the asked area: the way is cut there
						continue;
					}
					graph.points.putIfAbsent(id, new double[] { p.path("lon").asDouble(), p.path("lat").asDouble() });
					floors.forEach(f -> graph.levels.computeIfAbsent(id, k -> new java.util.HashSet<>()).add(f.strip()));
					if (previous != -1 && previous != id) {
						graph.link(previous, id);
					}
					previous = id;
				}
			}
			else if ("node".equals(e.path("type").asString(""))) {
				JsonNode tags = e.path("tags");
				String ref = tags.path("ref").asString(null);
				if (ref == null || ref.isBlank()) {
					ref = tags.path("name").asString(null);
				}
				if (ref != null && !ref.isBlank()) {
					// one node may carry several gates: "A1;A2"
					String level = tags.path("level").asString(null);
					for (String one : ref.split(";")) {
						graph.gates.add(new Gate(one.strip(), e.path("id").asLong(), e.path("lon").asDouble(), e.path("lat").asDouble(),
								level == null || level.isBlank() ? null : level.strip()));
					}
				}
			}
		}
		return graph;
	}

	/** The shortest walk from any of {@code starts} to any of {@code ends}, or null when none joins them. */
	static Walk shortest(Graph graph, List<Gate> starts, List<Gate> ends) {
		// each gate joins the walkways at itself (if it's on one), else at every walkway point on its floor within
		// reach, at the straight distance: the nearest point may be a stub that leads nowhere
		Map<Long, Double> startCost = new HashMap<>();
		Map<Long, Gate> startGate = new HashMap<>();
		for (Gate g : starts) {
			join(graph, g).forEach((at, cost) -> {
				if (cost < startCost.getOrDefault(at, Double.MAX_VALUE)) {
					startCost.put(at, cost);
					startGate.put(at, g);
				}
			});
		}
		Map<Long, Gate> endGate = new HashMap<>();
		Map<Long, Double> endCost = new HashMap<>();
		for (Gate g : ends) {
			join(graph, g).forEach((at, cost) -> {
				if (cost < endCost.getOrDefault(at, Double.MAX_VALUE)) {
					endCost.put(at, cost);
					endGate.put(at, g);
				}
			});
		}
		if (startCost.isEmpty() || endCost.isEmpty()) {
			return null;
		}
		Map<Long, Double> best = new HashMap<>(startCost);
		Map<Long, Long> from = new HashMap<>();
		PriorityQueue<double[]> queue = new PriorityQueue<>((x, y) -> Double.compare(x[0], y[0]));
		startCost.forEach((node, cost) -> queue.add(new double[] { cost, node }));
		long reached = -1;
		double total = Double.MAX_VALUE;
		while (!queue.isEmpty()) {
			double[] head = queue.poll();
			long node = (long) head[1];
			if (head[0] > best.getOrDefault(node, Double.MAX_VALUE) || head[0] >= total) {
				continue;
			}
			Double finish = endCost.get(node);
			if (finish != null && head[0] + finish < total) {
				total = head[0] + finish;
				reached = node;
			}
			double[] here = graph.points.get(node);
			for (long next : graph.links.getOrDefault(node, List.of())) {
				double cost = head[0] + metres(here[0], here[1], graph.points.get(next));
				if (cost < best.getOrDefault(next, Double.MAX_VALUE)) {
					best.put(next, cost);
					from.put(next, node);
					queue.add(new double[] { cost, next });
				}
			}
		}
		if (reached == -1) {
			return null;
		}
		List<double[]> path = new ArrayList<>();
		Gate last = endGate.get(reached);
		path.add(new double[] { last.lon(), last.lat() });
		long node = reached;
		while (true) {
			path.add(graph.points.get(node));
			Long previous = from.get(node);
			if (previous == null) {
				break;
			}
			node = previous;
		}
		Gate first = startGate.get(node);
		path.add(new double[] { first.lon(), first.lat() });
		Collections.reverse(path);
		int meters = (int) Math.round(total);
		return new Walk(meters, (int) Math.max(1, Math.ceil(meters / PACE)), path, null);
	}

	/**
	 * Where a gate joins the walkways, with the metres to each: its own node if it's on one, else every walkway
	 * point within reach on the gate's floor (or on a walkway with no floor given).
	 */
	static Map<Long, Double> join(Graph graph, Gate gate) {
		if (graph.links.containsKey(gate.node())) {
			return Map.of(gate.node(), 0.0);
		}
		Map<Long, Double> near = new HashMap<>();
		double nearest = REACH_M;
		for (Map.Entry<Long, double[]> p : graph.points.entrySet()) {
			if (!graph.links.containsKey(p.getKey()) || !sameFloor(gate.level(), graph.levels.get(p.getKey()))) {
				continue;
			}
			double d = metres(gate.lon(), gate.lat(), p.getValue());
			if (d < REACH_M) {
				near.put(p.getKey(), d);
				nearest = Math.min(nearest, d);
			}
		}
		// only points not much further than the nearest (a long straight line would cut through walls), and the
		// straight bit costs a quarter more than walking a mapped walkway, so mapped ones are preferred
		double limit = nearest + SLACK_M;
		Map<Long, Double> joins = new HashMap<>();
		near.forEach((node, d) -> {
			if (d <= limit) {
				joins.put(node, d * 1.25);
			}
		});
		return joins;
	}

	private static boolean sameFloor(String gate, java.util.Set<String> walkway) {
		return gate == null || walkway == null || walkway.contains("*") || walkway.contains(gate);
	}

	/** How far apart same-named gates are (metres): over a few hundred, they're different gates. */
	private static double spread(List<Gate> gates) {
		double most = 0;
		for (Gate a : gates) {
			for (Gate b : gates) {
				most = Math.max(most, metres(a.lon(), a.lat(), new double[] { b.lon(), b.lat() }));
			}
		}
		return most;
	}

	static double metres(double lon, double lat, double[] to) {
		return FlightController.km(lat, lon, to[1], to[0]) * 1000;
	}
}
