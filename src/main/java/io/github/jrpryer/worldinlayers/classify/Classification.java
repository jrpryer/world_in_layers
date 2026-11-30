package io.github.jrpryer.worldinlayers.classify;

import java.util.List;

/**
 * Result of classifying one story.
 *
 * @param tier GLOBAL if there is at least one hit, else REGIONAL
 * @param hits every list entry that matched, so a reviewer can see why
 */
public record Classification(Tier tier, List<Hit> hits) {

	public Classification {
		hits = List.copyOf(hits);
	}
}
