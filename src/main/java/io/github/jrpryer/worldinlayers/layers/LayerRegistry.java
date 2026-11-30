package io.github.jrpryer.worldinlayers.layers;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Collects every {@link DataLayer} bean at startup. Fails fast if two layers share an id. */
@Component
public class LayerRegistry {

	private final Map<String, DataLayer> byId = new LinkedHashMap<>();

	public LayerRegistry(ObjectProvider<DataLayer> layers) {
		layers.orderedStream()
				.sorted(Comparator.comparing((DataLayer l) -> l.descriptor().group()).thenComparing(l -> l.descriptor().title()))
				.forEach(layer -> {
					DataLayer clash = byId.putIfAbsent(layer.descriptor().id(), layer);
					if (clash != null) {
						throw new IllegalStateException("Two layers use the id '" + layer.descriptor().id() + "': "
								+ clash.getClass().getName() + " and " + layer.getClass().getName());
					}
				});
	}

	public List<LayerDescriptor> descriptors() {
		return byId.values().stream().map(DataLayer::descriptor).toList();
	}

	public Optional<DataLayer> find(String id) {
		return Optional.ofNullable(byId.get(id));
	}
}
