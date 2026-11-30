package io.github.jrpryer.worldinlayers.layers.currency;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Which currencies each country uses, and used, back to 1900 (Unicode CLDR, prepared by
 * scripts/PrepareMapData.java into data/currencies.yml). At any date, the first currency in effect in
 * CLDR's order is the country's main currency; any others in effect are also legal tender.
 */
@Component
public class CurrencyData {

	static final String DATA_FILE = "data/currencies.yml";

	public record Currency(String code, String name, String symbol) {
		/** "Kenyan Shilling (KES)" */
		public String label() {
			return name + " (" + code + ")";
		}
	}

	/** One currency's period of use in a country. {@code from}/{@code to} may be null (open-ended). */
	public record Use(String code, LocalDate from, LocalDate to) {
		boolean activeOn(LocalDate date) {
			return (from == null || !from.isAfter(date)) && (to == null || !to.isBefore(date));
		}
	}

	private final Map<String, Currency> currencies = new TreeMap<>();
	private final Map<String, List<Use>> regions = new LinkedHashMap<>();

	public CurrencyData() {
		this(CurrencyData.class.getClassLoader().getResourceAsStream(DATA_FILE));
	}

	@SuppressWarnings("unchecked")
	CurrencyData(InputStream data) {
		if (data == null) {
			throw new IllegalStateException(DATA_FILE + " is missing; run: java scripts/PrepareMapData.java currencies");
		}
		Map<String, Object> root;
		try (data) {
			root = new Yaml(new SafeConstructor(new LoaderOptions())).load(data);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		((Map<String, Object>) root.get("currencies")).forEach((code, value) -> {
			Map<String, Object> c = (Map<String, Object>) value;
			currencies.put(code, new Currency(code, c.get("name").toString(), c.get("symbol").toString()));
		});
		((Map<String, Object>) root.get("regions")).forEach((iso, value) -> {
			List<Use> uses = new ArrayList<>();
			for (Object item : (List<Object>) value) {
				Map<String, Object> u = (Map<String, Object>) item;
				uses.add(new Use(u.get("code").toString(), date(u.get("from")), date(u.get("to"))));
			}
			regions.put(iso, List.copyOf(uses));
		});
	}

	private static LocalDate date(Object value) {
		if (value == null) {
			return null;
		}
		String s = value.toString();
		return switch (s.length()) {
			case 4 -> LocalDate.of(Integer.parseInt(s), 1, 1);
			case 7 -> LocalDate.parse(s + "-01");
			default -> LocalDate.parse(s);
		};
	}

	/** Currencies in use in a country on a date; the first is the main one. Empty if unknown. */
	public List<Currency> inUse(String iso, LocalDate date) {
		return regions.getOrDefault(iso, List.of()).stream()
				.filter(u -> u.activeOn(date))
				.map(u -> currency(u.code()))
				.distinct()
				.toList();
	}

	/** Where a currency is used on a date: ISO code -> true if it is the main currency there. */
	public Map<String, Boolean> whereUsed(String code, LocalDate date) {
		Map<String, Boolean> where = new LinkedHashMap<>();
		regions.forEach((iso, uses) -> {
			List<Currency> active = inUse(iso, date);
			for (int i = 0; i < active.size(); i++) {
				if (active.get(i).code().equals(code)) {
					where.put(iso, i == 0);
				}
			}
		});
		return where;
	}

	/** Each country's main currency on a date. */
	public Map<String, Currency> mainCurrencies(LocalDate date) {
		Map<String, Currency> main = new LinkedHashMap<>();
		regions.keySet().forEach(iso -> {
			List<Currency> active = inUse(iso, date);
			if (!active.isEmpty()) {
				main.put(iso, active.get(0));
			}
		});
		return main;
	}

	public Currency currency(String code) {
		return currencies.getOrDefault(code, new Currency(code, code, ""));
	}

	/** Every currency some country has used since 1900, by name. */
	public List<Currency> all() {
		return currencies.values().stream().sorted(Comparator.comparing(Currency::name)).toList();
	}
}
