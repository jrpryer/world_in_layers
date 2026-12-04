package io.github.jrpryer.worldinlayers.layers;

import java.util.List;

/**
 * One page of a layer's scrollable list ({@code GET /api/layers/{id}/feed}), e.g. the stories behind News impact,
 * newest first.
 *
 * @param items   this page
 * @param next    pass it back as {@code after} for the next page; null when there are no more
 * @param heading on the first page of a list narrowed to one country, what it holds ("472 Global-impact stories about
 *                Ukraine, newest first"); null otherwise (the summary's {@code feed} names the whole list)
 */
public record Feed(List<Item> items, String next, String heading) {

	public Feed {
		items = List.copyOf(items);
	}

	public Feed(List<Item> items, String next) {
		this(items, next, null);
	}

	/**
	 * One line of the list.
	 *
	 * @param title  the line's text, linked to {@code url}
	 * @param url    opens in a new tab; null for none
	 * @param meta   small text under the title, e.g. "Reuters · 2 h ago · Global"
	 * @param region the country the line is about (ISO code), which clicking the line selects; null for none
	 * @param place  that country's name
	 */
	public record Item(String title, String url, String meta, String region, String place) {
	}
}
