package io.github.jrpryer.worldinlayers.travel;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

/**
 * Each airport's time-zone name (IANA, e.g. "Europe/London"), by ICAO or IATA code: about 7,900 airports from
 * mwgg/Airports (MIT licence), bundled as data/airport-zones.tsv by {@code scripts/PrepareMapData.java
 * airportzones}. Dated flights need it to turn a time typed from a booking into a moment, summer time included;
 * the map's own time zones are standard time only.
 */
@Component
public class AirportZones {

	static final String DATA_FILE = "data/airport-zones.tsv";
	public static final String SOURCE = "mwgg/Airports (MIT)";

	private final Map<String, ZoneId> byCode;

	public AirportZones() {
		this(load());
	}

	AirportZones(Map<String, ZoneId> byCode) {
		this.byCode = Map.copyOf(byCode);
	}

	/** By ICAO (EGLL) or IATA (LHR) code, any case. */
	public Optional<ZoneId> of(String code) {
		return code == null ? Optional.empty() : Optional.ofNullable(byCode.get(code.strip().toUpperCase(Locale.ROOT)));
	}

	static Map<String, ZoneId> load() {
		try (InputStream in = AirportZones.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java airportzones)");
			}
			Map<String, ZoneId> zones = new HashMap<>();
			Map<String, ZoneId> byIata = new HashMap<>();
			BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line = lines.readLine(); line != null; line = lines.readLine()) {
				String[] f = line.split("\t");
				if (line.startsWith("#") || f.length < 3) {
					continue;
				}
				try {
					ZoneId zone = ZoneId.of(f[2]);
					zones.put(f[0], zone);
					byIata.put(f[1], zone);
				}
				catch (DateTimeException e) {
					// a zone name this Java doesn't know: that airport goes without
				}
			}
			byIata.forEach(zones::putIfAbsent); // ICAO codes win where an IATA code collides with one
			return zones;
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}
}
