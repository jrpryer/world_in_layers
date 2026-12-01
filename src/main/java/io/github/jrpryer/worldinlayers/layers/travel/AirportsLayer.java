package io.github.jrpryer.worldinlayers.layers.travel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Category;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Geometry;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.travel.Airports;
import io.github.jrpryer.worldinlayers.travel.Airports.Airport;
import io.github.jrpryer.worldinlayers.travel.Airports.Size;
import org.springframework.stereotype.Component;

/**
 * Airports with scheduled passenger flights, as diamonds sized by how big the airport is (OurAirports' large,
 * medium and small classes). Present day only: the list is of airports served today. The "Show" option keeps
 * the world view readable: large airports by default (about 1,150), or medium and small ones too.
 */
@Component
public class AirportsLayer implements DataLayer {

	static final int TOP = 8;

	private final Airports airports;
	private final LayerDescriptor descriptor = new LayerDescriptor("airports", "Airports",
			"Airports with scheduled passenger flights, sized by how big they are. Click one for its codes, runways and "
					+ "a link to more.",
			"Travel", LayerKind.POINTS, TimeSupport.PRESENT_ONLY, Airports.SOURCE,
			List.of(new LayerOption("show", "Show", "large", List.of(
					new LayerOption.Choice("large", "Large airports"),
					new LayerOption.Choice("medium", "Large and medium airports"),
					new LayerOption.Choice("all", "All with scheduled flights")))));

	public AirportsLayer(Airports airports) {
		this.airports = airports;
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	static Size smallest(LayerQuery query) {
		return switch (String.valueOf(query.option("show"))) {
			case "medium" -> Size.MEDIUM;
			case "all" -> Size.SMALL;
			default -> Size.LARGE;
		};
	}

	static int value(Size size) {
		return switch (size) {
			case LARGE -> 3;
			case MEDIUM -> 2;
			case SMALL -> 1;
		};
	}

	/** Bigger airports first; within a class, the longer the main runway the busier it tends to be. */
	static final Comparator<Airport> BIGGEST_FIRST = Comparator.comparing(Airport::size)
			.thenComparing(a -> a.longestRunwayFt() == null ? 0 : a.longestRunwayFt(), Comparator.reverseOrder());

	@Override
	public FeatureCollection features(LayerQuery query) {
		Size smallest = smallest(query);
		List<Feature> features = new ArrayList<>();
		int count = 0;
		for (Airport a : airports.all()) {
			if (a.size().compareTo(smallest) > 0) {
				continue;
			}
			count++;
			Map<String, Object> props = new LinkedHashMap<>();
			props.put("value", value(a.size()));
			props.put("marker", "diamond");
			props.put("label", label(a));
			props.put("airport", a.icao());
			props.put("url", "https://ourairports.com/airports/" + a.icao() + "/");
			features.add(Feature.of("airport-" + a.icao(), Geometry.point(a.lon(), a.lat()), props));
		}
		Legend legend = Legend.categories("Airport size", List.of(
				new Category(1, "Small"), new Category(2, "Medium"), new Category(3, "Large")));
		return FeatureCollection.of(features, legend,
				new Summary(String.format("%,d airports with scheduled flights", count), List.of()));
	}

	/** "JFK · John F. Kennedy International Airport · New York" */
	static String label(Airport a) {
		return a.iata() + " · " + a.name() + (a.city() == null ? "" : " · " + a.city());
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		List<Airport> here = airports.all().stream().filter(a -> a.iso().equals(iso)).sorted(BIGGEST_FIRST).toList();
		if (here.isEmpty()) {
			return Optional.empty();
		}
		long large = here.stream().filter(a -> a.size() == Size.LARGE).count();
		List<Row> rows = new ArrayList<>();
		rows.add(new Row("With scheduled flights", here.size() + (large > 0 ? " (" + large + " large)" : "")));
		here.stream().limit(TOP).forEach(a -> rows.add(new Row(a.name() + " (" + a.iata() + ")",
				a.city() == null ? a.size().label() : a.city(), null, a.icao())));
		return Optional.of(new CountrySection(descriptor.id(), "Airports", rows, Airports.SOURCE));
	}
}
