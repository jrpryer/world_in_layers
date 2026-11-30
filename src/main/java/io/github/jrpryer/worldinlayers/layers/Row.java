package io.github.jrpryer.worldinlayers.layers;

/**
 * One line of a small table shown on the map: in a country panel section or a layer summary.
 *
 * @param label left-hand text, e.g. "Spanish" or a news headline
 * @param value right-hand text, e.g. "83% · official"
 * @param url   optional link for the label (opens in a new tab); null for none
 */
public record Row(String label, String value, String url) {

	public Row(String label, String value) {
		this(label, value, null);
	}
}
