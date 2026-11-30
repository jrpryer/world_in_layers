package io.github.jrpryer.worldinlayers.classify;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The matching rules, tested against small hand-made lists so each rule is isolated. */
class StoryClassifierTest {

	private static final StoryClassifier CLASSIFIER = StoryClassifier.from(new ReferenceLists(
			List.of(
					new KeywordList("finance", "Finance", false, true, List.of("interest rate", "tariff", "bank")),
					new KeywordList("bodies", "Bodies", false, false, List.of("WHO", "UN", "World Health Organization"))),
			List.of(
					new Country("FR", "France", List.of("France"), List.of("French")),
					new Country("MX", "Mexico", List.of("Mexico"), List.of("Mexican")),
					new Country("CD", "DR Congo", List.of("Democratic Republic of the Congo"), List.of()),
					new Country("CG", "Republic of the Congo", List.of("Republic of the Congo"), List.of()),
					new Country("CI", "Ivory Coast", List.of("Ivory Coast", "Côte d'Ivoire"), List.of())),
			List.of(new Leader("Emmanuel Macron", List.of("Macron"), List.of("FR"), List.of("head_of_state"), "Q3052772"))));

	private static Classification classify(String title, String home) {
		return CLASSIFIER.classify(new Story(title, null, home));
	}

	@Test
	void storyWithNoMatchesIsRegional() {
		Classification result = classify("City council approves new bike lanes", "US");
		assertThat(result.tier()).isEqualTo(Tier.REGIONAL);
		assertThat(result.hits()).isEmpty();
	}

	@Test
	void keywordMakesStoryGlobalAndSaysWhy() {
		Classification result = classify("Fears grow over interest rate rise", "US");
		assertThat(result.tier()).isEqualTo(Tier.GLOBAL);
		assertThat(result.hits()).singleElement().satisfies(hit -> {
			assertThat(hit.list()).isEqualTo("finance");
			assertThat(hit.entryId()).isEqualTo("interest rate");
			assertThat(hit.matched()).isEqualTo("interest rate");
		});
	}

	@Test
	void summaryIsSearchedToo() {
		Classification result = CLASSIFIER.classify(new Story("Markets react", "Analysts expect a new tariff.", "US"));
		assertThat(result.tier()).isEqualTo(Tier.GLOBAL);
	}

	@Test
	void matchesWholeWordsOnly() {
		assertThat(classify("Riverbank cleanup begins", "US").tier()).isEqualTo(Tier.REGIONAL);
		assertThat(classify("Bank workers strike", "US").tier()).isEqualTo(Tier.GLOBAL);
	}

	@Test
	void matchesPluralsWhenTheListAllowsIt() {
		assertThat(classify("New tariffs announced", "US").hits())
				.extracting(Hit::matched).containsExactly("tariffs");
	}

	@Test
	void ordinaryTermsIgnoreCaseAndExtraWhitespace() {
		assertThat(classify("INTEREST RATE SHOCK", "US").tier()).isEqualTo(Tier.GLOBAL);
		assertThat(CLASSIFIER.classify(new Story("Interest\n   rate fears", null, "US")).tier()).isEqualTo(Tier.GLOBAL);
	}

	@Test
	void acronymsAreCaseSensitive() {
		assertThat(classify("WHO issues warning", "US").tier()).isEqualTo(Tier.GLOBAL);
		assertThat(classify("Who won the game?", "US").tier()).isEqualTo(Tier.REGIONAL);
		assertThat(classify("Un día en la playa", "ES").tier()).isEqualTo(Tier.REGIONAL);
	}

	@Test
	void homeCountryDoesNotCount() {
		assertThat(classify("France opens new museum", "FR").tier()).isEqualTo(Tier.REGIONAL);
		assertThat(classify("French chefs win award", "FR").tier()).isEqualTo(Tier.REGIONAL);
	}

	@Test
	void otherCountryNamesAndDemonymsCount() {
		Classification result = classify("Mexicans flock to Texas beaches", "US");
		assertThat(result.tier()).isEqualTo(Tier.GLOBAL);
		assertThat(result.hits()).singleElement().satisfies(hit -> {
			assertThat(hit.list()).isEqualTo(StoryClassifier.OTHER_COUNTRY);
			assertThat(hit.country()).isEqualTo("MX");
			assertThat(hit.matched()).isEqualTo("Mexicans");
		});
	}

	@Test
	void longestNameWins() {
		String title = "Democratic Republic of the Congo opens new rail line";
		assertThat(classify(title, "CD").tier()).isEqualTo(Tier.REGIONAL);
		assertThat(classify(title, "CG").hits()).extracting(Hit::country).containsExactly("CD");
	}

	@Test
	void accentsAndCurlyApostrophesAreIgnored() {
		assertThat(classify("Cote d’Ivoire election results", "FR").hits())
				.extracting(Hit::country).containsExactly("CI");
	}

	@Test
	void namedLeaderCountsEvenInTheirOwnCountry() {
		Classification result = classify("Macron visits Lyon", "FR");
		assertThat(result.tier()).isEqualTo(Tier.GLOBAL);
		assertThat(result.hits()).extracting(Hit::list).containsExactly(StoryClassifier.POLITICAL_LEADER);
	}

	@Test
	void eachEntryIsReportedOnce() {
		assertThat(classify("Emmanuel Macron speaks; Macron later meets the WHO", "FR").hits())
				.extracting(Hit::entryId).containsExactly("Q3052772", "WHO");
	}
}
