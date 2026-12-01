package io.github.jrpryer.worldinlayers.refresh;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.currency.ExchangeRates;
import io.github.jrpryer.worldinlayers.layers.earthquakes.EarthquakesLayer;
import io.github.jrpryer.worldinlayers.layers.hazards.StormsLayer;
import io.github.jrpryer.worldinlayers.layers.hazards.WildfiresLayer;
import io.github.jrpryer.worldinlayers.news.NewsIngestion;
import io.github.jrpryer.worldinlayers.news.NewsStatus;
import io.github.jrpryer.worldinlayers.news.gdelt.GdeltIngester;
import io.github.jrpryer.worldinlayers.news.rss.RssIngester;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The map's Update button: collect news, earthquakes and exchange rates right now instead of waiting for
 * the next scheduled run.
 *
 * <p>The cooldown is site-wide ({@value #COOLDOWN_MINUTES} minutes between manual updates, whoever presses
 * the button), because one visitor's update refreshes the data for everyone, and a per-visitor limit
 * couldn't stop anyone from hammering the news sources. Collection also runs on its own schedule, so the
 * data is never more than about 15 minutes old even if nobody presses anything.
 */
@Component
public class DataRefresh {

	static final int COOLDOWN_MINUTES = 15;
	static final Duration COOLDOWN = Duration.ofMinutes(COOLDOWN_MINUTES);

	private static final Logger log = LoggerFactory.getLogger(DataRefresh.class);

	/** What the map shows next to the Update button. */
	public record Status(Instant dataCollectedAt, Instant lastUpdateAt, Instant nextUpdateAt, boolean updating,
			boolean newsCollection, int cooldownMinutes) {
	}

	public record Result(Instant updatedAt, Instant nextUpdateAt, int storiesChecked, int newStories, List<String> problems) {
	}

	/** Thrown when the cooldown hasn't passed yet. */
	public static class TooSoon extends RuntimeException {
		private final Instant nextUpdateAt;

		TooSoon(Instant nextUpdateAt) {
			super("The data was updated less than " + COOLDOWN_MINUTES + " minutes ago");
			this.nextUpdateAt = nextUpdateAt;
		}

		public Instant nextUpdateAt() {
			return nextUpdateAt;
		}
	}

	/** Thrown when an update is already running. */
	public static class Busy extends RuntimeException {
		Busy() {
			super("An update is already running");
		}
	}

	private final RssIngester rss;
	private final GdeltIngester gdelt;
	private final NewsIngestion ingestion;
	private final NewsStatus newsStatus;
	private final EarthquakesLayer earthquakes;
	private final StormsLayer storms;
	private final WildfiresLayer fires;
	private final ExchangeRates rates;
	private final boolean newsCollection;
	private final Clock clock;
	private final ReentrantLock running = new ReentrantLock();
	private volatile Instant lastUpdate;

	@Autowired
	public DataRefresh(RssIngester rss, GdeltIngester gdelt, NewsIngestion ingestion, NewsStatus newsStatus,
			EarthquakesLayer earthquakes, StormsLayer storms, WildfiresLayer fires, ExchangeRates rates,
			@Value("${news.ingest.enabled:true}") boolean newsCollection) {
		this(rss, gdelt, ingestion, newsStatus, earthquakes, storms, fires, rates, newsCollection, Clock.systemUTC());
	}

	DataRefresh(RssIngester rss, GdeltIngester gdelt, NewsIngestion ingestion, NewsStatus newsStatus,
			EarthquakesLayer earthquakes, StormsLayer storms, WildfiresLayer fires, ExchangeRates rates, boolean newsCollection, Clock clock) {
		this.rss = rss;
		this.gdelt = gdelt;
		this.ingestion = ingestion;
		this.newsStatus = newsStatus;
		this.earthquakes = earthquakes;
		this.storms = storms;
		this.fires = fires;
		this.rates = rates;
		this.newsCollection = newsCollection;
		this.clock = clock;
	}

	public Status status() {
		Instant next = lastUpdate == null ? null : lastUpdate.plus(COOLDOWN);
		if (next != null && !next.isAfter(clock.instant())) {
			next = null; // available now
		}
		return new Status(newsStatus.lastAny(), lastUpdate, next, running.isLocked(), newsCollection, COOLDOWN_MINUTES);
	}

	/**
	 * @throws TooSoon if the last manual update was less than 15 minutes ago
	 * @throws Busy    if an update is already running
	 */
	public Result updateNow() {
		Instant now = clock.instant();
		if (lastUpdate != null && lastUpdate.plus(COOLDOWN).isAfter(now)) {
			throw new TooSoon(lastUpdate.plus(COOLDOWN));
		}
		if (!running.tryLock()) {
			throw new Busy();
		}
		try {
			lastUpdate = now; // start the cooldown now, so a failing source can't be retried in a loop
			List<String> problems = new ArrayList<>();
			int checked = 0;
			int stored = 0;

			if (newsCollection) {
				try {
					NewsIngestion.Result r = ingestion.store(rss.fetchAll(now));
					checked += r.seen();
					stored += r.stored();
					newsStatus.rssCollected(clock.instant());
				}
				catch (RuntimeException e) {
					problems.add("RSS feeds: " + e.getMessage());
				}
				try {
					NewsIngestion.Result r = ingestion.store(gdelt.fetchFile(gdelt.latestStamp()));
					checked += r.seen();
					stored += r.stored();
					newsStatus.gdeltCollected(clock.instant());
				}
				catch (Exception e) {
					if (e instanceof InterruptedException) {
						Thread.currentThread().interrupt();
					}
					problems.add("GDELT: " + e.getMessage());
				}
			}

			earthquakes.clearRecent();
			storms.expire(); // the newest storms and this week's fires are fetched again when next shown
			fires.expire();

			if (!rates.offline()) {
				rates.expire();
				try {
					rates.current();
				}
				catch (LayerUnavailableException e) {
					problems.add("Exchange rates: " + e.getMessage());
				}
			}

			log.info("Manual update: {} stories checked, {} new; problems: {}", checked, stored, problems.isEmpty() ? "none" : problems);
			return new Result(clock.instant(), lastUpdate.plus(COOLDOWN), checked, stored, problems);
		}
		finally {
			running.unlock();
		}
	}
}
