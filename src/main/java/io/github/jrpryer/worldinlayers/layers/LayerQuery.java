package io.github.jrpryer.worldinlayers.layers;

import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * What one layer is asked for: a timeline position plus the layer's option values.
 * At most one of {@code month} / {@code year} is set; neither means the present.
 * {@code options} always holds a value for every option the layer declares (defaults filled in).
 * {@code hidden} holds the ids the admin has hidden in this layer. Matching features and rows are removed
 * centrally anyway; a layer checks {@link #isHidden} only where hiding should change what it computes,
 * e.g. leaving a hidden country out of a "most coverage" ranking.
 * {@code focus} names the place inside the country the visitor picked (a state, region or city), for country
 * panel sections that can narrow to it, e.g. news that mentions it. Empty means the whole country.
 */
public record LayerQuery(YearMonth month, Year year, Map<String, String> options, Set<String> hidden, List<String> focus) {

	public LayerQuery {
		if (month != null && year != null) {
			throw new IllegalArgumentException("Set a month or a year, not both");
		}
		options = options == null ? Map.of() : Map.copyOf(options);
		hidden = hidden == null ? Set.of() : Set.copyOf(hidden);
		focus = focus == null ? List.of() : List.copyOf(focus);
	}

	public LayerQuery(YearMonth month, Year year, Map<String, String> options, Set<String> hidden) {
		this(month, year, options, hidden, List.of());
	}

	public LayerQuery(YearMonth month, Year year, Map<String, String> options) {
		this(month, year, options, Set.of());
	}

	public static LayerQuery present() {
		return new LayerQuery(null, null, Map.of());
	}

	public boolean isPresent() {
		return month == null && year == null;
	}

	public String option(String key) {
		return options.get(key);
	}

	public boolean isHidden(String id) {
		return id != null && hidden.contains(id);
	}

	public LayerQuery withHidden(Set<String> ids) {
		return new LayerQuery(month, year, options, ids, focus);
	}

	/** The same query narrowed to a place inside the country (its name, plus any other spellings). */
	public LayerQuery withFocus(List<String> names) {
		return new LayerQuery(month, year, options, hidden, names);
	}

	/** Parses the {@code at} URL parameter: empty for the present, "YYYY-MM" for a month, "YYYY" for a year. */
	public static LayerQuery parse(String at) {
		if (at == null || at.isBlank()) {
			return present();
		}
		String value = at.strip();
		try {
			if (value.matches("\\d{4}-\\d{2}")) {
				return new LayerQuery(YearMonth.parse(value), null, Map.of());
			}
			if (value.matches("\\d{4}")) {
				return new LayerQuery(null, Year.parse(value), Map.of());
			}
		}
		catch (DateTimeParseException e) {
			// fall through to the error below
		}
		throw new IllegalArgumentException("'at' must be YYYY or YYYY-MM, got: " + at);
	}

	/**
	 * Builds the query for one layer from request parameters, checking the timeline position against the
	 * layer's {@link TimeSupport} and each option value against its choices.
	 *
	 * @param param looks up a request parameter by option key (returns null when absent)
	 * @throws IllegalArgumentException with a message fit to show the visitor
	 */
	public static LayerQuery resolve(LayerDescriptor layer, String at, UnaryOperator<String> param, YearMonth now) {
		LayerQuery position = parse(at);
		if (!layer.time().allows(position, now)) {
			throw new IllegalArgumentException("Layer '" + layer.id() + "' has no data for " + position + " (" + layer.time() + ")");
		}
		Map<String, String> values = new LinkedHashMap<>();
		for (LayerOption option : layer.options()) {
			String requested = param.apply(option.key());
			if (requested == null || requested.isBlank()) {
				values.put(option.key(), option.defaultValue());
			}
			else if (option.allows(requested)) {
				values.put(option.key(), requested);
			}
			else {
				throw new IllegalArgumentException("Layer '" + layer.id() + "' has no " + option.key() + " '" + requested + "'");
			}
		}
		return new LayerQuery(position.month(), position.year(), values);
	}

	@Override
	public String toString() {
		return isPresent() ? "present" : (month != null ? month.toString() : year.toString());
	}
}
