package io.github.jrpryer.worldinlayers.news;

import java.time.Instant;
import java.util.List;

import io.github.jrpryer.worldinlayers.classify.Classification;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.classify.Story;
import io.github.jrpryer.worldinlayers.classify.StoryClassifier;
import org.springframework.stereotype.Component;

/**
 * The shared last step for every news source: work out the story's country, classify its impact
 * (decision D1), flag crises, and store it. Ingesters only fetch and parse. Stories older than the ones kept
 * ({@link StoryRetention}) are passed over: they'd only be deleted again, and one hidden by the admin would come
 * back, as its stored copy (which keeps it out) is gone.
 */
@Component
public class NewsIngestion {

	/** Stand-in home country for the classifier when a story names none; it matches no real country. */
	static final String UNKNOWN_COUNTRY = "ZZ";

	/**
	 * Counts from one ingestion run.
	 *
	 * @param ownHeadlines how many of the stored stories have the outlet's own headline (not one rebuilt from the URL)
	 */
	public record Result(int seen, int stored, int ownHeadlines) {
	}

	private final StoryClassifier classifier;
	private final StoryLocator locator;
	private final CrisisDetector crisis;
	private final StoryRepository stories;
	private final StoryRetention retention;

	public NewsIngestion(StoryClassifier classifier, ReferenceLists lists, CrisisDetector crisis, StoryRepository stories,
			StoryRetention retention) {
		this.classifier = classifier;
		this.locator = new StoryLocator(lists.countries());
		this.crisis = crisis;
		this.stories = stories;
		this.retention = retention;
	}

	public Result store(List<IncomingStory> incoming) {
		int stored = 0;
		int ownHeadlines = 0;
		Instant oldestKept = retention.cutoff();
		for (IncomingStory s : incoming) {
			if (s.publishedAt() != null && s.publishedAt().isBefore(oldestKept)) {
				continue;
			}
			String home = s.hintIsStrong() && s.countryHint() != null
					? s.countryHint()
					: locator.locate(s.title(), s.summary()).orElse(s.countryHint());
			Classification classification = classifier.classify(
					new Story(s.title(), s.summary(), home == null ? UNKNOWN_COUNTRY : home));
			boolean isCrisis = s.crisisHint() || crisis.isCrisis(s.title(), s.summary());
			if (stories.insert(s, home, classification, isCrisis)) {
				stored++;
				ownHeadlines += s.titleFromUrl() ? 0 : 1;
			}
		}
		return new Result(incoming.size(), stored, ownHeadlines);
	}
}
