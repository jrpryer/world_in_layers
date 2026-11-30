package io.github.jrpryer.worldinlayers.news;

import java.util.List;

import io.github.jrpryer.worldinlayers.classify.Country;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StoryLocatorTest {

	private static final StoryLocator LOCATOR = new StoryLocator(List.of(
			new Country("KE", "Kenya", List.of("Kenya"), List.of("Kenyan"), List.of("Nairobi"), List.of("KE")),
			new Country("UG", "Uganda", List.of("Uganda"), List.of("Ugandan"), List.of("Kampala"), List.of("UG")),
			new Country("CD", "DR Congo", List.of("Democratic Republic of the Congo"), List.of(), List.of("Kinshasa"), List.of("CG")),
			new Country("CG", "Republic of the Congo", List.of("Republic of the Congo"), List.of(), List.of("Brazzaville"), List.of("CF"))));

	@Test
	void findsTheCountryNamedInTheHeadline() {
		assertThat(LOCATOR.locate("Kenyan police clash with protesters", null)).contains("KE");
	}

	@Test
	void capitalsCountToo() {
		assertThat(LOCATOR.locate("Floods hit Kampala suburbs", "Thousands moved to shelters.")).contains("UG");
	}

	@Test
	void headlineOutweighsSummary() {
		assertThat(LOCATOR.locate("Uganda opens border crossing", "Traders from Kenya welcomed the move. Kenya hopes for more."))
				.contains("UG");
	}

	@Test
	void tiesGoToTheFirstMention() {
		assertThat(LOCATOR.locate("Kenya and Uganda sign trade deal", null)).contains("KE");
	}

	@Test
	void longestNameWins() {
		assertThat(LOCATOR.locate("Democratic Republic of the Congo holds election", null)).contains("CD");
	}

	@Test
	void emptyWhenNoCountryIsNamed() {
		assertThat(LOCATOR.locate("Central bank holds rates steady", "Markets were calm.")).isEmpty();
	}
}
