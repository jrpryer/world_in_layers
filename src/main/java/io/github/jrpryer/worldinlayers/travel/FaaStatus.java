package io.github.jrpryer.worldinlayers.travel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import io.github.jrpryer.worldinlayers.support.HttpFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Delays, ground stops and closures at US airports, from the FAA's National Airspace System status feed
 * (nasstatus.faa.gov, public). One request covers every airport, and the answer is kept for 5 minutes.
 * The feed names airports by their FAA code, which is the IATA code for airports with airline service.
 */
@Service
public class FaaStatus {

	private static final Logger log = LoggerFactory.getLogger(FaaStatus.class);
	private static final URI FEED = URI.create("https://nasstatus.faa.gov/api/airport-status-information");
	private static final Duration KEEP = Duration.ofMinutes(5);
	public static final String SOURCE = "FAA National Airspace System status (nasstatus.faa.gov)";

	/**
	 * @param available false when the feed couldn't be read (so "no delays" isn't claimed)
	 * @param notices   plain-language lines, e.g. "Departure delays 31–45 minutes and increasing (traffic volume)"
	 */
	public record Status(boolean available, List<String> notices, String updated) {
	}

	private final HttpFetcher fetcher;
	private final boolean offline;
	private final Clock clock;
	private volatile Map<String, List<String>> byAirport = Map.of();
	private volatile String updated;
	private volatile Instant until = Instant.MIN;
	private volatile boolean available;

	/** @param offline never contact the FAA ({@code aviation.offline=true}, as the tests do) */
	@Autowired
	public FaaStatus(@Value("${aviation.offline:false}") boolean offline) {
		this(HttpFetcher.standard(Duration.ofSeconds(15)), offline, Clock.systemUTC());
	}

	FaaStatus(HttpFetcher fetcher, boolean offline, Clock clock) {
		this.fetcher = fetcher;
		this.offline = offline;
		this.clock = clock;
	}

	/** The status of a US airport by its FAA/IATA code ("JFK"). */
	public synchronized Status of(String code) {
		Instant now = clock.instant();
		if (!offline && until.isBefore(now)) {
			try {
				Document doc = parse(fetcher.get(FEED));
				byAirport = notices(doc);
				updated = text(doc.getDocumentElement(), "Update_Time");
				available = true;
			}
			catch (Exception e) {
				log.info("FAA airport status unavailable: {}", e.getMessage());
				available = false;
			}
			until = now.plus(KEEP);
		}
		return new Status(available, byAirport.getOrDefault(code, List.of()), updated);
	}

	static Document parse(byte[] xml) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		factory.setExpandEntityReferences(false);
		return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
	}

	/** Every notice in the feed, by airport code. Partial closures (e.g. "closed to private planes") are left out. */
	static Map<String, List<String>> notices(Document doc) {
		Map<String, List<String>> out = new HashMap<>();
		NodeList arpts = doc.getElementsByTagName("ARPT");
		for (int i = 0; i < arpts.getLength(); i++) {
			Element item = (Element) arpts.item(i).getParentNode();
			String code = arpts.item(i).getTextContent().strip();
			String line = describe(item);
			if (line != null) {
				out.computeIfAbsent(code, k -> new ArrayList<>()).add(line);
			}
		}
		return out;
	}

	static String describe(Element item) {
		String reason = reason(text(item, "Reason"));
		return switch (item.getTagName()) {
			case "Ground_Delay" -> "Ground delay programme: flights held at their origin, average " + text(item, "Avg")
					+ ", up to " + text(item, "Max") + reason;
			case "Program" -> "Ground stop: departures to here held" + (text(item, "End_Time") == null ? "" : " until " + text(item, "End_Time")) + reason;
			case "Delay" -> {
				Element ad = child(item, "Arrival_Departure");
				if (ad == null) {
					yield "Delays" + reason;
				}
				String trend = text(ad, "Trend");
				yield ad.getAttribute("Type") + " delays " + text(ad, "Min") + " to " + text(ad, "Max")
						+ (trend == null ? "" : " and " + trend.toLowerCase()) + reason;
			}
			case "Airport" -> {
				String raw = text(item, "Reason");
				if (raw != null && raw.contains("CLSD TO")) {
					yield null; // closed only to some traffic, such as private planes
				}
				yield "Closed" + (text(item, "Start") == null ? "" : " from " + text(item, "Start").replaceAll("\\.$", ""))
						+ (text(item, "Reopen") == null ? "" : ", reopening " + text(item, "Reopen").replaceAll("\\.$", ""));
			}
			default -> "Notice" + reason;
		};
	}

	/** "VOL:Compacted Demand" -> " (traffic volume: compacted demand)", "WX:Low Ceilings" -> " (weather: low ceilings)" */
	static String reason(String reason) {
		if (reason == null || reason.isBlank()) {
			return "";
		}
		String r = reason.strip();
		Map<String, String> words = Map.of("VOL", "traffic volume", "WX", "weather", "RWY", "runway", "EQ", "equipment",
				"TM Initiatives", "traffic management", "OTHER", "other");
		int colon = r.indexOf(':');
		if (colon > 0 && words.containsKey(r.substring(0, colon))) {
			String rest = r.substring(colon + 1).strip();
			return " (" + words.get(r.substring(0, colon)) + (rest.isEmpty() ? "" : ": " + rest.toLowerCase()) + ")";
		}
		return " (" + r.toLowerCase() + ")";
	}

	private static Element child(Element parent, String name) {
		for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element e && e.getTagName().equals(name)) {
				return e;
			}
		}
		return null;
	}

	private static String text(Element parent, String name) {
		Element e = child(parent, name);
		return e == null || e.getTextContent().isBlank() ? null : e.getTextContent().strip();
	}
}
