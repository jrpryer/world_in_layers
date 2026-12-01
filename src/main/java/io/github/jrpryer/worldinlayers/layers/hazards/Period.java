package io.github.jrpryer.worldinlayers.layers.hazards;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.Locale;

import io.github.jrpryer.worldinlayers.layers.LayerQuery;

/**
 * The days a hazard layer shows for a timeline position: a whole year, a whole month, or for the present the
 * last 12 months. Hazards such as eruptions and storms last days to years, so "now" covers a season rather
 * than a single day.
 *
 * @param from        first day, inclusive
 * @param to          last day, inclusive (never after today)
 * @param description e.g. "in 1991", "in March 2026", "in the last 12 months"
 */
record Period(LocalDate from, LocalDate to, String description) {

	static Period of(LayerQuery query, LocalDate today) {
		if (query.year() != null) {
			int y = query.year().getValue();
			return new Period(LocalDate.of(y, 1, 1), earlier(LocalDate.of(y, 12, 31), today), "in " + y);
		}
		if (query.month() != null) {
			YearMonth m = query.month();
			String name = m.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + m.getYear();
			return new Period(m.atDay(1), earlier(m.atEndOfMonth(), today), "in " + name);
		}
		return new Period(today.minusMonths(12).plusDays(1), today, "in the last 12 months");
	}

	boolean overlaps(LocalDate start, LocalDate end) {
		return !start.isAfter(to) && !end.isBefore(from);
	}

	private static LocalDate earlier(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}
}
