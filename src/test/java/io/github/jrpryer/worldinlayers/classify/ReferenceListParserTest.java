package io.github.jrpryer.worldinlayers.classify;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.jrpryer.worldinlayers.config.ClasspathReferenceLists;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;

class ReferenceListParserTest {

	private final ReferenceListParser parser = new ReferenceListParser();

	private static ByteArrayInputStream yaml(String text) {
		return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void aLeadersPartyIsOptional() {
		List<Leader> leaders = parser.parseLeaders(yaml("""
				leaders:
				  - name: "Donald Trump"
				    countries: ["US"]
				    roles: ["head_of_government", "head_of_state"]
				    wikidata: "Q22686"
				    party: "Republican Party"
				  - name: "Charles III"
				    countries: ["GB"]
				    roles: ["head_of_state"]
				    wikidata: "Q43274"
				"""), "test");
		assertThat(leaders).extracting(Leader::party).containsExactly("Republican Party", null);
	}

	@Test
	void governmentTypesKeepTheFactbooksWholeTextOnlyWhenItSaysMore() {
		GovernmentTypes types = parser.parseGovernmentTypes(yaml("""
				governments:
				  - iso: "US"
				    type: "constitutional federal republic"
				  - iso: "NL"
				    type: "parliamentary constitutional monarchy"
				    full: "parliamentary constitutional monarchy; part of the Kingdom of the Netherlands"
				"""), "test");
		assertThat(types.of("US")).hasValue(new GovernmentTypes.GovernmentType("constitutional federal republic", null));
		assertThat(types.of("NL").orElseThrow().full()).endsWith("part of the Kingdom of the Netherlands");
		assertThat(types.of("FR")).isEmpty();
	}

	@Test
	void theGeneratedGovernmentTypesCoverTheCountryList() {
		DefaultResourceLoader loader = new DefaultResourceLoader();
		Set<String> countries = ClasspathReferenceLists.load(loader).countries().stream()
				.map(Country::iso).collect(Collectors.toSet());
		GovernmentTypes types = ClasspathReferenceLists.loadGovernmentTypes(loader);
		assertThat(countries).containsAll(types.byIso().keySet());
		assertThat(types.byIso()).hasSizeGreaterThan(countries.size() - 5);
		assertThat(types.byIso().values()).allSatisfy(t -> assertThat(t.type()).isNotBlank().doesNotContain("&nbsp;"));
	}
}
