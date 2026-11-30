package io.github.jrpryer.worldinlayers.layers.currency;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.currency.CurrencyData.Currency;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Real CLDR currency data; canned exchange rates (never touches the network). */
class CurrencyLayersTest {

	private static final CurrencyData DATA = new CurrencyData();
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

	private static final String ER_API = """
			{"result":"success","time_last_update_unix":1796000000,
			 "rates":{"USD":1,"EUR":0.92,"GBP":0.79,"KWD":0.307,"KES":129.5,"PAB":1,"JPY":150.0}}
			""";
	private static final String ECB = """
			<Cube><Cube time='2026-11-27'><Cube currency='USD' rate='1.0870'/><Cube currency='GBP' rate='0.8587'/></Cube></Cube>
			""";

	private static HttpFetcher answering(String erApi, String ecb) {
		return uri -> {
			String body = uri.getHost().contains("er-api") ? erApi : ecb;
			if (body == null) {
				throw new IOException("down");
			}
			return body.getBytes(StandardCharsets.UTF_8);
		};
	}

	private static final ExchangeRates RATES = new ExchangeRates(answering(ER_API, ECB), CLOCK, false);

	@Test
	void currencyHistoryFollowsTheDate() {
		assertThat(DATA.inUse("DE", LocalDate.of(1990, 7, 1))).extracting(Currency::code).containsExactly("DEM");
		assertThat(DATA.inUse("DE", LocalDate.of(2010, 7, 1))).extracting(Currency::code).containsExactly("EUR");
		// Panama: the balboa is the main currency, the US dollar is also legal tender
		assertThat(DATA.inUse("PA", LocalDate.of(2026, 1, 1))).extracting(Currency::code).startsWith("PAB").contains("USD");
		assertThat(DATA.currency("EUR").name()).isEqualTo("Euro");
	}

	@Test
	void ratesConvertBetweenAnyTwoCurrencies() {
		ExchangeRates.Rates rates = RATES.current();
		assertThat(rates.source()).isEqualTo("ExchangeRate-API");
		assertThat(rates.value("KWD", "USD")).isCloseTo(3.257, org.assertj.core.data.Offset.offset(0.001));
		assertThat(rates.value("USD", "EUR")).isEqualTo(0.92);
		assertThat(rates.value("XYZ", "USD")).isNull();
	}

	@Test
	void fallsBackToTheEcbWhenThePrimarySourceIsDown() {
		ExchangeRates.Rates rates = new ExchangeRates(answering(null, ECB), CLOCK, false).current();
		assertThat(rates.source()).isEqualTo("European Central Bank");
		assertThat(rates.date()).isEqualTo(LocalDate.of(2026, 11, 27));
		assertThat(rates.value("EUR", "USD")).isCloseTo(1.087, org.assertj.core.data.Offset.offset(0.0001));
	}

	@Test
	void valueLayerShadesByMainCurrencyAndRanksTheMostValuable() {
		CurrencyValueLayer layer = new CurrencyValueLayer(DATA, RATES);
		FeatureCollection data = layer.features(new LayerQuery(null, null, Map.of("base", "USD")));

		assertThat(data.features()).anySatisfy(f -> {
			assertThat(f.properties()).containsEntry("region", "KW");
			assertThat(f.properties().get("label").toString()).isEqualTo("Kuwaiti Dinar (KWD): 1 KWD = 3.26 USD");
		});
		assertThat(data.legend().scale()).isEqualTo("log");
		assertThat(data.summary().rows()).extracting(Row::label).first().isEqualTo("Kuwaiti Dinar (KWD)");
		assertThat(CurrencyValueLayer.format(0.0077220077)).isEqualTo("0.0077");
		assertThat(CurrencyValueLayer.format(1234.5)).isEqualTo("1,235");
	}

	@Test
	void areasLayerShowsWhereACurrencyIsUsedOverTime() {
		CurrencyAreasLayer layer = new CurrencyAreasLayer(DATA, RATES);
		FeatureCollection euro1990 = layer.features(new LayerQuery(null, java.time.Year.of(1990), Map.of("currency", "EUR")));
		FeatureCollection euro2010 = layer.features(new LayerQuery(null, java.time.Year.of(2010), Map.of("currency", "EUR")));
		assertThat(euro1990.features()).isEmpty();
		assertThat(euro2010.features()).extracting(f -> f.properties().get("region")).contains("DE", "FR", "IT");
		assertThat(euro2010.legend().categories()).hasSize(2);

		FeatureCollection dollar = layer.features(new LayerQuery(null, null, Map.of("currency", "USD")));
		assertThat(dollar.features()).anySatisfy(f -> {
			assertThat(f.properties()).containsEntry("region", "PA").containsEntry("value", CurrencyAreasLayer.ALSO_USED);
		});
	}

	@Test
	void countryPanelListsCurrenciesMainFirstWithTodaysValue() {
		CurrencyAreasLayer layer = new CurrencyAreasLayer(DATA, RATES);
		assertThat(layer.countrySection("KE", new LayerQuery(null, null, Map.of("currency", "EUR")))).hasValueSatisfying(s -> {
			assertThat(s.title()).isEqualTo("Currencies");
			assertThat(s.rows().get(0).label()).isEqualTo("Kenyan Shilling (KES)");
			assertThat(s.rows().get(0).value()).isEqualTo("Main currency · 1 KES = 0.0077 USD");
		});
		assertThat(layer.countrySection("DE", new LayerQuery(null, java.time.Year.of(1980), Map.of("currency", "EUR"))))
				.hasValueSatisfying(s -> {
					assertThat(s.title()).isEqualTo("Currencies in 1980");
					assertThat(s.rows().get(0).label()).contains("DEM");
				});
	}
}
