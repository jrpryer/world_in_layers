package io.github.jrpryer.worldinlayers.classify;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import io.github.jrpryer.worldinlayers.config.ClasspathReferenceLists;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs src/test/resources/sample-headlines.yml through the classifier with the real lists. */
class SampleHeadlinesTest {

	private static final ReferenceLists LISTS = ClasspathReferenceLists.load(new DefaultResourceLoader());
	private static final StoryClassifier CLASSIFIER = StoryClassifier.from(LISTS);

	@Test
	void realListsLoad() {
		assertThat(LISTS.keywordLists()).extracting(KeywordList::id)
				.contains("finance", "global_politics", "international_bodies")
				.doesNotHaveDuplicates();
		assertThat(LISTS.countries()).hasSizeGreaterThan(180).extracting(Country::iso).doesNotHaveDuplicates();
		assertThat(LISTS.leaders()).hasSizeGreaterThan(100);
	}

	static Stream<Arguments> samples() throws IOException {
		try (InputStream in = SampleHeadlinesTest.class.getResourceAsStream("/sample-headlines.yml")) {
			List<Map<String, Object>> rows = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
			return rows.stream().map(row -> Arguments.of(
					row.get("title").toString(), row.get("home").toString(), Tier.valueOf(row.get("expect").toString())));
		}
	}

	@ParameterizedTest(name = "[{1}] {0} -> {2}")
	@MethodSource("samples")
	void sampleHeadline(String title, String home, Tier expected) {
		Classification result = CLASSIFIER.classify(new Story(title, null, home));
		assertThat(result.tier())
				.as("tier for \"%s\" (home %s); hits: %s", title, home, result.hits())
				.isEqualTo(expected);
	}
}
