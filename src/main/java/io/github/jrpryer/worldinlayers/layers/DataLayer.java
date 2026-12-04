package io.github.jrpryer.worldinlayers.layers;

import java.util.Optional;

/**
 * One toggleable data layer on the map: news impact, disasters, relations, languages, travel advisories, ...
 *
 * <p><b>Adding a layer</b> is meant to be one class: implement this interface, annotate it with
 * {@code @Component}, and it is picked up automatically by {@link LayerRegistry}. It then appears in
 * {@code GET /api/layers} and serves its data at {@code GET /api/layers/{id}?at=...}. The map draws it with
 * the generic renderer for its {@link LayerDescriptor#kind()}, so most new layers need no front-end code.
 *
 * <p>Data is returned as GeoJSON (see {@link FeatureCollection} for the property conventions):
 * <ul>
 *   <li>{@link LayerKind#REGION_SHADING}: one feature per country/province with {@code geometry: null} and a
 *       {@code region} property (ISO code). The map joins it to the border shapes it already has.</li>
 *   <li>{@link LayerKind#AREAS}: Polygon/MultiPolygon features with their own outlines, drawn on their own
 *       map layer, independent of country borders (e.g. a flood zone or a historical empire).</li>
 *   <li>{@link LayerKind#LINES}: line features between places, e.g. relations between two countries.</li>
 *   <li>{@link LayerKind#POINTS}: point features, e.g. an earthquake or a city.</li>
 * </ul>
 */
public interface DataLayer {

	/** What the layer is and how it behaves; shown in the layer list. */
	LayerDescriptor descriptor();

	/**
	 * The layer's data at one point on the timeline. Only called with a query the layer's
	 * {@link TimeSupport} allows and with every option filled in (the API checks this first).
	 *
	 * @throws LayerUnavailableException if an upstream source can't be reached
	 */
	FeatureCollection features(LayerQuery query);

	/**
	 * Optional: what this layer says about one country, for the country focus panel.
	 *
	 * @param iso ISO 3166-1 alpha-2 code
	 */
	default Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		return Optional.empty();
	}

	/**
	 * Optional: one page of the layer's scrollable list, for a layer whose {@link FeatureCollection.Summary#feed()}
	 * names one (e.g. every story News impact counts). Served at {@code GET /api/layers/{id}/feed}.
	 *
	 * @param region only the lines about this country (ISO code; the list's "From" filter, which follows the
	 *               selected country), or null for all of them
	 * @param after  the previous page's {@link Feed#next()}, or null for the first page
	 * @throws IllegalArgumentException if {@code after} isn't one of the layer's own
	 */
	default Optional<Feed> feed(LayerQuery query, String region, String after, int limit) {
		return Optional.empty();
	}
}
