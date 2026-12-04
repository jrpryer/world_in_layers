package io.github.jrpryer.worldinlayers.api;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.Feed;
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
 * Read-only layer API. Nothing here changes server state, so one visitor's choices can never affect
 * another's (requirement 3). The map keeps toggles, options and timeline position in the browser's URL.
 * Anything the admin has hidden (whole layers, features, summary rows) is removed here.
 */
@RestController
@RequestMapping("/api/layers")
class LayerController {

	/** Lines per page of a layer's list: a screenful or two. */
	static final int FEED_PAGE = 40;

	private final LayerRegistry registry;
	private final Visibility visibility;

	LayerController(LayerRegistry registry, Visibility visibility) {
		this.registry = registry;
		this.visibility = visibility;
	}

	@GetMapping
	List<LayerDescriptor> layers() {
		return registry.descriptors().stream().filter(d -> !visibility.isLayerHidden(d.id())).toList();
	}

	/**
	 * @param at     timeline position: omitted for the present, "YYYY-MM" for a month, "YYYY" for a year
	 * @param params the layer's option values by key, e.g. {@code language=es}; missing ones use defaults
	 */
	@GetMapping("/{id}")
	FeatureCollection features(@PathVariable String id, @RequestParam(required = false) String at,
			@RequestParam Map<String, String> params) {
		DataLayer layer = find(id);
		LayerQuery query = resolve(layer, at, params);
		try {
			return visibility.filter(id, layer.features(query));
		}
		catch (LayerUnavailableException e) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
		}
	}

	/**
	 * One page of a layer's scrollable list (e.g. the stories behind News impact), for the same query as
	 * {@link #features}.
	 *
	 * @param region only the lines about this country (ISO 3166-1 alpha-2); omitted for all
	 * @param after  the previous page's {@code next}; omitted for the first page
	 */
	@GetMapping("/{id}/feed")
	Feed feed(@PathVariable String id, @RequestParam(required = false) String at, @RequestParam(required = false) String region,
			@RequestParam(required = false) String after, @RequestParam Map<String, String> params) {
		DataLayer layer = find(id);
		LayerQuery query = resolve(layer, at, params);
		if (region != null && !region.matches("[A-Za-z]{2}")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a country code: '" + region + "'");
		}
		try {
			return layer.feed(query, region == null ? null : region.toUpperCase(java.util.Locale.ROOT), after, FEED_PAGE)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Layer '" + id + "' has no list"));
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}
		catch (LayerUnavailableException e) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
		}
	}

	private DataLayer find(String id) {
		return registry.find(id)
				.filter(l -> !visibility.isLayerHidden(id))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No layer called '" + id + "'"));
	}

	private LayerQuery resolve(DataLayer layer, String at, Map<String, String> params) {
		try {
			return LayerQuery.resolve(layer.descriptor(), at, params::get, YearMonth.now(ZoneOffset.UTC))
					.withHidden(visibility.hiddenIn(layer.descriptor().id()));
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}
	}
}
