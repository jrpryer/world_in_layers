package io.github.jrpryer.worldinlayers.api;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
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
		DataLayer layer = registry.find(id)
				.filter(l -> !visibility.isLayerHidden(id))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No layer called '" + id + "'"));
		LayerQuery query;
		try {
			query = LayerQuery.resolve(layer.descriptor(), at, params::get, YearMonth.now(ZoneOffset.UTC))
					.withHidden(visibility.hiddenIn(id));
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}
		try {
			return visibility.filter(id, layer.features(query));
		}
		catch (LayerUnavailableException e) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
		}
	}
}
