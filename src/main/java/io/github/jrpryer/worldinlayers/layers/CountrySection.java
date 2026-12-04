package io.github.jrpryer.worldinlayers.layers;

import java.util.List;

/**
 * What one layer contributes to a country's focus panel, e.g. "Languages spoken" with one row per language.
 *
 * @param layerId the layer it came from
 * @param title   section heading
 * @param rows    label/value pairs (optionally linked), most important first
 * @param source  data credit for the section
 * @param more    how many more the layer's list has about this country than the section shows (e.g. the news
 *                after the 10 newest); the card then offers the list, narrowed to the country. 0 for none.
 */
public record CountrySection(String layerId, String title, List<Row> rows, String source, int more) {

	public CountrySection {
		rows = List.copyOf(rows);
	}

	public CountrySection(String layerId, String title, List<Row> rows, String source) {
		this(layerId, title, rows, source, 0);
	}
}
