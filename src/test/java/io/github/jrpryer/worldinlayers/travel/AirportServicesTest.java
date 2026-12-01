package io.github.jrpryer.worldinlayers.travel;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class AirportServicesTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	// ---------------------------------------------------------------- weather in plain words

	@Test
	void decodesAMetarIntoPlainWords() {
		var metar = JSON.readTree("""
				{"icaoId":"KJFK","reportTime":"2026-12-01T07:00:00.000Z","temp":6.7,"dewp":-3.3,"wdir":300,"wspd":13,"wgst":22,
				 "visib":"10+","altim":1020.1,"wxString":"-RA BR","rawOb":"METAR KJFK 010651Z 30013G22KT 10SM -RA BR BKN047 07/M03 A3012",
				 "clouds":[{"cover":"BKN","base":4700},{"cover":"OVC","base":9000}],"fltCat":"VFR"}""");
		AviationWeather.Weather w = AviationWeather.decode(metar, "TAF KJFK ...");
		assertThat(w.wind()).isEqualTo("From the northwest (300°) at 13 kt (24 km/h), gusting 22 kt");
		assertThat(w.visibility()).isEqualTo("10+ miles (16+ km)");
		assertThat(w.clouds()).isEqualTo("Broken cloud at 4,700 ft; overcast at 9,000 ft");
		assertThat(w.temperature()).isEqualTo("7 °C (44 °F), dew point −3 °C");
		assertThat(w.pressure()).isEqualTo("1020 hPa (30.12 inHg)");
		assertThat(w.conditions()).isEqualTo("Light rain, mist");
		assertThat(w.category()).isEqualTo("VFR");
		assertThat(w.summary()).startsWith("Good");
		assertThat(w.forecast()).isEqualTo("TAF KJFK ...");
	}

	@Test
	void calmVariableAndOddWeather() {
		var calm = JSON.readTree("{\"wdir\":0,\"wspd\":0}");
		assertThat(AviationWeather.wind(calm.path("wdir"), calm.path("wspd"), calm.path("wgst"))).isEqualTo("Calm");
		var variable = JSON.readTree("{\"wdir\":\"VRB\",\"wspd\":4}");
		assertThat(AviationWeather.wind(variable.path("wdir"), variable.path("wspd"), variable.path("wgst"))).isEqualTo("Variable at 4 kt (7 km/h)");
		assertThat(AviationWeather.conditions("+TSRA")).isEqualTo("Heavy thunderstorm with rain");
		assertThat(AviationWeather.conditions("VCSH")).isEqualTo("Showers nearby");
		assertThat(AviationWeather.conditions("FZFG")).isEqualTo("Freezing fog");
		assertThat(AviationWeather.visibility(JSON.readTree("0.5"))).isEqualTo("0.5 miles (0.8 km)");
	}

	@Test
	void weatherIsFetchedOnceAndKeptAWhile() {
		int[] calls = { 0 };
		HttpFetcher fetcher = uri -> {
			calls[0]++;
			return (uri.toString().contains("metar") ? "[{\"icaoId\":\"EGLL\",\"wspd\":5,\"wdir\":270}]" : "[]").getBytes(StandardCharsets.UTF_8);
		};
		AviationWeather weather = new AviationWeather(fetcher, false, Clock.systemUTC());
		assertThat(weather.at("EGLL")).map(AviationWeather.Weather::wind).contains("From the west (270°) at 5 kt (9 km/h)");
		weather.at("EGLL");
		assertThat(calls[0]).isEqualTo(2); // the METAR and the TAF, once
		assertThat(new AviationWeather(fetcher, true, Clock.systemUTC()).at("EGLL")).isEmpty();
		assertThat(weather.at("not a code")).isEmpty();
	}

	// ---------------------------------------------------------------- FAA status

	private static final String FEED = """
			<AIRPORT_STATUS_INFORMATION><Update_Time>Tue Dec 1 07:18:05 2026 GMT</Update_Time>
			<Delay_type><Name>General Arrival/Departure Delay Info</Name><Arrival_Departure_Delay_List>
			<Delay><ARPT>SAN</ARPT><Reason>VOL:Compacted Demand</Reason><Arrival_Departure Type="Departure"><Min>31 minutes</Min><Max>45 minutes</Max><Trend>Increasing</Trend></Arrival_Departure></Delay>
			</Arrival_Departure_Delay_List></Delay_type>
			<Delay_type><Name>Ground Stop Programs</Name><Ground_Stop_List><Program><ARPT>EWR</ARPT><Reason>WX:Thunderstorms</Reason><End_Time>8:30 pm EDT</End_Time></Program></Ground_Stop_List></Delay_type>
			<Delay_type><Name>Airport Closures</Name><Airport_Closure_List>
			<Airport><ARPT>PNS</ARPT><Reason>!PNS 11/086 PNS AD AP CLSD EXC HEL OPS</Reason><Start>Dec 01 at 06:00 UTC.</Start><Reopen>Dec 01 at 11:00 UTC.</Reopen></Airport>
			<Airport><ARPT>LAX</ARPT><Reason>!LAX 05/277 LAX AD AP CLSD TO NON SKED TRANSIENT GA ACFT</Reason><Start>May 27</Start><Reopen>May 28</Reopen></Airport>
			</Airport_Closure_List></Delay_type></AIRPORT_STATUS_INFORMATION>""";

	@Test
	void readsTheFaaFeedIntoPlainLines() throws Exception {
		Map<String, List<String>> notices = FaaStatus.notices(FaaStatus.parse(FEED.getBytes(StandardCharsets.UTF_8)));
		assertThat(notices.get("SAN")).containsExactly("Departure delays 31 minutes to 45 minutes and increasing (traffic volume: compacted demand)");
		assertThat(notices.get("EWR")).containsExactly("Ground stop: departures to here held until 8:30 pm EDT (weather: thunderstorms)");
		assertThat(notices.get("PNS")).containsExactly("Closed from Dec 01 at 06:00 UTC, reopening Dec 01 at 11:00 UTC");
		assertThat(notices).doesNotContainKey("LAX"); // closed only to private planes
	}

	@Test
	void anAirportWithNothingReportedHasNoNotices() {
		FaaStatus faa = new FaaStatus(uri -> FEED.getBytes(StandardCharsets.UTF_8), false, Clock.systemUTC());
		assertThat(faa.of("JFK").available()).isTrue();
		assertThat(faa.of("JFK").notices()).isEmpty();
		assertThat(faa.of("SAN").notices()).hasSize(1);
		assertThat(new FaaStatus(uri -> FEED.getBytes(StandardCharsets.UTF_8), true, Clock.systemUTC()).of("SAN").available()).isFalse();
	}
}
