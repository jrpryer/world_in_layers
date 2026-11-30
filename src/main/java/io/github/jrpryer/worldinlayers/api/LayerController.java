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
 */
@RestController
@RequestMapping("/api/layers")
class LayerController {

	private final LayerRegistry registry;

	LayerController(LayerRegistry registry) {
		this.registry = registry;
	}

	@GetMapping
	List<LayerDescriptor> layers() {
		return registry.descriptors();
	}

	/**
	 * @param at     timeline position: omitted for the present, "YYYY-MM" for a month, "YYYY" for a year
	 * @param params the layer's option values by key, e.g. {@code language=es}; missing ones use defaults
	 */
	@GetMapping("/{id}")
	FeatureCollection features(@PathVariable String id, @RequestParam(required = false) String at,
			@RequestParam Map<String, String> params) {
		DataLayer layer = registry.find(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No layer called '" + id + "'"));
		LayerQuery query;
		try {
			query = LayerQuery.resolve(layer.descriptor(), at, params::get, YearMonth.now(ZoneOffset.UTC));
		}
		catch (IllegalArgumentException e) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
		}
		try {
			return layer.features(query);
		}
		catch (LayerUnavailableException e) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage(), e);
		}
	}
}
