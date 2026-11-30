package io.github.jrpryer.worldinlayers.layers;

import java.time.YearMonth;

/**
 * Which positions on the timeline a layer has data for. The timeline runs month by month for the last
 * {@value #RECENT_MONTH_COUNT} months, then year by year back to {@value #FIRST_YEAR}.
 * The map greys out the timeline slider for layers that can't follow it.
 */
public enum TimeSupport {
	/** Present day only; the slider is disabled for this layer (e.g. languages, decision D3). */
	PRESENT_ONLY,
	/** The last 12 months, month by month (e.g. layers built from ingested news). */
	RECENT_MONTHS,
	/** Recent months plus every year back to 1900 (e.g. borders, major historical events). */
	FULL_TIMELINE;

	public static final int FIRST_YEAR = 1900;
	public static final int RECENT_MONTH_COUNT = 12;

	public boolean allows(LayerQuery query, YearMonth now) {
		if (query.isPresent()) {
			return true;
		}
		boolean recentMonth = query.month() != null
				&& !query.month().isAfter(now)
				&& !query.month().isBefore(now.minusMonths(RECENT_MONTH_COUNT - 1));
		boolean pastYear = query.year() != null
				&& query.year().getValue() >= FIRST_YEAR
				&& query.year().getValue() <= now.getYear();
		return switch (this) {
			case PRESENT_ONLY -> false;
			case RECENT_MONTHS -> recentMonth;
			case FULL_TIMELINE -> recentMonth || pastYear;
		};
	}
}
