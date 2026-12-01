package io.github.jrpryer.worldinlayers.layers.hazards;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.layers.FeatureCollection;
import io.github.jrpryer.worldinlayers.layers.LayerQuery;
import io.github.jrpryer.worldinlayers.layers.LayerUnavailableException;
import io.github.jrpryer.worldinlayers.layers.TimeSupport;
import io.github.jrpryer.worldinlayers.layers.hazards.StormsLayer.Storm;
import io.github.jrpryer.worldinlayers.layers.hazards.VolcanoesLayer.Eruption;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HazardLayersTest {

	private static final Clock NOW = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC);

	private static LayerQuery year(int y) {
		return new LayerQuery(null, Year.of(y), Map.of());
	}

	// ---------------------------------------------------------------- the shared time window

	@Test
	void aYearAMonthOrTheLast12Months() {
		LocalDate today = LocalDate.of(2026, 11, 30);
		assertThat(Period.of(year(1991), today)).isEqualTo(new Period(LocalDate.of(1991, 1, 1), LocalDate.of(1991, 12, 31), "in 1991"));
		assertThat(Period.of(new LayerQuery(YearMonth.of(2026, 3), null, Map.of()), today).description()).isEqualTo("in March 2026");
		Period now = Period.of(LayerQuery.present(), today);
		assertThat(now.from()).isEqualTo(LocalDate.of(2025, 12, 1));
		assertThat(now.to()).isEqualTo(today);
		assertThat(now.description()).isEqualTo("in the last 12 months");
	}

	// ---------------------------------------------------------------- volcanoes

	private final VolcanoesLayer volcanoes = new VolcanoesLayer(List.of(
			new Eruption(273083, "Pinatubo", "Philippines", List.of("PH"), 120.35, 15.13, 6, LocalDate.of(1991, 4, 2), LocalDate.of(1991, 9, 2), false),
			new Eruption(211060, "Etna", "Italy", List.of("IT"), 15.0, 37.75, 2, LocalDate.of(1990, 1, 1), LocalDate.of(1993, 3, 31), false),
			new Eruption(273030, "Mayon", "Philippines", List.of("PH"), 123.69, 13.26, null, LocalDate.of(2026, 1, 6), LocalDate.of(2026, 11, 1), true)),
			NOW);

	@Test
	void volcanoesFollowTheWholeTimelineAsPoints() {
		assertThat(volcanoes.descriptor().time()).isEqualTo(TimeSupport.FULL_TIMELINE);
		assertThat(volcanoes.descriptor().group()).isEqualTo("Hazards");
	}

	@Test
	void eruptionsGoingOnDuringTheYearAreShownSizedByExplosivity() {
		FeatureCollection fc = volcanoes.features(year(1991));
		assertThat(fc.features()).extracting(f -> f.properties().get("label"))
				.containsExactlyInAnyOrder("Pinatubo · Apr–Sep 1991 · VEI 6", "Etna · Jan 1990 – Mar 1993 · VEI 2");
		assertThat(fc.features()).allSatisfy(f -> assertThat(f.geometry().type()).isEqualTo("Point"));
		assertThat(fc.summary().title()).isEqualTo("2 eruptions in 1991; the most explosive:");
		assertThat(fc.summary().rows().getFirst().label()).isEqualTo("Pinatubo (Philippines)");
		assertThat(volcanoes.features(year(1995)).features()).isEmpty();
	}

	@Test
	void aContinuingEruptionCountsAsGoingOnToday() {
		assertThat(volcanoes.features(LayerQuery.present()).features()).singleElement()
				.satisfies(f -> assertThat(f.properties()).containsEntry("label", "Mayon · erupting since Jan 2026 · VEI unknown")
						.containsEntry("url", "https://volcano.si.edu/volcano.cfm?vn=273030"));
	}

	@Test
	void theCountryCardListsThatCountrysEruptions() {
		assertThat(volcanoes.countrySection("PH", year(1991))).hasValueSatisfying(s -> {
			assertThat(s.title()).isEqualTo("Volcanic eruptions in 1991");
			assertThat(s.rows()).extracting(r -> r.label()).containsExactly("Pinatubo");
		});
		assertThat(volcanoes.countrySection("FR", year(1991))).isEmpty();
	}

	@Test
	void theBundledEruptionsIncludePinatubo() {
		List<Eruption> all = VolcanoesLayer.load();
		assertThat(all).hasSizeGreaterThan(3000);
		assertThat(all).anySatisfy(e -> {
			assertThat(e.name()).isEqualTo("Pinatubo");
			assertThat(e.start().getYear()).isEqualTo(1991);
			assertThat(e.vei()).isEqualTo(6);
		});
	}

	// ---------------------------------------------------------------- storms

	/** Two six-hourly fixes of one storm crossing the 180th meridian, plus a three-hourly fix that's skipped. */
	private static final String IBTRACS = String.join("\n",
			"SID,SEASON,NUMBER,BASIN,SUBBASIN,NAME,ISO_TIME,NATURE,LAT,LON,WMO_WIND,WMO_PRES,WMO_AGENCY,TRACK_TYPE,USA_WIND,USA_SSHS",
			" ,Year, , , , , , ,degrees_north,degrees_east,kts,mb, , ,kts,1",
			"2026300N10175,2026,1,WP,MM,TESTER,2026-10-27 00:00:00,TS,10.0,179.0,,,,main,60,0",
			"2026300N10175,2026,1,WP,MM,TESTER,2026-10-27 03:00:00,TS,10.2,179.5,,,,main,65,1",
			"2026300N10175,2026,1,WP,MM,TESTER,2026-10-27 06:00:00,TS,10.5,-179.0,,,,main,90,2",
			"2026300N10175,2026,1,WP,MM,TESTER,2026-10-27 12:00:00,TS,11.0,-178.0,,,,PROVISIONAL,80,1",
			"2026300N10175,2026,1,WP,MM,TESTER,2026-10-27 18:00:00,TS,12.0,-177.0,,,,US-PROVISIONAL_spur,150,5");

	@Test
	void theNewestStormsAreReadFromIbtracs() {
		Map<String, Storm> storms = StormsLayer.parseCsv(IBTRACS);
		assertThat(storms).containsOnlyKeys("2026300N10175");
		Storm s = storms.get("2026300N10175");
		assertThat(s.track()).hasSize(3); // the 03:00 fix isn't six-hourly
		assertThat(s.wind()).isEqualTo(90);
		assertThat(s.category()).isEqualTo(2);
		assertThat(s.start()).isEqualTo(LocalDateTime.of(2026, 10, 27, 0, 0));
		assertThat(StormsLayer.title(s)).isEqualTo("Typhoon Tester (2026)");
		assertThat(StormsLayer.strength(s)).isEqualTo("Category 2 · 90 kt peak wind");
	}

	@Test
	void aTrackIsBrokenWhereItCrossesThe180thMeridian() {
		Storm s = StormsLayer.parseCsv(IBTRACS).get("2026300N10175");
		assertThat(StormsLayer.split(s.track())).hasSize(1); // the first piece has one point only, so it's dropped
		assertThat(StormsLayer.split(List.of(new double[] { 170, 10 }, new double[] { 179, 11 }, new double[] { -179, 12 }, new double[] { -170, 13 })))
				.hasSize(2);
	}

	@Test
	void stormsAreShownForTheirYearAndTheNewestComeFromTheFetchedFile() {
		List<URI> asked = new ArrayList<>();
		StormsLayer layer = new StormsLayer(Map.of(), uri -> {
			asked.add(uri);
			return IBTRACS.getBytes(StandardCharsets.UTF_8);
		}, NOW, false);
		FeatureCollection now = layer.features(LayerQuery.present());
		assertThat(now.features()).singleElement().satisfies(f -> {
			assertThat(f.geometry().type()).isEqualTo("MultiLineString");
			assertThat(f.properties().get("label")).isEqualTo("Typhoon Tester (2026) · Category 2 · 90 kt peak wind · 27 Oct 2026");
		});
		assertThat(layer.features(year(2005)).features()).isEmpty();
		layer.features(LayerQuery.present());
		assertThat(asked).hasSize(1); // fetched once, then kept for 12 hours
	}

	@Test
	void theBundledStormsIncludeKatrina() {
		Map<String, Storm> all = StormsLayer.load();
		assertThat(all).hasSizeGreaterThan(10_000);
		assertThat(all.values()).anySatisfy(s -> {
			assertThat(s.name()).isEqualTo("KATRINA");
			assertThat(s.season()).isEqualTo(2005);
			assertThat(s.category()).isEqualTo(5);
		});
	}

	@Test
	void offlineStormsComeOnlyFromTheBundledFile() {
		StormsLayer layer = new StormsLayer(Map.of(), uri -> {
			throw new AssertionError("must not fetch");
		}, NOW, true);
		assertThat(layer.features(LayerQuery.present()).features()).isEmpty();
	}

	// ---------------------------------------------------------------- fires

	private static final String FIRMS = String.join("\n",
			"latitude,longitude,brightness,scan,track,acq_date,acq_time,satellite,confidence,version,bright_t31,frp,daynight",
			"34.20,-118.30,330.1,1.0,1.0,2026-11-29,1830,T,80,6.1NRT,290.0,25.5,D",
			"34.40,-118.10,331.0,1.0,1.0,2026-11-30,0215,A,90,6.1NRT,291.0,30.0,N",
			"34.30,-118.20,320.0,1.0,1.0,2026-11-30,0100,A,20,6.1NRT,288.0,5.0,N",
			"-12.60,130.90,340.0,1.0,1.0,2026-11-28,0510,T,70,6.1NRT,300.0,50.0,D");

	@Test
	void fireDetectionsAreGroupedIntoSquares() {
		List<WildfiresLayer.Cell> cells = WildfiresLayer.group(FIRMS);
		assertThat(cells).hasSize(2);
		assertThat(cells).anySatisfy(c -> {
			assertThat(c.detections()).isEqualTo(2); // the 20%-confidence detection is left out
			assertThat(c.lat()).isEqualTo(34.3);
			assertThat(c.latest()).isEqualTo(Instant.parse("2026-11-30T02:15:00Z"));
		});
	}

	@Test
	void firesArePresentDayPointsFetchedAtMostEveryFewHours() throws IOException {
		List<URI> asked = new ArrayList<>();
		WildfiresLayer layer = new WildfiresLayer(uri -> {
			asked.add(uri);
			return FIRMS.getBytes(StandardCharsets.UTF_8);
		}, NOW, false);
		assertThat(layer.descriptor().time()).isEqualTo(TimeSupport.PRESENT_ONLY);
		FeatureCollection fc = layer.features(LayerQuery.present());
		assertThat(fc.features()).hasSize(2);
		assertThat(fc.features()).anySatisfy(f ->
				assertThat(f.properties().get("label")).isEqualTo("2 fire detections in the last 7 days near 34.3°N, 118.2°W"));
		assertThat(fc.summary().title()).isEqualTo("3 detections in the last 7 days; the busiest squares:");
		layer.features(LayerQuery.present());
		assertThat(asked).containsExactly(WildfiresLayer.WEEK);
	}

	@Test
	void offlineFiresAreUnavailableRatherThanEmpty() {
		WildfiresLayer layer = new WildfiresLayer(uri -> {
			throw new AssertionError("must not fetch");
		}, NOW, true);
		assertThatThrownBy(() -> layer.features(LayerQuery.present())).isInstanceOf(LayerUnavailableException.class);
	}
}
