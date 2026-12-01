package io.github.jrpryer.worldinlayers.layers.relations;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Category;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A country's relations with the others: the military alliances, economic blocs and political groups it shares
 * with them, and the ongoing wars, armed conflicts and trade wars it takes part in. From Wikidata (CC0),
 * curated and bundled as data/relations.json by {@code scripts/PrepareMapData.java relations}.
 *
 * <p>On the map, the chosen country's partners are shaded by their closest tie: same bloc or group, military
 * ally, a trade war together, or the same war or armed conflict. Wikidata lists a conflict's participants
 * without saying which side they're on, so "the same conflict" is all the map claims. The card's "Relations"
 * section lists them, and a button shows that country's relations on the map.
 */
@Component
public class RelationsLayer implements DataLayer {

	public static final String ID = "relations";
	static final String DATA_FILE = "data/relations.json";
	static final String SOURCE = "Wikidata (CC0): curated alliances, blocs and groups; ongoing conflicts since 2000";

	/** @param kind "military", "economic" or "political" */
	public record Group(String id, String name, String kind, Set<String> members) {
	}

	/** @param kind "war" (wars and armed conflicts) or "trade war" */
	public record Conflict(String id, String name, int since, String kind, Set<String> parties) {
	}

	public record Data(List<Group> groups, List<Conflict> conflicts) {
	}

	static final int SAME_GROUP = 1;
	static final int ALLY = 2;
	static final int TRADE_WAR = 3;
	static final int SAME_CONFLICT = 4;

	private final Data data;
	private final LayerDescriptor descriptor;

	@Autowired
	public RelationsLayer() {
		this(load());
	}

