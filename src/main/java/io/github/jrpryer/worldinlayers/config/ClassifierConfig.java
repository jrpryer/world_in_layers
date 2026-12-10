package io.github.jrpryer.worldinlayers.config;

import io.github.jrpryer.worldinlayers.classify.GovernmentTypes;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.classify.StoryClassifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;

@Configuration(proxyBeanMethods = false)
class ClassifierConfig {

	@Bean
	ReferenceLists referenceLists(ResourceLoader resourceLoader) {
		return ClasspathReferenceLists.load(resourceLoader);
	}

	@Bean
	GovernmentTypes governmentTypes(ResourceLoader resourceLoader) {
		return ClasspathReferenceLists.loadGovernmentTypes(resourceLoader);
	}

	@Bean
	StoryClassifier storyClassifier(ReferenceLists referenceLists) {
		return StoryClassifier.from(referenceLists);
	}
}
