package io.github.jrpryer.worldinlayers.layers;

import java.util.List;

/**
 * What one layer contributes to a country's focus panel, e.g. "Languages spoken" with one row per language.
 *
 * @param layerId the layer it came from
 * @param title   section heading
 * @param rows    label/value pairs (optionally linked), most important first
 * @param source  data credit for the section
 */
public record CountrySection(String layerId, String title, List<Row> rows, String source) {

	public CountrySection {
		rows = List.copyOf(rows);
	}
}
