package io.github.jrpryer.worldinlayers.classify;

/**
 * Impact tier of a story (docs/tooling-survey.md, decision D1).
 * GLOBAL when any global list matches; otherwise REGIONAL.
 */
public enum Tier {
	REGIONAL,
	GLOBAL
}
