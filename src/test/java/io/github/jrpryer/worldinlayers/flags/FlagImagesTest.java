package io.github.jrpryer.worldinlayers.flags;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FlagImagesTest {

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13 };
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

	@Test
	void fetchesAListedFlagOnceAndThenServesItFromMemory() {
		List<URI> asked = new ArrayList<>();
		HttpFetcher fetcher = uri -> {
			asked.add(uri);
			return PNG;
		};
		FlagImages images = new FlagImages(Map.of("Q1439", "Flag of Texas.svg"), fetcher, false, CLOCK);

		assertThat(images.image("Q1439")).hasValueSatisfying(i -> assertThat(i.contentType()).isEqualTo("image/png"));
		assertThat(images.image("Q1439")).isPresent();
		assertThat(asked).containsExactly(URI.create("https://commons.wikimedia.org/wiki/Special:FilePath/Flag_of_Texas.svg?width=120"));
	}

	@Test
	void neverFetchesIdsThatAreNotOnTheList() {
		List<URI> asked = new ArrayList<>();
		FlagImages images = new FlagImages(Map.of("Q1439", "Flag of Texas.svg"), uri -> {
			asked.add(uri);
			return PNG;
		}, false, CLOCK);

		assertThat(images.image("Q42")).isEmpty();
		assertThat(asked).isEmpty();
	}

	@Test
	void anAnswerThatIsNotAnImageIsRefusedAndNotRetriedStraightAway() {
		List<URI> asked = new ArrayList<>();
		FlagImages images = new FlagImages(Map.of("Q22", "Flag of Scotland.svg"), uri -> {
			asked.add(uri);
			return "<html>Too many requests</html>".getBytes();
		}, false, CLOCK);

		assertThat(images.image("Q22")).isEmpty();
		assertThat(images.image("Q22")).isEmpty();
		assertThat(asked).hasSize(1);
	}

	@Test
	void aFailedDownloadIsReportedAsNoFlag() {
		FlagImages images = new FlagImages(Map.of("Q22", "Flag of Scotland.svg"), uri -> {
			throw new IOException("commons.wikimedia.org answered HTTP 429");
		}, false, CLOCK);

		assertThat(images.image("Q22")).isEmpty();
	}

	@Test
	void offlineMeansNoRequestsAtAll() {
		List<URI> asked = new ArrayList<>();
		FlagImages images = new FlagImages(Map.of("Q22", "Flag of Scotland.svg"), uri -> {
			asked.add(uri);
			return PNG;
		}, true, CLOCK);

		assertThat(images.image("Q22")).isEmpty();
		assertThat(asked).isEmpty();
	}

	@Test
	void fileNamesWithAccentsAndApostrophesAreEncoded() {
		assertThat(FlagImages.thumbnailUri("Flag of Côte d'Ivoire.svg").toString())
				.isEqualTo("https://commons.wikimedia.org/wiki/Special:FilePath/Flag_of_C%C3%B4te_d%27Ivoire.svg?width=120");
	}

	@Test
	void theBundledListCoversCountriesStatesRegionsAndCities() {
		Map<String, String> list = FlagImages.loadList();
		assertThat(list).containsEntry("Q142", "Flag of France.svg") // France
				.containsKey("Q1439") // Texas
				.containsKey("Q22") // Scotland
				.containsKey("Q5813"); // Canary Islands
	}
}
