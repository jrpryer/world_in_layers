package io.github.jrpryer.worldinlayers.layers;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Describes a layer for the layer list and tells the map how to draw it.
 *
 * @param id          stable id used in URLs, e.g. "news-impact" (lowercase letters, digits, dashes)
 * @param title       name shown on the layer toggle
 * @param description one or two sentences shown as help text
 * @param group       heading the toggle is listed under, e.g. "News", "Hazards", "People & culture"
 * @param kind        how the map draws it
 * @param time        which timeline positions it has data for
 * @param attribution data credit shown whenever the layer is on, e.g. "U.S. Geological Survey"
 * @param options     settings the visitor can change, e.g. which language to show; may be empty
 */
public record LayerDescriptor(String id, String title, String description, String group, LayerKind kind,
		TimeSupport time, String attribution, List<LayerOption> options) {

	public LayerDescriptor {
		if (id == null || !id.matches("[a-z0-9]+(-[a-z0-9]+)*")) {
			throw new IllegalArgumentException("Layer id must be lowercase words joined by dashes, got: " + id);
		}
		options = options == null ? List.of() : List.copyOf(options);
		Set<String> keys = new HashSet<>();
		for (LayerOption option : options) {
			if (!keys.add(option.key())) {
				throw new IllegalArgumentException("Layer '" + id + "' has two options called '" + option.key() + "'");
			}
		}
	}
}
