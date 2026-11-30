package io.github.jrpryer.worldinlayers.layers.currency;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Category;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.layers.currency.CurrencyData.Currency;
import org.springframework.stereotype.Component;

/**
 * Where a chosen currency is used: as the main currency, or also accepted as legal tender (e.g. the US
 * dollar in Panama). Follows the timeline back to 1900, so moving it shows currency unions forming, such
 * as the euro replacing national currencies from 1999. The country panel lists every currency a country
 * uses, main one first, with today's value when looking at the present.
 */
@Component
public class CurrencyAreasLayer implements DataLayer {

	static final double MAIN = 2;
	static final double ALSO_USED = 1;

	private final CurrencyData currencies;
	private final ExchangeRates rates;
	private final LayerDescriptor descriptor;

	public CurrencyAreasLayer(CurrencyData currencies, ExchangeRates rates) {
		this.currencies = currencies;
		this.rates = rates;
		List<LayerOption.Choice> choices = currencies.all().stream()
				.map(c -> new LayerOption.Choice(c.code(), c.label()))
				.toList();
		this.descriptor = new LayerDescriptor("currency-areas", "Currency areas",
				"Where the chosen currency is the main currency, or also legal tender. Follows the timeline back to 1900. "
						+ "Click a country for every currency it uses.",
				"Economy", LayerKind.REGION_SHADING, TimeSupport.FULL_TIMELINE, "Unicode CLDR (currency history)",
				List.of(new LayerOption("currency", "Currency", "EUR", choices)));
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	/** The day a timeline position stands for: mid-month for months, 1 July for years. */
	static LocalDate dateFor(LayerQuery query) {
		if (query.month() != null) {
			return query.month().atDay(15);
		}
		if (query.year() != null) {
			return query.year().atMonthDay(java.time.MonthDay.of(7, 1));
		}
		return LocalDate.now(ZoneOffset.UTC);
	}

	static String when(LayerQuery query) {
		return query.isPresent() ? "today" : "in " + query;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Currency currency = currencies.currency(query.option("currency"));
		Map<String, Boolean> where = currencies.whereUsed(currency.code(), dateFor(query));
		List<Feature> features = new ArrayList<>();
		int main = 0;
		for (Map.Entry<String, Boolean> e : where.entrySet()) {
			boolean isMain = e.getValue();
			main += isMain ? 1 : 0;
			features.add(Feature.region(e.getKey(), Map.of(
					"value", isMain ? MAIN : ALSO_USED,
					"label", currency.name() + ": " + (isMain ? "main currency" : "also legal tender") + " " + when(query))));
		}
		Legend legend = Legend.categories("Where the " + currency.name() + " is used " + when(query),
				List.of(new Category(ALSO_USED, "Also legal tender"), new Category(MAIN, "Main currency")));
		Summary summary = new Summary(currency.label() + " " + when(query), List.of(
				new Row("Main currency in", main + (main == 1 ? " country or territory" : " countries and territories")),
				new Row("Also legal tender in", String.valueOf(where.size() - main))));
		return FeatureCollection.of(features, legend, summary);
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		List<Currency> used = currencies.inUse(iso, dateFor(query));
		if (used.isEmpty()) {
			return Optional.empty();
		}
		ExchangeRates.Rates today = null;
		if (query.isPresent()) {
			try {
				today = rates.current();
			}
			catch (LayerUnavailableException e) {
				// show the currencies without values
			}
		}
		List<Row> rows = new ArrayList<>();
		for (int i = 0; i < used.size(); i++) {
			Currency c = used.get(i);
			StringBuilder value = new StringBuilder(i == 0 ? "Main currency" : "Also legal tender");
			Double usd = today == null ? null : today.value(c.code(), "USD");
			if (usd != null && !"USD".equals(c.code())) {
				value.append(" · 1 ").append(c.code()).append(" = ").append(CurrencyValueLayer.format(usd)).append(" USD");
			}
			rows.add(new Row(c.label(), value.toString(), null, c.code()));
		}
		String source = today == null ? "Unicode CLDR" : "Unicode CLDR; rates: " + today.source();
		return Optional.of(new CountrySection(descriptor.id(), query.isPresent() ? "Currencies" : "Currencies in " + query, rows, source));
	}
}