	RelationsLayer(Data data) {
		this.data = data;
		Set<String> countries = new TreeSet<>();
		data.groups().forEach(g -> countries.addAll(g.members()));
		data.conflicts().forEach(c -> countries.addAll(c.parties()));
		List<LayerOption.Choice> choices = countries.stream()
				.map(iso -> new LayerOption.Choice(iso, name(iso)))
				.sorted(Comparator.comparing(LayerOption.Choice::label))
				.toList();
		this.descriptor = new LayerDescriptor(ID, "Relations",
				"One country's ties with the rest: the alliances, economic blocs and political groups they share, and the "
						+ "ongoing wars, armed conflicts and trade wars it takes part in. Pick the country, or use the button in its card.",
				"Politics", LayerKind.REGION_SHADING, TimeSupport.PRESENT_ONLY, SOURCE,
				List.of(new LayerOption("with", "Relations of", "US", choices)));
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	static String name(String iso) {
		return Locale.of("", iso).getDisplayCountry(Locale.ENGLISH).replace(" - Kinshasa", " (DR Congo)").replace(" - Brazzaville", " (Republic)");
	}

	/** For each other country, its closest tie with {@code iso} and what makes it (e.g. "NATO, G7"). */
	Map<String, Tie> ties(String iso) {
		Map<String, Tie> ties = new LinkedHashMap<>();
		for (Group g : data.groups()) {
			if (g.members().contains(iso)) {
				int level = "military".equals(g.kind()) ? ALLY : SAME_GROUP;
				g.members().stream().filter(other -> !other.equals(iso)).forEach(other -> ties.merge(other, new Tie(level, List.of(g.name())), Tie::plus));
			}
		}
		for (Conflict c : data.conflicts()) {
			if (c.parties().contains(iso)) {
				int level = "trade war".equals(c.kind()) ? TRADE_WAR : SAME_CONFLICT;
				c.parties().stream().filter(other -> !other.equals(iso)).forEach(other -> ties.merge(other, new Tie(level, List.of(c.name())), Tie::plus));
			}
		}
		return ties;
	}

	/** The strongest tie between two countries, and everything they share. */
	record Tie(int level, List<String> what) {
		Tie plus(Tie other) {
			List<String> all = new ArrayList<>(what);
			all.addAll(other.what());
			return new Tie(Math.max(level, other.level()), List.copyOf(all));
		}
	}

	static final String[] LEVELS = { "", "Same bloc or group", "Military ally", "Trade war", "Same war or armed conflict" };

	@Override
	public FeatureCollection features(LayerQuery query) {
		String iso = query.option("with") == null ? "US" : String.valueOf(query.option("with"));
		Map<String, Tie> ties = ties(iso);
		List<Feature> features = new ArrayList<>();
		ties.forEach((other, tie) -> {
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", tie.level());
			// the strongest ties first: conflicts, then alliances, then the rest
			props.put("label", LEVELS[tie.level()] + " with " + name(iso) + ": " + String.join(", ", tie.what()));
			features.add(Feature.region(other, props));
		});
		List<Category> categories = new ArrayList<>();
		for (int level = 1; level <= 4; level++) {
			categories.add(new Category(level, LEVELS[level]));
		}
		Map<Integer, Long> counts = ties.values().stream().collect(Collectors.groupingBy(Tie::level, Collectors.counting()));
		List<Row> rows = new ArrayList<>();
		for (int level = 4; level >= 1; level--) {
			if (counts.containsKey(level)) {
				rows.add(new Row(LEVELS[level], counts.get(level) + (counts.get(level) == 1 ? " country" : " countries")));
			}
		}
		return FeatureCollection.of(features, Legend.categories(name(iso) + "'s ties", categories),
				new Summary(name(iso) + ": ties with " + ties.size() + " countries", rows));
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		List<Row> rows = new ArrayList<>();
		for (String kind : List.of("military", "economic", "political")) {
			String names = data.groups().stream().filter(g -> g.kind().equals(kind) && g.members().contains(iso))
					.map(Group::name).collect(Collectors.joining(", "));
			if (!names.isEmpty()) {
				rows.add(new Row(switch (kind) {
					case "military" -> "Military alliances";
					case "economic" -> "Economic blocs";
					default -> "Groups";
				}, names));
			}
		}
		for (Conflict c : data.conflicts()) {
			if (c.parties().contains(iso)) {
				String others = c.parties().stream().filter(o -> !o.equals(iso)).map(RelationsLayer::name).sorted().collect(Collectors.joining(", "));
				String value = ("trade war".equals(c.kind()) ? "Trade war" : "Ongoing conflict") + " since " + c.since()
						+ (others.isEmpty() ? "" : " · also involves " + others);
				rows.add(new Row(c.name(), value, "https://www.wikidata.org/wiki/Special:GoToLinkedPage/enwiki/" + c.id()));
			}
		}
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		// the row's id is a choice of "Relations of": the card makes it a button that shows them on the map
		rows.add(new Row("Its ties with other countries", ties(iso).size() + " countries", null, iso));
		return Optional.of(new CountrySection(ID, "Relations", rows, SOURCE));
	}

	static Data load() {
		try (InputStream in = RelationsLayer.class.getClassLoader().getResourceAsStream(DATA_FILE)) {
			if (in == null) {
				throw new IllegalStateException(DATA_FILE + " is missing (run scripts/PrepareMapData.java relations)");
			}
			JsonNode root = JsonMapper.builder().build().readTree(in);
			List<Group> groups = new ArrayList<>();
			for (JsonNode g : root.path("groups")) {
				groups.add(new Group(g.get(0).asString(), g.get(1).asString(), g.get(2).asString(), isos(g.get(3))));
			}
			List<Conflict> conflicts = new ArrayList<>();
			for (JsonNode c : root.path("conflicts")) {
				conflicts.add(new Conflict(c.get(0).asString(), c.get(1).asString(), c.get(2).asInt(), c.get(3).asString(), isos(c.get(4))));
			}
			return new Data(List.copyOf(groups), List.copyOf(conflicts));
		}
		catch (IOException e) {
			throw new UncheckedIOException("Couldn't read " + DATA_FILE, e);
		}
	}

	private static Set<String> isos(JsonNode array) {
		Set<String> out = new TreeSet<>();
		array.forEach(v -> out.add(v.asString()));
		return Set.copyOf(out);
	}
}
