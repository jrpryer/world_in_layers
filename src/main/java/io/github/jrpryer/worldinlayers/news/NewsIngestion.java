package io.github.jrpryer.worldinlayers.news;

import java.util.List;

import io.github.jrpryer.worldinlayers.classify.Classification;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.classify.Story;
import io.github.jrpryer.worldinlayers.classify.StoryClassifier;
import org.springframework.stereotype.Component;

/**
 * The shared last step for every news source: work out the story's country, classify its impact
 * (decision D1), flag crises, and store it. Ingesters only fetch and parse.
 */
@Component
public class NewsIngestion {

	/** Stand-in home country for the classifier when a story names none; it matches no real country. */
	static final String UNKNOWN_COUNTRY = "ZZ";

	/** Counts from one ingestion run. */
	public record Result(int seen, int stored) {
	}

	private final StoryClassifier classifier;
	private final StoryLocator locator;
	private final CrisisDetector crisis;
	private final StoryRepository stories;

	public NewsIngestion(StoryClassifier classifier, ReferenceLists lists, CrisisDetector crisis, StoryRepository stories) {
		this.classifier = classifier;
		this.locator = new StoryLocator(lists.countries());
		this.crisis = crisis;
		this.stories = stories;
	}

	public Result store(List<IncomingStory> incoming) {
		int stored = 0;
		for (IncomingStory s : incoming) {
			String home = s.hintIsStrong() && s.countryHint() != null
					? s.countryHint()
					: locator.locate(s.title(), s.summary()).orElse(s.countryHint());
			Classification classification = classifier.classify(
					new Story(s.title(), s.summary(), home == null ? UNKNOWN_COUNTRY : home));
			boolean isCrisis = s.crisisHint() || crisis.isCrisis(s.title(), s.summary());
			if (stories.insert(s, home, classification, isCrisis)) {
				stored++;
			}
		}
		return new Result(incoming.size(), stored);
	}
}
