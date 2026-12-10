package io.github.jrpryer.worldinlayers.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.GovernmentTypes;
import io.github.jrpryer.worldinlayers.classify.KeywordList;
import io.github.jrpryer.worldinlayers.classify.Leader;
import io.github.jrpryer.worldinlayers.classify.ReferenceListParser;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternUtils;

/**
 * Loads the classifier's lists from the classpath:
 * every {@code keywords/*.yml} file (so a new list needs no code change), plus the generated
 * {@code reference/countries.yml} and {@code reference/political-leaders.yml}.
 */
public final class ClasspathReferenceLists {

	public static final String KEYWORD_FILES = "classpath:keywords/*.yml";
	public static final String COUNTRIES_FILE = "classpath:reference/countries.yml";
	public static final String LEADERS_FILE = "classpath:reference/political-leaders.yml";
	public static final String GOVERNMENTS_FILE = "classpath:reference/government-types.yml";

	private ClasspathReferenceLists() {
	}

	/** reference/government-types.yml, for the country card (the classifier doesn't use it). */
	public static GovernmentTypes loadGovernmentTypes(ResourceLoader loader) {
		try (InputStream in = loader.getResource(GOVERNMENTS_FILE).getInputStream()) {
			return new ReferenceListParser().parseGovernmentTypes(in, "reference/government-types.yml");
		}
		catch (IOException e) {
			throw new UncheckedIOException("Could not read the government types", e);
		}
	}

	public static ReferenceLists load(ResourceLoader loader) {
		ResourcePatternResolver resolver = ResourcePatternUtils.getResourcePatternResolver(loader);
		ReferenceListParser parser = new ReferenceListParser();
		try {
			Resource[] keywordFiles = resolver.getResources(KEYWORD_FILES);
			Arrays.sort(keywordFiles, Comparator.comparing(Resource::getFilename));
			List<KeywordList> keywordLists = new ArrayList<>();
			for (Resource file : keywordFiles) {
				try (InputStream in = file.getInputStream()) {
					keywordLists.add(parser.parseKeywordList(in, "keywords/" + file.getFilename()));
				}
			}
			List<Country> countries;
			try (InputStream in = resolver.getResource(COUNTRIES_FILE).getInputStream()) {
				countries = parser.parseCountries(in, "reference/countries.yml");
			}
			List<Leader> leaders;
			try (InputStream in = resolver.getResource(LEADERS_FILE).getInputStream()) {
				leaders = parser.parseLeaders(in, "reference/political-leaders.yml");
			}
			return new ReferenceLists(keywordLists, countries, leaders);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Could not read the classifier lists", e);
		}
	}
}
