package io.github.jrpryer.worldinlayers.admin;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.jrpryer.worldinlayers.classify.Leader;
import io.github.jrpryer.worldinlayers.classify.ReferenceLists;
import io.github.jrpryer.worldinlayers.layers.DataLayer;
import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerDescriptor;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerRegistry;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.Row;
import io.github.jrpryer.worldinlayers.news.StoryRepository;
import io.github.jrpryer.worldinlayers.news.StoryRepository.AdminStory;
import io.github.jrpryer.worldinlayers.news.StoryRepository.StoryFilter;
import io.github.jrpryer.worldinlayers.visibility.Visibility;
import io.github.jrpryer.worldinlayers.visibility.Visibility.HiddenItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;

/**
 * The QA tools' API. Exists only in admin mode (profile "admin"), which only listens on this computer;
 * in the public app every one of these URLs is a 404.
 */
@RestController
@Profile("admin")
class AdminController {

	record TierChange(String tier, String note) {
	}

	record HiddenChange(boolean hidden, String note) {
	}

	record HideRequest(@NotBlank String layerId, @NotBlank String itemId, String label, String note) {
	}

	record AdminLayer(LayerDescriptor layer, boolean hidden, int hiddenItems) {
	}

	record Item(String id, String label, String kind, boolean hidden) {
	}

	record LayerItems(String layerId, String error, List<Item> items, List<HiddenItem> hidden) {
	}

	record AdminLeader(String wikidata, String name, List<String> countries, List<String> roles, boolean hidden) {
	}

	private final StoryRepository stories;
	private final Visibility visibility;
	private final LayerRegistry registry;
	private final ReferenceLists lists;
	private final String adminName;

	AdminController(StoryRepository stories, Visibility visibility, LayerRegistry registry, ReferenceLists lists,
			@Value("${admin.name:admin}") String adminName) {
		this.stories = stories;
		this.visibility = visibility;
		this.registry = registry;
		this.lists = lists;
		this.adminName = adminName;
	}

	@GetMapping({ "/admin", "/admin/" })
	RedirectView home() {
		return new RedirectView("/admin/index.html");
	}

	// ------------------------------------------------------------------ stories

	@GetMapping("/admin/api/stories")
	List<AdminStory> stories(@RequestParam(required = false) String text, @RequestParam(required = false) String country,
			@RequestParam(required = false) String tier, @RequestParam(required = false) String status,
			@RequestParam(required = false) String origin, @RequestParam(required = false) Long before,
			@RequestParam(defaultValue = "50") int limit) {
		return stories.search(new StoryFilter(text, country, tier, status, origin, before, limit));
	}

	/** Promote ("GLOBAL"), demote ("REGIONAL"), or clear the override (tier null). */
	@PostMapping("/admin/api/stories/{id}/tier")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void setTier(@PathVariable long id, @RequestBody TierChange change) {
		String tier = change.tier() == null || change.tier().isBlank() ? null : change.tier().strip().toUpperCase(Locale.ROOT);
		if (tier != null && !Set.of("GLOBAL", "REGIONAL").contains(tier)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tier must be GLOBAL, REGIONAL or empty");
		}
		if (!stories.setOverride(id, tier, adminName, change.note())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No story " + id);
		}
	}

	@PostMapping("/admin/api/stories/{id}/hidden")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void setHidden(@PathVariable long id, @RequestBody HiddenChange change) {
		if (!stories.setHidden(id, change.hidden(), change.note())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No story " + id);
		}
	}

	// ------------------------------------------------------------------ layers and their items

	@GetMapping("/admin/api/layers")
	List<AdminLayer> layers() {
		return registry.descriptors().stream()
				.map(d -> new AdminLayer(d, visibility.isLayerHidden(d.id()),
						(int) visibility.hiddenIn(d.id()).stream().filter(i -> !i.equals(Visibility.WHOLE_LAYER)).count()))
				.toList();
	}

	/**
	 * Everything a layer currently shows (present day, or the options given), unfiltered, each marked with
	 * whether it is hidden; plus everything already hidden in the layer.
	 */
	@GetMapping("/admin/api/layers/{id}/items")
	LayerItems items(@PathVariable String id, @RequestParam(required = false) String at, @RequestParam Map<String, String> params) {
		DataLayer layer = registry.find(id)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No layer called '" + id + "'"));
		Set<String> hidden = visibility.hiddenIn(id);
		List<HiddenItem> hiddenItems = visibility.all().stream().filter(h -> h.layerId().equals(id)).toList();
		List<Item> items = new ArrayList<>();
		String error = null;
		try {
			LayerQuery query = LayerQuery.resolve(layer.descriptor(), at, params::get, YearMonth.now(ZoneOffset.UTC));
			FeatureCollection data = layer.features(query);
			for (FeatureCollection.Feature f : data.features()) {
				Object label = f.properties().get("label");
				items.add(new Item(f.id(), label == null ? f.id() : label.toString(), "feature", hidden.contains(f.id())));
			}
			if (data.summary() != null) {
				for (Row r : data.summary().rows()) {
					if (r.id() != null) {
						items.add(new Item(r.id(), r.label() + " (in “" + data.summary().title() + "”)", "summary row", hidden.contains(r.id())));
					}
				}
			}
		}
		catch (IllegalArgumentException | LayerUnavailableException e) {
			error = e.getMessage();
		}
		return new LayerItems(id, error, items, hiddenItems);
	}

	@GetMapping("/admin/api/hidden")
	List<HiddenItem> hidden() {
		return visibility.all();
	}

	/** Hide a whole layer (itemId "*"), a feature, a row id, or a leader (layerId "leaders"). */
	@PostMapping("/admin/api/hidden")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void hide(@Valid @RequestBody HideRequest request) {
		boolean knownLayer = registry.find(request.layerId()).isPresent() || Visibility.LEADERS.equals(request.layerId());
		if (!knownLayer) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No layer called '" + request.layerId() + "'");
		}
		visibility.hide(request.layerId(), request.itemId(), request.label(), request.note(), adminName);
	}

	@DeleteMapping("/admin/api/hidden")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void unhide(@RequestParam String layerId, @RequestParam String itemId) {
		visibility.unhide(layerId, itemId);
	}

	// ------------------------------------------------------------------ leaders

	@GetMapping("/admin/api/leaders")
	List<AdminLeader> leaders() {
		return lists.leaders().stream()
				.map((Leader l) -> new AdminLeader(l.wikidata(), l.name(), l.countries(), l.roles(),
						visibility.isHidden(Visibility.LEADERS, l.wikidata())))
				.toList();
	}
}
