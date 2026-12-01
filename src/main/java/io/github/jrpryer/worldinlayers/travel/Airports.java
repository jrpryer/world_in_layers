package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Airports with scheduled passenger flights (about 4,000) from OurAirports (public domain), bundled as
 * static/data/airports.json by {@code scripts/PrepareMapData.java airports}. The browser reads the same file
 * for search; the server uses it for the Airports layer and the airport card.
 */
@Component
public class Airports {

	static final String DATA_FILE = "static/data/airports.json";
	public static final String SOURCE = "OurAirports (public domain)";

	/** How big an airport is, as OurAirports classes it. */
	public enum Size {
		LARGE("large airport"), MEDIUM("medium airport"), SMALL("small airport");

		private final String label;

		Size(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		static Size of(String code) {
			return switch (code) {
				case "L" -> LARGE;
				case "M" -> MEDIUM;
				default -> SMALL;
			};
		}
	}

	/** One runway: its two ends ("04L/22R"), length in feet (null if unknown) and surface ("asphalt"). */
	public record Runway(String ends, Integer lengthFt, String surface) {
	}

	/**
	 * @param icao the ICAO code (KJFK), or the GPS code / OurAirports ident where an airport has none
	 * @param region ISO 3166-2 code, e.g. "US-NY"
	 */
	public record Airport(String icao, String iata, String name, Size size, double lon, double lat, Integer elevationFt,
			String iso, String region, String city, String wikipedia, List<Runway> runways) {

		public Integer longestRunwayFt() {
			return runways.stream().map(Runway::lengthFt).filter(l -> l != null).max(Integer::compare).orElse(null);
		}
	}

	private final List<Airport> all;
	private final Map<String, Airport> byCode = new HashMap<>();

	public Airports() {
		this(load());
	}

	Airports(List<Airport> airports) {
		this.all = List.copyOf(airports);
		for (Airport a : all) {
			byCode.putIfAbsent(a.icao(), a);
		}
		for (Airport a : all) {
			byCode.putIfAbsent(a.iata(), a); // ICAO codes win where an IATA code collides with one
		}
	}

	public List<Airport> all() {
		return all;
	}

	/** By IATA (JFK) or ICAO (KJFK) code, any case. */
	public Optional<Airport> find(String code) {
		return code == null ? Optional.empty() : Optional.ofNullable(byCode.get(code.strip().toUpperCase(Locale.ROOT)));
	}

	static List<Airport> load() {
		try (InputStream in = Airports.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java airports)");
			}
			List<Airport> list = new ArrayList<>();
			for (JsonNode r : JsonMapper.builder().build().readTree(in).path("airports")) {
				List<Runway> runways = new ArrayList<>();
				for (JsonNode w : r.get(11)) {
					runways.add(new Runway(w.get(0).asString(), w.get(1).isNull() ? null : w.get(1).asInt(),
							w.get(2).isNull() ? null : w.get(2).asString()));
				}
				list.add(new Airport(r.get(0).asString(), r.get(1).asString(), r.get(2).asString(), Size.of(r.get(3).asString()),
						r.get(4).asDouble(), r.get(5).asDouble(), r.get(6).isNull() ? null : r.get(6).asInt(),
						r.get(7).asString(), r.get(8).asString(), text(r.get(9)), text(r.get(10)), List.copyOf(runways)));
			}
			return list;
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}

	private static String text(JsonNode node) {
		return node == null || node.isNull() ? null : node.asString();
	}
}
