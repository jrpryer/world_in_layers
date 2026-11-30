package io.github.jrpryer.worldinlayers.layers.currency;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.layers.currency.CurrencyData.Currency;
import org.springframework.stereotype.Component;

/**
 * What each country's main currency is worth today, in a chosen base currency, with the most valuable
 * currencies listed under the legend. Values span from fractions of a cent to several dollars, so the
 * colour scale is logarithmic.
 */
@Component
public class CurrencyValueLayer implements DataLayer {

	static final List<String> BASES = List.of("USD", "EUR", "GBP", "JPY", "CNY", "INR", "CHF", "CAD", "AUD", "BRL", "MXN", "ZAR");
	static final int TOP = 10;

	private final CurrencyData currencies;
	private final ExchangeRates rates;
	private final LayerDescriptor descriptor;

	public CurrencyValueLayer(CurrencyData currencies, ExchangeRates rates) {
		this.currencies = currencies;
		this.rates = rates;
		List<LayerOption.Choice> choices = BASES.stream()
				.map(code -> new LayerOption.Choice(code, currencies.currency(code).label()))
				.toList();
		this.descriptor = new LayerDescriptor("currency-value", "Currency value",
				"What one unit of each country's main currency is worth today, compared with the chosen currency. "
						+ "Listed below: the most valuable currencies today. Click a country for all the currencies it uses.",
				"Economy", LayerKind.REGION_SHADING, TimeSupport.PRESENT_ONLY,
				"Rates by ExchangeRate-API (exchangerate-api.com), European Central Bank as fallback; currencies: Unicode CLDR",
				List.of(new LayerOption("base", "Compared with", "USD", choices)));
	}

	@Override
	public LayerDescriptor descriptor() {
		return descriptor;
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		String base = query.option("base");
		ExchangeRates.Rates today = rates.current();
		Map<String, Currency> main = currencies.mainCurrencies(LocalDate.now(ZoneOffset.UTC));

		List<Feature> features = new ArrayList<>();
		Map<String, Double> valueByCurrency = new LinkedHashMap<>();
		double min = Double.MAX_VALUE;
		double max = 0;
		for (Map.Entry<String, Currency> e : main.entrySet()) {
			Currency c = e.getValue();
			Double value = today.value(c.code(), base);
			if (value == null || query.isHidden(c.code())) {
				continue; // no rate, or the admin hid this currency (e.g. a bad rate): leave its countries unshaded
			}
			valueByCurrency.put(c.code(), value);
			min = Math.min(min, value);
			max = Math.max(max, value);
			features.add(Feature.region(e.getKey(), Map.of(
					"value", value,
					"label", c.label() + ": 1 " + c.code() + " = " + format(value) + " " + base,
					"currency", c.code())));
		}
		List<Row> top = valueByCurrency.entrySet().stream()
				.sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
				.limit(TOP)
				.map(e -> new Row(currencies.currency(e.getKey()).label(), format(e.getValue()) + " " + base, null, e.getKey()))
				.toList();
		String date = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(today.date());
		Summary summary = new Summary("Most valuable currencies (rates of " + date + ", " + today.source() + ")", top);
		Legend legend = Legend.log("Value of 1 unit of the main currency, in " + base, " " + base,
				features.isEmpty() ? 0.001 : min, features.isEmpty() ? 1 : max);
		return FeatureCollection.of(features, legend, summary);
	}

	/** 3.26, 0.0077, 0.000024, 1,234 */
	static String format(double value) {
		if (value >= 100) {
			return String.format(Locale.ENGLISH, "%,.0f", value);
		}
		if (value >= 1) {
			return String.format(Locale.ENGLISH, "%.2f", value);
		}
		return new java.math.BigDecimal(value).round(new java.math.MathContext(2)).stripTrailingZeros().toPlainString();
	}
}
