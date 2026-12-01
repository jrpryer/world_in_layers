package io.github.jrpryer.worldinlayers.travel;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Facts a visitor needs, per country: plug types and mains voltage, which side of the road traffic drives on,
 * emergency phone numbers and the calling code. From Wikidata (CC0), bundled as data/travel-facts.json by
 * {@code scripts/PrepareMapData.java travelfacts}.
 */
@Component
public class TravelFacts {

	static final String DATA_FILE = "data/travel-facts.json";

	/** @param plugs IEC letters, e.g. ["C", "E"]; @param drives "left" or "right" */
	public record Facts(List<String> plugs, Integer voltage, String drives, List<String> emergency, String callingCode) {
	}

	private final Map<String, Facts> byIso;

	public TravelFacts() {
		this(load());
	}

	TravelFacts(Map<String, Facts> byIso) {
		this.byIso = Map.copyOf(byIso);
	}

	public Optional<Facts> of(String iso) {
		return Optional.ofNullable(byIso.get(iso));
	}

	static Map<String, Facts> load() {
		try (InputStream in = TravelFacts.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java travelfacts)");
			}
			Map<String, Facts> out = new HashMap<>();
			for (Map.Entry<String, JsonNode> e : JsonMapper.builder().build().readTree(in).path("countries").properties()) {
				JsonNode r = e.getValue();
				out.put(e.getKey(), new Facts(strings(r.get(0)), r.get(1).isNull() ? null : r.get(1).asInt(),
						r.get(2).isNull() ? null : r.get(2).asString(), strings(r.get(3)), r.get(4).isNull() ? null : r.get(4).asString()));
			}
			return out;
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}

	private static List<String> strings(JsonNode array) {
		List<String> out = new ArrayList<>();
		array.forEach(v -> out.add(v.asString()));
		return List.copyOf(out);
	}
}
