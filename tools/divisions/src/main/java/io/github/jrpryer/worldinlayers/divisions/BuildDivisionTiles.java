package io.github.jrpryer.worldinlayers.divisions;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.Planetiler;
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SourceFeature;

/**
 * Cuts the fetched countries and regions (see {@link FetchDivisions}) into the globe's vector tiles with Planetiler:
 * one PMTiles archive, {@code divisions.pmtiles} in the work folder, which the app serves from disk. Every zoom gets
 * the same shapes at the detail it needs, so fills, clicks, outlines and borders always line up with each other and
 * with the OpenStreetMap close-up map.
 *
 * <p>Layers:
 * <ul>
 * <li>{@code countries}: countries and dependencies, clipped to land. {@code id} (Overture division id),
 * {@code code} (the app's country: see {@link AppCountries}; absent where the app has none), {@code country}
 * (Overture's ISO 3166-1 alpha-2), {@code name}, {@code wikidata}, {@code subtype};</li>
 * <li>{@code regions}: first-level regions (states, provinces...), clipped to land. {@code id}, {@code code} (ISO
 * 3166-2, or the id where there's none: the key the app selects regions by), {@code iso} (the app's country),
 * {@code name}, {@code kind} ("state", "province"...), {@code wikidata};</li>
 * <li>{@code country_lines}, {@code region_lines}: land borders only (no coastlines; the coast is where the land
 * fill meets the sea). {@code disputed} = 1 where the border is disputed.</li>
 * </ul>
 *
 * Planetiler arguments can be passed through ({@code --maxzoom=13}...); defaults below. Tiles are stored
 * uncompressed: the app compresses its responses.
 */
public final class BuildDivisionTiles implements Profile {

	/** What divisions.json adds to an area: its Wikidata id, English name and local kind ("state", "province"...). */
	record Info(String wikidata, String nameEn, String kind) {
	}

	private final Map<String, Info> info;
	private final AppCountries countries;

	BuildDivisionTiles(Map<String, Info> info, AppCountries countries) {
		this.info = info;
		this.countries = countries;
	}

	/** The app's country data, from the repository (the work folder sits in tools/divisions). */
	static Path appCountriesFile() {
		return Path.of(System.getProperty("countries", "src/main/resources/static/data/countries-50m.json")).toAbsolutePath();
	}

	public static void main(String[] args) throws Exception {
		Path work = Path.of(System.getProperty("out", "tools/divisions/work")).toAbsolutePath();
		Arguments arguments = Arguments.fromArgs(args).orElse(Arguments.of(
				// the map enlarges zoom-11 tiles beyond that: borders and coasts within ~5 m, and about half the size
				// of a zoom-12 build (109 MB against 188 MB for the Americas)
				"maxzoom", "11",
				"tile_compression", "none",
				"tmpdir", work.resolve("tmp").toString()));
		Planetiler.create(arguments)
			.setProfile(new BuildDivisionTiles(readInfo(work.resolve("divisions.json")), new AppCountries(appCountriesFile())))
			.addParquetSource("areas", List.of(work.resolve("areas.parquet")))
			.addParquetSource("boundaries", List.of(work.resolve("boundaries.parquet")))
			.overwriteOutput(work.resolve("divisions.pmtiles"))
			.run();
	}

	static Map<String, Info> readInfo(Path file) throws IOException {
		ObjectMapper json = new ObjectMapper();
		Map<String, Info> byId = new HashMap<>();
		try (var lines = Files.lines(file)) {
			lines.forEach(line -> {
				try {
					JsonNode d = json.readTree(line);
					byId.put(d.path("id").asText(), new Info(text(d.path("wikidata")), text(d.path("name_en")),
							text(d.path("local_type").path("en"))));
				}
				catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			});
		}
		return byId;
	}

	private static String text(JsonNode node) {
		return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
	}

	/**
	 * Overture lists a claim as a country area although it is almost all sea: "Extent of Japanese claim at Liancourt
	 * Rocks" is a 1,600 km² disc (the 12-nautical-mile waters round rocks of about 0.2 km²). Drawn as land, it showed
	 * as a round island in the Sea of Japan, so areas named like it are left out. (The close-up map still draws the
	 * rocks, from OpenStreetMap's coastline.)
	 */
	static boolean isSeaClaim(String name) {
		return name != null && name.startsWith("Extent of ");
	}

	@Override
	public void processFeature(SourceFeature source, FeatureCollector features) {
		String subtype = source.getString("subtype");
		boolean region = "region".equals(subtype);
		if ("areas".equals(source.getSource()) && source.canBePolygon() && !isSeaClaim(source.getString("name"))) {
			String id = source.getString("division_id");
			Info about = info.getOrDefault(id, new Info(null, null, null));
			String app = countries.codeFor(source.getString("country"), () -> {
				try {
					return source.latLonGeometry();
				}
				catch (GeometryException e) {
					return null;
				}
			});
			FeatureCollector.Feature area = features.polygon(region ? "regions" : "countries")
				// regions from zoom 1: at zoom 0 the whole world is one 512-pixel tile and they'd be specks
				.setMinZoom(region ? 1 : 0)
				.setAttr("id", id)
				.setAttr("name", about.nameEn() != null ? about.nameEn() : source.getString("name"))
				.setAttr("wikidata", about.wikidata())
				// keep small islands longer than the default (1 px), and simplify a little more at world scale
				.setMinPixelSize(0.5)
				.setPixelToleranceBelowZoom(3, 0.3);
			if (region) {
				String code = source.getString("region");
				area.setAttr("code", code != null ? code : id).setAttr("iso", app).setAttr("kind", about.kind());
			}
			else {
				area.setAttr("code", app).setAttr("country", source.getString("country")).setAttr("subtype", subtype);
			}
		}
		else if ("boundaries".equals(source.getSource()) && source.canBeLine()) {
			features.line(region ? "region_lines" : "country_lines")
				.setMinZoom(region ? 1 : 0)
				.setAttr("disputed", Boolean.TRUE.equals(source.getTag("is_disputed")) ? 1 : null)
				.setMinPixelSize(0)
				.setPixelToleranceBelowZoom(3, 0.3);
		}
	}

	@Override
	public String name() {
		return "World in Layers divisions";
	}

	@Override
	public String description() {
		return "Countries and first-level regions from Overture Maps (clipped to land), with their land borders";
	}

	@Override
	public String attribution() {
		return "<a href=\"https://www.openstreetmap.org/copyright\">© OpenStreetMap contributors</a>, "
				+ "<a href=\"https://overturemaps.org\">Overture Maps Foundation</a>";
	}
}
