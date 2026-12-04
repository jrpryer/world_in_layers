package io.github.jrpryer.worldinlayers.visibility;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.layers.CountrySection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Feature;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection.Summary;
import io.github.jrpryer.worldinlayers.layers.Row;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the admin has hidden from the public map (table {@code hidden_item}, db/migration/V3).
 *
 * <p>The public app only reads this, through the API controllers, which drop hidden layers, features,
 * summary rows, country-panel rows and leaders before anything leaves the server. Hidden news stories are
 * a flag on the story itself (see StoryRepository). Only the admin app (profile "admin") writes here.
 *
 * <p>The list is cached and re-read every {@value #REFRESH_SECONDS} seconds, so a change made in the admin
 * app (a separate process) shows on the public map within that time.
 */
@Component
public class Visibility {

	/** Item id meaning "the whole layer". */
	public static final String WHOLE_LAYER = "*";
	/** Pseudo-layer for leaders in the country panel; item ids are Wikidata ids. */
	public static final String LEADERS = "leaders";
	static final int REFRESH_SECONDS = 30;

	public record HiddenItem(String layerId, String itemId, String label, String note, String hiddenBy, Instant hiddenAt) {
	}

	private final JdbcClient jdbc;
	private final Clock clock;
	private volatile Map<String, Set<String>> hiddenByLayer = Map.of();
	private volatile Instant loadedAt = Instant.EPOCH;

	@Autowired
	public Visibility(JdbcClient jdbc) {
		this(jdbc, Clock.systemUTC());
	}

	Visibility(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ reading (public and admin)

	public boolean isLayerHidden(String layerId) {
		return hiddenIn(layerId).contains(WHOLE_LAYER);
	}

	public boolean isHidden(String layerId, String itemId) {
		return itemId != null && hiddenIn(layerId).contains(itemId);
	}

	/** Every id hidden in one layer ({@value #WHOLE_LAYER} if the whole layer is hidden). */
	public Set<String> hiddenIn(String layerId) {
		refreshIfStale();
		return hiddenByLayer.getOrDefault(layerId, Set.of());
	}

	/** Drops hidden features (by id or {@code region}) and hidden summary rows (by row id). */
	public FeatureCollection filter(String layerId, FeatureCollection data) {
		Set<String> hidden = hiddenIn(layerId);
		if (hidden.isEmpty()) {
			return data;
		}
		List<Feature> features = data.features().stream()
				.filter(f -> !hidden.contains(f.id()) && !hidden.contains(String.valueOf(f.properties().get("region"))))
				.toList();
		Summary s = data.summary();
		Summary summary = s == null ? null : new Summary(s.title(), visibleRows(s.rows(), hidden), s.lead(), s.feed());
		return FeatureCollection.of(features, data.legend(), summary);
	}

	/** Drops hidden rows (by row id) from a country-panel section. */
	public CountrySection filter(CountrySection section) {
		Set<String> hidden = hiddenIn(section.layerId());
		return hidden.isEmpty() ? section
				: new CountrySection(section.layerId(), section.title(), visibleRows(section.rows(), hidden), section.source(), section.more());
	}

	private static List<Row> visibleRows(List<Row> rows, Set<String> hidden) {
		return rows.stream().filter(r -> r.id() == null || !hidden.contains(r.id())).toList();
	}

	private void refreshIfStale() {
		if (loadedAt.plusSeconds(REFRESH_SECONDS).isAfter(clock.instant())) {
			return;
		}
		synchronized (this) {
			if (loadedAt.plusSeconds(REFRESH_SECONDS).isAfter(clock.instant())) {
				return;
			}
			Map<String, Set<String>> fresh = new HashMap<>();
			jdbc.sql("SELECT layer_id, item_id FROM hidden_item")
					.query((rs, i) -> fresh.computeIfAbsent(rs.getString("layer_id"), k -> new HashSet<>()).add(rs.getString("item_id")))
					.list();
			fresh.replaceAll((layer, ids) -> Set.copyOf(ids));
			hiddenByLayer = Map.copyOf(fresh);
			loadedAt = clock.instant();
		}
	}

	// ------------------------------------------------------------------ writing (admin app only)

	public List<HiddenItem> all() {
		return jdbc.sql("SELECT layer_id, item_id, label, note, hidden_by, hidden_at FROM hidden_item ORDER BY hidden_at DESC")
				.query((rs, i) -> new HiddenItem(rs.getString("layer_id"), rs.getString("item_id"), rs.getString("label"),
						rs.getString("note"), rs.getString("hidden_by"), rs.getObject("hidden_at", OffsetDateTime.class).toInstant()))
				.list();
	}

	public void hide(String layerId, String itemId, String label, String note, String hiddenBy) {
		jdbc.sql("""
				INSERT INTO hidden_item (layer_id, item_id, label, note, hidden_by)
				VALUES (:layer, :item, :label, :note, :by)
				ON CONFLICT (layer_id, item_id) DO UPDATE
				    SET label = EXCLUDED.label, note = EXCLUDED.note, hidden_by = EXCLUDED.hidden_by, hidden_at = now()
				""")
				.param("layer", layerId).param("item", itemId).param("label", label).param("note", note).param("by", hiddenBy)
				.update();
		invalidate();
	}

	public void unhide(String layerId, String itemId) {
		jdbc.sql("DELETE FROM hidden_item WHERE layer_id = :layer AND item_id = :item")
				.param("layer", layerId).param("item", itemId).update();
		invalidate();
	}

	/** Re-read on next use (the admin app calls this after every change). */
	public void invalidate() {
		loadedAt = Instant.EPOCH;
	}

	Duration refreshInterval() {
		return Duration.ofSeconds(REFRESH_SECONDS);
	}
}
