package io.github.jrpryer.worldinlayers.layers.travel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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
import io.github.jrpryer.worldinlayers.travel.Advisories;
import io.github.jrpryer.worldinlayers.travel.Advisories.Advisory;
import io.github.jrpryer.worldinlayers.travel.Advisories.Issuer;
import io.github.jrpryer.worldinlayers.travel.TravelFacts;
import org.springframework.stereotype.Component;

/**
 * Travel advisories: every country shaded by how strongly one government advises its people against going
 * there (1 normal precautions to 4 do not travel). Advice belongs to the government that gives it, so the
 * "Advice from" option picks whose (US by default). The card's "Travel info" section, after the news, says
 * what each government advises about the country; for a country that gives advice itself it also sums up
 * that advice, and clicking it shows that advice on the map.
 */
@Component
public class TravelAdvisoriesLayer implements DataLayer {

	public static final String ID = "travel-advisories";
	/** The id of the card's "Traffic lane" row, which the card draws as arrows. */
	public static final String TRAFFIC_ROW = "traffic";
	static final String SOURCE = "US Department of State; UK FCDO (Open Government Licence); Global Affairs Canada "
			+ "(Open Government Licence - Canada); German Federal Foreign Office open data; facts: Wikidata";

	private final Advisories advisories;
	private final TravelFacts facts;
	private final LayerDescriptor descriptor = new LayerDescriptor(ID, "Travel advisories",
			"How strongly a government advises its own people against travelling to each country, from normal precautions "
					+ "to do not travel. Pick whose advice; each government's levels are put on the same four steps.",
			"Travel", LayerKind.REGION_SHADING, TimeSupport.PRESENT_ONLY, SOURCE,
			List.of(new LayerOption("from", "Advice from", "US", Arrays.stream(Issuer.values())
					.map(i -> new LayerOption.Choice(i.name(), i.country + " (" + i.office + ")")).toList())));

	public TravelAdvisoriesLayer(Advisories advisories, TravelFacts facts) {
		this.advisories = advisories;
		this.facts = facts;
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	static Issuer issuer(LayerQuery query) {
		try {
			return Issuer.valueOf(String.valueOf(query.option("from")));
		}
		catch (IllegalArgumentException e) {
			return Issuer.US;
		}
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Issuer issuer = issuer(query);
		Map<String, Advisory> advice = advisories.from(issuer);
		List<Feature> features = new ArrayList<>();
		for (Advisory a : advice.values()) {
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", a.level());
			props.put("label", issuer.country + "'s advice: " + a.text());
			features.add(Feature.region(a.iso(), props));
		}
		List<Category> categories = new ArrayList<>();
		for (int level = 1; level <= 4; level++) {
			categories.add(new Category(level, Advisories.LEVELS[level]));
		}
		Legend legend = Legend.categories("Advice from the " + issuer.office, categories);
		if (advice.isEmpty()) {
			return FeatureCollection.of(features, legend, new Summary("The " + issuer.office
					+ "'s advice hasn't been fetched yet (it loads in the background after start-up)", List.of()));
		}
		Map<Integer, Long> counts = advice.values().stream().collect(Collectors.groupingBy(Advisory::level, Collectors.counting()));
		List<Row> rows = new ArrayList<>();
		for (int level = 4; level >= 1; level--) {
			rows.add(new Row(Advisories.LEVELS[level], counts.getOrDefault(level, 0L) + " destinations"));
		}
		return FeatureCollection.of(features, legend, new Summary(advice.size() + " destinations rated by the " + issuer.office, rows));
	}

	/** The card's "Travel info": what each government advises about this country, and its own advice if it gives any. */
	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		List<Row> rows = new ArrayList<>();
		facts.of(iso).ifPresent(f -> {
			if (!f.plugs().isEmpty() || f.voltage() != null) {
				rows.add(new Row("Plugs", (f.plugs().isEmpty() ? "" : "Type " + String.join(", ", f.plugs()))
						+ (f.voltage() == null ? "" : (f.plugs().isEmpty() ? "" : " · ") + f.voltage() + " V")));
			}
			if (f.drives() != null) {
				// "right" or "left"; the card draws it as two lanes, the side traffic keeps to in bold (D40)
				rows.add(new Row("Traffic lane", f.drives(), null, TRAFFIC_ROW));
			}
			if (!f.emergency().isEmpty()) {
				rows.add(new Row("Emergency numbers", String.join(", ", f.emergency())));
			}
			if (f.callingCode() != null) {
				rows.add(new Row("Calling code", f.callingCode()));
			}
		});
		for (Issuer issuer : Issuer.values()) {
			Advisory a = advisories.from(issuer).get(iso);
			if (a != null) {
				rows.add(new Row(issuer.country + ": " + a.text(), issuer.office, a.url()));
			}
		}
		for (Issuer issuer : Issuer.values()) {
			Map<String, Advisory> own = issuer.name().equals(iso) ? advisories.from(issuer) : Map.of();
			if (own.isEmpty()) {
				continue;
			}
			// this country gives advice itself: sum it up; the row's id is a choice of "Advice from", so the card
			// makes it a button that shows this advice on the map
			long worst = own.values().stream().filter(a -> a.level() == 4).count();
			rows.add(new Row("Its own advice, for " + own.size() + " destinations", worst + " rated do not travel", null, issuer.name()));
			String names = own.values().stream().filter(a -> a.level() == 4)
					.map(a -> Locale.of("", a.iso()).getDisplayCountry(Locale.ENGLISH))
					.sorted(Comparator.naturalOrder()).collect(Collectors.joining(", "));
			if (!names.isEmpty()) {
				rows.add(new Row("It advises against all travel to", names));
			}
		}
		if (rows.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(new CountrySection(ID, "Travel info", rows, SOURCE));
	}
}
