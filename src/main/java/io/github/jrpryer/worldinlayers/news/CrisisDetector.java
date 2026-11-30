package io.github.jrpryer.worldinlayers.news;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.regex.Pattern;

import io.github.jrpryer.worldinlayers.classify.KeywordList;
import io.github.jrpryer.worldinlayers.classify.ReferenceListParser;
import io.github.jrpryer.worldinlayers.classify.TextMatching;
import org.springframework.stereotype.Component;

/** Flags disaster & crisis stories using src/main/resources/news/crisis-terms.yml. */
@Component
public class CrisisDetector {

	static final String TERMS_FILE = "news/crisis-terms.yml";

	private final List<Pattern> patterns;

	public CrisisDetector() {
		this(CrisisDetector.class.getClassLoader().getResourceAsStream(TERMS_FILE));
	}

	CrisisDetector(InputStream terms) {
		KeywordList list;
		try (terms) {
			list = new ReferenceListParser().parseKeywordList(terms, TERMS_FILE);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		patterns = list.terms().stream()
				.map(term -> TextMatching.compile(term, list.caseSensitive(), list.matchPlurals()))
				.toList();
	}

	public boolean isCrisis(String title, String summary) {
		String text = TextMatching.normalize(title + "\n" + (summary == null ? "" : summary));
		return patterns.stream().anyMatch(p -> p.matcher(text).find());
	}
}
