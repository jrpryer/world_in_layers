package io.github.jrpryer.worldinlayers.layers.news;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import io.github.jrpryer.worldinlayers.classify.Country;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Legend;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.Feed;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerKind;
import io.github.jrpryer.worldinlayers.layers.LayerOption;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.news.StoryRepository;
import io.github.jrpryer.worldinlayers.news.StoryRepository.CountryStory;
import io.github.jrpryer.worldinlayers.news.StoryRepository.Measure;
import io.github.jrpryer.worldinlayers.news.StoryRepository.Position;
import io.github.jrpryer.worldinlayers.news.StoryRepository.StoryRow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * How much high-impact news each country has had: the last 72 hours by default, or any of the last
 * 12 months on the timeline. Counts use each story's effective tier, so manual QA overrides count.
 * The layer panel names the country with the most and lists every story counted, newest first ({@link #feed});
 * the country panel lists one country's stories. Both link to the articles.
 */
@Component
public class NewsImpactLayer implements DataLayer {

	static final Duration RECENT = Duration.ofHours(72);
	static final int PANEL_STORIES = 10;
	static final String SOURCE = "RSS feeds from international outlets and the GDELT Project";

	private static final LayerDescriptor DESCRIPTOR = new LayerDescriptor("news-impact", "News impact",
			"How many news stories each country has had: Global-impact stories (decision D1), crises & disasters, "
					+ "or all stories. The last 72 hours by default; past months on the timeline. Click a country, or a story in "
					+ "the list, for that country's headlines.",
			"News", LayerKind.REGION_SHADING, TimeSupport.RECENT_MONTHS, SOURCE,
			List.of(new LayerOption("measure", "Show", "global", List.of(
					new LayerOption.Choice("global", "Global-impact stories"),
					new LayerOption.Choice("crisis", "Crises & disasters"),
					new LayerOption.Choice("all", "All stories")))));

	private final StoryRepository stories;
	private final Map<String, String> countryNames = new LinkedHashMap<>();
	private final Clock clock;

	@Autowired
	public NewsImpactLayer(StoryRepository stories, ReferenceLists lists) {
		this(stories, lists, Clock.systemUTC());
	}

	NewsImpactLayer(StoryRepository stories, ReferenceLists lists, Clock clock) {
		this.stories = stories;
		this.clock = clock;
		for (Country c : lists.countries()) {
			countryNames.put(c.iso(), c.name());
		}
	}

	@Override
	public LayerDescriptor descriptor() {
		return DESCRIPTOR;
	}

	/** The time window a query covers, and how to describe it. */
	record Window(Instant from, Instant to, String description) {
	}

	Window window(LayerQuery query) {
		Instant now = clock.instant();
		if (query.month() != null) {
			YearMonth m = query.month();
			Instant from = m.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
			Instant to = m.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
			return new Window(from, to.isAfter(now) ? now : to,
					"in " + m.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + m.getYear());
		}
		return new Window(now.minus(RECENT), now, "in the last 72 hours");
	}

	static Measure measure(LayerQuery query) {
		return Measure.valueOf(query.option("measure").toUpperCase(Locale.ROOT));
	}

	static String noun(Measure measure, int n) {
		String s = switch (measure) {
			case GLOBAL -> "Global-impact stor";
			case CRISIS -> "crisis stor";
			case ALL -> "stor";
		};
		return s + (n == 1 ? "y" : "ies");
	}

	@Override
	public FeatureCollection features(LayerQuery query) {
		Window window = window(query);
		Measure measure = measure(query);
		Map<String, Integer> counts = stories.countsByCountry(window.from(), window.to(), measure);

		List<Feature> features = new ArrayList<>();
		int max = 1;
		for (Map.Entry<String, Integer> e : counts.entrySet()) {
			int n = e.getValue();
			max = Math.max(max, n);
			features.add(Feature.region(e.getKey(), Map.of(
					"value", n,
					"label", n + " " + noun(measure, n) + " " + window.description())));
		}
		String title = capitalized(noun(measure, 2)) + " " + window.description();
		// one line for the country with the most, then (under the Show drop-down) every story, newest first
		int total = 0;
		Map.Entry<String, Integer> most = null;
		for (Map.Entry<String, Integer> e : counts.entrySet()) {
			if (!query.isHidden(e.getKey())) {
				total += e.getValue();
				most = most == null ? e : most;
			}
		}
		Summary summary = most == null
				? new Summary("No stories collected " + window.description() + " yet", List.of())
				: new Summary(null, List.of(),
						new Row("Most coverage " + window.description() + ":",
								countryNames.getOrDefault(most.getKey(), most.getKey()) + " (" + thousands(most.getValue()) + ")", null, most.getKey()),
						thousands(total) + " " + noun(measure, total) + ", newest first");
		// counts are heavily skewed (a few countries dominate), so the colour scale is logarithmic
		return FeatureCollection.of(features, Legend.log(title, "", 0, max), summary);
	}

	@Override
	public Optional<CountrySection> countrySection(String iso, LayerQuery query) {
		Window window = window(query);
		// with a state, region or city picked, only the stories that mention it
		List<String> focus = query.focus();
		List<StoryRow> rows = stories.recentForCountry(iso, window.from(), window.to(), PANEL_STORIES, focus);
		Instant now = clock.instant();
		String about = focus.isEmpty() ? "" : " mentioning " + focus.getFirst();
		List<Row> lines = rows.isEmpty()
				? List.of(new Row((focus.isEmpty() ? "No stories collected " : "No stories" + about + " ") + window.description(), ""))
				: rows.stream().map(s -> new Row(s.title(), describe(s, now, query.isPresent()), s.url())).toList();
		return Optional.of(new CountrySection(DESCRIPTOR.id(), "News" + about + " " + window.description(), lines, SOURCE));
	}

	/**
	 * Every story the map counts, newest first, whatever its country; clicking one selects its country. Pages are
	 * keyed by the last story's time and id ("{microseconds since 1970}-{id}"), so stories collected while the
	 * list is open don't shift it.
	 */
	@Override
	public Optional<Feed> feed(LayerQuery query, String after, int limit) {
		Window window = window(query);
		List<CountryStory> page = stories.newest(window.from(), window.to(), measure(query), position(after), query.hidden(), limit + 1);
		Instant now = clock.instant();
		List<Feed.Item> items = page.stream().limit(limit)
				.map(s -> new Feed.Item(s.story().title(), s.story().url(), describe(s.story(), now, query.isPresent()),
						s.country(), countryNames.getOrDefault(s.country(), s.country())))
				.toList();
		StoryRow last = page.size() > limit ? page.get(limit - 1).story() : null;
		return Optional.of(new Feed(items, last == null ? null : ChronoUnit.MICROS.between(Instant.EPOCH, last.publishedAt()) + "-" + last.id()));
	}

	static Position position(String after) {
		if (after == null || after.isBlank()) {
			return null;
		}
		String[] parts = after.split("-", 2);
		try {
			return new Position(Instant.EPOCH.plus(Long.parseLong(parts[0]), ChronoUnit.MICROS), Long.parseLong(parts[1]));
		}
		catch (RuntimeException e) {
			throw new IllegalArgumentException("Not a place in the list: '" + after + "'");
		}
	}

	private static String thousands(int n) {
		return String.format(Locale.ENGLISH, "%,d", n);
	}

	private static String capitalized(String s) {
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	static String describe(StoryRow s, Instant now, boolean relative) {
		StringBuilder text = new StringBuilder();
		if (s.sourceName() != null) {
			text.append(s.sourceName()).append(" · ");
		}
		text.append(relative ? ago(s.publishedAt(), now)
				: DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).format(s.publishedAt().atZone(ZoneOffset.UTC)));
		text.append(" · ").append("GLOBAL".equals(s.tier()) ? "Global" : "Regional");
		if (s.crisis()) {
			text.append(" · crisis");
		}
		return text.toString();
	}

	static String ago(Instant then, Instant now) {
		long minutes = Math.max(0, Duration.between(then, now).toMinutes());
		if (minutes < 60) {
			return minutes + " min ago";
		}
		if (minutes < 48 * 60) {
			return (minutes / 60) + " h ago";
		}
		return (minutes / (24 * 60)) + " days ago";
	}
}
