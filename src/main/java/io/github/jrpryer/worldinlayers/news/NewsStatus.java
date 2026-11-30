package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;

import org.springframework.stereotype.Component;

/** When news was last collected, by source. Shown on the map next to the Update button. */
@Component
public class NewsStatus {

	private volatile Instant lastRss;
	private volatile Instant lastGdelt;

	public void rssCollected(Instant at) {
		lastRss = at;
	}

	public void gdeltCollected(Instant at) {
		lastGdelt = at;
	}

	public Instant lastRss() {
		return lastRss;
	}

	public Instant lastGdelt() {
		return lastGdelt;
	}

	/** The most recent collection from any source, or null if none yet since startup. */
	public Instant lastAny() {
		if (lastRss == null) {
			return lastGdelt;
		}
		return lastGdelt == null || lastRss.isAfter(lastGdelt) ? lastRss : lastGdelt;
	}
}
