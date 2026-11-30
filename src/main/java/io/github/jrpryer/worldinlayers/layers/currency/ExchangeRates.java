package io.github.jrpryer.worldinlayers.layers.currency;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Today's exchange rates, fetched at most every 6 hours (the sources update once a day).
 *
 * <ol>
 *   <li>ExchangeRate-API's open access endpoint: 160+ currencies, no key; requires attribution.</li>
 *   <li>Fallback: the European Central Bank's daily reference rates (about 30 major currencies).</li>
 *   <li>If both fail, the last rates fetched are kept.</li>
 * </ol>
 */
@Component
public class ExchangeRates {

	static final URI PRIMARY = URI.create("https://open.er-api.com/v6/latest/USD");
	static final URI ECB = URI.create("https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml");
	static final Duration REFRESH = Duration.ofHours(6);
	static final String PRIMARY_NAME = "ExchangeRate-API";
	static final String ECB_NAME = "European Central Bank";

	private static final Logger log = LoggerFactory.getLogger(ExchangeRates.class);
	private static final Pattern ECB_RATE = Pattern.compile("currency=['\"]([A-Z]{3})['\"]\\s+rate=['\"]([0-9.]+)['\"]");
	private static final Pattern ECB_DATE = Pattern.compile("time=['\"](\\d{4}-\\d{2}-\\d{2})['\"]");
	private static final JsonMapper JSON = JsonMapper.builder().build();

	/**
	 * @param perUsd units of each currency that one US dollar buys
	 */
	public record Rates(LocalDate date, Map<String, Double> perUsd, String source) {

		/** How many units of {@code base} one unit of {@code code} is worth, or null if either rate is unknown. */
		public Double value(String code, String base) {
			Double c = perUsd.get(code);
			Double b = perUsd.get(base);
			return c == null || b == null || c == 0 ? null : b / c;
		}
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record ErApiResponse(String result, @JsonProperty("time_last_update_unix") Long updated, Map<String, Double> rates) {
	}

	private final HttpFetcher fetcher;
	private final Clock clock;
	private final boolean offline;
	private Rates cached;
	private Instant fetchedAt = Instant.EPOCH;

	/** @param offline never contact the rate sources (set {@code currency.rates.offline=true}, as the tests do) */
	@Autowired
	public ExchangeRates(@Value("${currency.rates.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(20)), Clock.systemUTC(), offline);
	}

	ExchangeRates(HttpFetcher fetcher, Clock clock, boolean offline) {
		this.fetcher = fetcher;
		this.clock = clock;
		this.offline = offline;
	}

	/** Fetch again on the next request, even if the cached rates are less than 6 hours old. */
	public synchronized void expire() {
		fetchedAt = Instant.EPOCH;
	}

	/** True when rates are switched off ({@code currency.rates.offline}). */
	public boolean offline() {
		return offline;
	}

	/** @throws LayerUnavailableException if no source has ever answered (or offline) */
	public synchronized Rates current() {
		if (offline) {
			throw new LayerUnavailableException("Exchange rates are switched off (currency.rates.offline=true)", null);
		}
		Instant now = clock.instant();
		if (cached != null && fetchedAt.plus(REFRESH).isAfter(now)) {
			return cached;
		}
		try {
			cached = fetchPrimary();
			fetchedAt = now;
			return cached;
		}
		catch (Exception primaryFailure) {
			log.warn("{} failed ({}); trying the {}", PRIMARY_NAME, primaryFailure.getMessage(), ECB_NAME);
			try {
				cached = fetchEcb();
				fetchedAt = now;
				return cached;
			}
			catch (Exception ecbFailure) {
				if (Thread.currentThread().isInterrupted()) {
					throw new LayerUnavailableException("Interrupted while fetching exchange rates", ecbFailure);
				}
				if (cached != null) {
					log.warn("{} also failed ({}); keeping rates from {}", ECB_NAME, ecbFailure.getMessage(), cached.date());
					fetchedAt = now.minus(REFRESH).plus(Duration.ofMinutes(15)); // retry in 15 minutes
					return cached;
				}
				throw new LayerUnavailableException("No exchange-rate source answered: " + ecbFailure.getMessage(), ecbFailure);
			}
		}
	}

	Rates fetchPrimary() throws IOException, InterruptedException {
		ErApiResponse response = JSON.readValue(fetcher.getString(PRIMARY), ErApiResponse.class);
		if (!"success".equals(response.result()) || response.rates() == null || response.rates().isEmpty()) {
			throw new IOException("unexpected answer: " + response.result());
		}
		LocalDate date = response.updated() == null ? LocalDate.now(clock)
				: Instant.ofEpochSecond(response.updated()).atZone(ZoneOffset.UTC).toLocalDate();
		return new Rates(date, Map.copyOf(response.rates()), PRIMARY_NAME);
	}

	/** ECB rates are per euro; they are converted to per US dollar. */
	Rates fetchEcb() throws IOException, InterruptedException {
		String xml = fetcher.getString(ECB);
		Map<String, Double> perEur = new HashMap<>();
		Matcher m = ECB_RATE.matcher(xml);
		while (m.find()) {
			perEur.put(m.group(1), Double.parseDouble(m.group(2)));
		}
		Double usd = perEur.get("USD");
		if (usd == null) {
			throw new IOException("ECB file has no USD rate");
		}
		Map<String, Double> perUsd = new HashMap<>();
		perEur.forEach((code, rate) -> perUsd.put(code, rate / usd));
		perUsd.put("EUR", 1 / usd);
		Matcher d = ECB_DATE.matcher(xml);
		LocalDate date = d.find() ? LocalDate.parse(d.group(1)) : LocalDate.now(clock);
		return new Rates(date, Map.copyOf(perUsd), ECB_NAME);
	}
}
