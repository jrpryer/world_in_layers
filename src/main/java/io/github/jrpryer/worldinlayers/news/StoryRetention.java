package io.github.jrpryer.worldinlayers.news;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * How long stories are kept (decision D35): {@code news.keep-days}, 31 by default. Older stories are deleted, after
 * being added to the daily counts ({@link StoryRepository#prune}), so the map still counts them but their headlines
 * are gone. This keeps the database from growing without end: GDELT alone adds over 20,000 stories a day (about
 * 760 bytes each with their indexes), so a month is about 0.6 GB.
 */
@Component
public class StoryRetention {

	private final int days;
	private final Clock clock;

	@Autowired
	public StoryRetention(@Value("${news.keep-days:31}") int days) {
		this(days, Clock.systemUTC());
	}

	StoryRetention(int days, Clock clock) {
		if (days < 4) {
			// the map's default view is the last 72 hours: those must always have their headlines
			throw new IllegalArgumentException("news.keep-days must be at least 4, not " + days);
		}
		this.days = days;
		this.clock = clock;
	}

	public int days() {
		return days;
	}

	/**
	 * Stories published before this are deleted: the start of the UTC day {@link #days()} days ago. A whole day, so a
	 * day is either still all there or only counted.
	 */
	public Instant cutoff() {
		return LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant();
	}
}
