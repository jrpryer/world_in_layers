package io.github.jrpryer.worldinlayers.api;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.GovernmentTypes;
import io.github.jrpryer.worldinlayers.classify.GovernmentTypes.GovernmentType;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerRegistry;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.visibility.Visibility;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Everything the country focus panel shows: its form of government and current leaders, plus one section from
 * every layer that has something to say about the country at the chosen timeline position.
 */
@RestController
@RequestMapping("/api/countries")
class CountryController {

	/** @param party e.g. "Republican Party" or "Independent"; null for monarchs and where Wikidata gives none */
	record LeaderInfo(String name, List<String> roles, String wikidata, String party) {
	}

	/**
	 * @param name       null for places that aren't sovereign states (e.g. Greenland); the map has their name
	 * @param government today's form of government (CIA World Factbook); null when looking at the past or unknown
	 * @param leaders    current heads of state/government; empty when looking at the past
	 * @param sections   one per layer that has data for this country
	 */
	record CountryDetail(String iso, String name, GovernmentType government, List<LeaderInfo> leaders,
			List<CountrySection> sections) {
	}

	private final ReferenceLists lists;
	private final GovernmentTypes governments;
	private final LayerRegistry registry;
	private final Visibility visibility;

	CountryController(ReferenceLists lists, GovernmentTypes governments, LayerRegistry registry, Visibility visibility) {
		this.lists = lists;
		this.governments = governments;
		this.registry = registry;
		this.visibility = visibility;
	}

	/** Up to this many spellings of a picked place, each up to this long, narrow the panel (e.g. its news). */
	private static final int MAX_PLACE_NAMES = 4;
	private static final int MAX_PLACE_LENGTH = 80;

	/**
	 * @param params layer options namespaced by layer id, e.g. {@code languages.language=es}
	 * @param place  the place inside the country the visitor picked (a state, region or city), possibly with
	 *               other spellings ({@code place=Île-de-France&place=Ile-de-France}); sections such as the news
	 *               narrow to it
	 */
	@GetMapping("/{iso}")
	CountryDetail country(@PathVariable String iso, @RequestParam(required = false) String at,
			@RequestParam(name = "place", required = false) List<String> place,
			@RequestParam Map<String, String> params) {
		List<String> focus = place == null ? List.of() : place.stream()
				.map(String::strip)
				.filter(p -> !p.isEmpty() && p.length() <= MAX_PLACE_LENGTH)
				.distinct()
				.limit(MAX_PLACE_NAMES)
				.toList();
		String code = iso.strip().toUpperCase(Locale.ROOT);
		if (!code.matches("[A-Z]{2}")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Country code must be two letters, got: " + iso);
		}
		LayerQuery position;
		try {
			position = LayerQuery.parse(at);
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}

		String name = lists.countries().stream().filter(c -> c.iso().equals(code)).map(Country::name).findFirst().orElse(null);
		List<LeaderInfo> leaders = !position.isPresent() ? List.of() : lists.leaders().stream()
				.filter(l -> l.countries().contains(code))
				.filter(l -> !visibility.isHidden(Visibility.LEADERS, l.wikidata()))
				.map(l -> new LeaderInfo(l.name(), l.roles(), l.wikidata(), l.party()))
				.toList();
		GovernmentType government = position.isPresent() ? governments.of(code).orElse(null) : null;

		YearMonth now = YearMonth.now(ZoneOffset.UTC);
		List<CountrySection> sections = new ArrayList<>();
		for (LayerDescriptor descriptor : registry.descriptors()) {
			// a hidden layer, or this country hidden in that layer, contributes nothing
			if (visibility.isLayerHidden(descriptor.id()) || visibility.isHidden(descriptor.id(), code)) {
				continue;
			}
			DataLayer layer = registry.find(descriptor.id()).orElseThrow();
			try {
				LayerQuery query = LayerQuery.resolve(descriptor, at, key -> params.get(descriptor.id() + "." + key), now)
						.withHidden(visibility.hiddenIn(descriptor.id()))
						.withFocus(focus);
				Optional<CountrySection> section = layer.countrySection(code, query).map(visibility::filter);
				section.ifPresent(sections::add);
			}
			catch (IllegalArgumentException | LayerUnavailableException e) {
				// this layer has nothing for this time or option; leave its section out
			}
		}
		return new CountryDetail(code, name, government, leaders, sections);
	}
}
