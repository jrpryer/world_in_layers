package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

import io.github.jrpryer.worldinlayers.news.gdelt.GdeltIngester;
import io.github.jrpryer.worldinlayers.news.rss.RssIngester;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the news sources on a timer: RSS feeds every 15 minutes, GDELT's 15-minute files as they appear.
 * On its first run GDELT also back-fills the previous {@code news.gdelt.backfill-hours} so the map has
 * data straight away. Turn everything off with {@code news.ingest.enabled=false} (the tests do).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "news.ingest.enabled", havingValue = "true", matchIfMissing = true)
class NewsSchedule {

	private static final Logger log = LoggerFactory.getLogger(NewsSchedule.class);

	private final RssIngester rss;
	private final GdeltIngester gdelt;
	private final NewsIngestion ingestion;
	private final NewsStatus status;
	private final int backfillFiles;
	private final Deque<String> gdeltQueue = new ArrayDeque<>();
	private String newestGdeltFile;

	NewsSchedule(RssIngester rss, GdeltIngester gdelt, NewsIngestion ingestion, NewsStatus status,
			@Value("${news.gdelt.backfill-hours:24}") int backfillHours) {
		this.rss = rss;
		this.gdelt = gdelt;
		this.ingestion = ingestion;
		this.status = status;
		this.backfillFiles = Math.max(0, backfillHours * 4);
	}

	@Scheduled(initialDelayString = "${news.rss.initial-delay:PT5S}", fixedDelayString = "${news.rss.interval:PT15M}")
	void collectRss() {
		try {
			NewsIngestion.Result result = ingestion.store(rss.fetchAll(Instant.now()));
			status.rssCollected(Instant.now());
			log.info("RSS: {} feeds, {} items, {} new stories", rss.feeds().size(), result.seen(), result.stored());
		}
		catch (RuntimeException e) {
			log.warn("RSS run failed: {}", e.getMessage(), e);
		}
	}

	/** Every minute: queue any new 15-minute file, then process one queued file (oldest first). */
	@Scheduled(initialDelayString = "${news.gdelt.initial-delay:PT15S}", fixedDelayString = "${news.gdelt.poll:PT1M}")
	void collectGdelt() {
		try {
			String latest = gdelt.latestStamp();
			if (newestGdeltFile == null) {
				for (int i = backfillFiles; i >= 1; i--) {
					gdeltQueue.add(GdeltIngester.earlierStamp(latest, i));
				}
				log.info("GDELT: back-filling {} files ({} hours)", backfillFiles, backfillFiles / 4);
			}
			if (!latest.equals(newestGdeltFile)) {
				gdeltQueue.add(latest);
				newestGdeltFile = latest;
			}
			// a few files per tick (more while back-filling): catches up in minutes without hammering GDELT
			int perTick = gdeltQueue.size() > 4 ? 12 : 4;
			for (int i = 0; i < perTick && !gdeltQueue.isEmpty(); i++) {
				String stamp = gdeltQueue.poll();
				NewsIngestion.Result result = ingestion.store(gdelt.fetchFile(stamp));
				log.info("GDELT {}: {} articles, {} new stories ({} files queued)", stamp, result.seen(), result.stored(), gdeltQueue.size());
			}
			status.gdeltCollected(Instant.now());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		catch (Exception e) {
			log.warn("GDELT run failed: {}", e.getMessage());
		}
	}
}
