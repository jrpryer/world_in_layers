package io.github.jrpryer.worldinlayers.layers;

import java.time.Year;
import java.time.YearMonth;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/** The timeline rules every layer shares: monthly for the last 12 months, yearly back to 1900. */
class TimelineTest {

	private static final YearMonth NOW = YearMonth.of(2026, 11);

	@Test
	void parsesTimelinePositions() {
		assertThat(LayerQuery.parse(null).isPresent()).isTrue();
		assertThat(LayerQuery.parse("").isPresent()).isTrue();
		assertThat(LayerQuery.parse("2026-03").month()).isEqualTo(YearMonth.of(2026, 3));
		assertThat(LayerQuery.parse("1914").year()).isEqualTo(Year.of(1914));
		assertThatIllegalArgumentException().isThrownBy(() -> LayerQuery.parse("2026-13"));
		assertThatIllegalArgumentException().isThrownBy(() -> LayerQuery.parse("last-week"));
	}

	@Test
	void presentOnlyLayersHaveNoHistory() {
		assertThat(TimeSupport.PRESENT_ONLY.allows(LayerQuery.present(), NOW)).isTrue();
		assertThat(TimeSupport.PRESENT_ONLY.allows(LayerQuery.parse("2026-10"), NOW)).isFalse();
	}

	@Test
	void recentLayersCoverTheLastTwelveMonths() {
		assertThat(TimeSupport.RECENT_MONTHS.allows(LayerQuery.parse("2026-11"), NOW)).isTrue();
		assertThat(TimeSupport.RECENT_MONTHS.allows(LayerQuery.parse("2025-12"), NOW)).isTrue();
		assertThat(TimeSupport.RECENT_MONTHS.allows(LayerQuery.parse("2025-11"), NOW)).isFalse();
		assertThat(TimeSupport.RECENT_MONTHS.allows(LayerQuery.parse("2026-12"), NOW)).isFalse();
		assertThat(TimeSupport.RECENT_MONTHS.allows(LayerQuery.parse("1990"), NOW)).isFalse();
	}

	@Test
	void fullTimelineLayersGoBackTo1900() {
		assertThat(TimeSupport.FULL_TIMELINE.allows(LayerQuery.parse("1900"), NOW)).isTrue();
		assertThat(TimeSupport.FULL_TIMELINE.allows(LayerQuery.parse("1899"), NOW)).isFalse();
		assertThat(TimeSupport.FULL_TIMELINE.allows(LayerQuery.parse("2026-06"), NOW)).isTrue();
		assertThat(TimeSupport.FULL_TIMELINE.allows(LayerQuery.parse("2027"), NOW)).isFalse();
	}
}
