package io.github.jrpryer.worldinlayers.layers;

import java.util.List;

/**
 * A setting the visitor can change for one layer, shown as a drop-down under the layer's toggle.
 * The chosen value travels in the URL, so it only affects that visitor.
 *
 * @param key          parameter name, e.g. "language" (lowercase letters, digits, dashes)
 * @param label        shown next to the drop-down
 * @param defaultValue used when the visitor hasn't chosen; must be one of {@code choices}
 * @param choices      the allowed values
 */
public record LayerOption(String key, String label, String defaultValue, List<Choice> choices) {

	/**
	 * One allowed value and the text shown for it. Choices with a {@code group} are listed under that
	 * heading in the drop-down, in the order given (e.g. "Over 100 million speakers", then "Other languages").
	 */
	public record Choice(String value, String label, String group) {

		public Choice(String value, String label) {
			this(value, label, null);
		}
	}

	public LayerOption {
		if (key == null || !key.matches("[a-z0-9]+(-[a-z0-9]+)*")) {
			throw new IllegalArgumentException("Option key must be lowercase words joined by dashes, got: " + key);
		}
		choices = List.copyOf(choices);
		if (choices.stream().noneMatch(c -> c.value().equals(defaultValue))) {
			throw new IllegalArgumentException("Option '" + key + "' default '" + defaultValue + "' is not one of its choices");
		}
	}

	public boolean allows(String value) {
		return choices.stream().anyMatch(c -> c.value().equals(value));
	}
}
