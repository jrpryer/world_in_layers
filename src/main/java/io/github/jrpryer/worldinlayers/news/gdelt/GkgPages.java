package io.github.jrpryer.worldinlayers.news.gdelt;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

/**
 * What GDELT's Global Knowledge Graph file ({@code {stamp}.gkg.csv.zip}, published with each events file) says about
 * each article: the page's own title and, for most, when it was published. The events file has neither, so without
 * this the headline had to be rebuilt from the web address.
 *
 * <p>Titles are tidied: HTML character codes ({@code &#x2014;}) are decoded, and the site's own name is dropped when
 * the title starts or ends with it ("Storm closes roads | The Maitland Mercury" on maitlandmercury.com.au). A title
 * that is only the site's name, or one the site gives several different articles (a page's generic title, e.g.
 * "China Daily Website - Connecting China Connecting the World"), isn't a headline and is left out.
 */
final class GkgPages {

	/** One article's page, as the GKG file describes it. */
	record Page(String title, Instant published) {
	}

	// GKG 2.1 columns (0-based)
	static final int DOCUMENT_IDENTIFIER = 4;
	static final int EXTRAS_XML = 26;
	static final int COLUMNS = 27;

	/** An article's own time is believed when it is no more than this before GDELT saw it (and not after). */
	static final Duration MAX_AGE = Duration.ofHours(72);

	private static final Pattern TITLE = Pattern.compile("<PAGE_TITLE>(.*?)</PAGE_TITLE>");
	private static final Pattern PUBLISHED = Pattern.compile("<PAGE_PRECISEPUBTIMESTAMP>(\\d{14})</PAGE_PRECISEPUBTIMESTAMP>");
	/** What sites put between a headline and their name: "Headline | Site", "Headline - Site", "Site :: Headline"... */
	private static final Pattern SEPARATOR = Pattern.compile("\\s+(?:\\||-|–|—|::|•|·)\\s+");
	private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Cntrl}]+");
	/** Host name parts that say nothing about the site: "www", and the "co"/"com" of "co.uk", "com.au"... */
	private static final Set<String> NOT_THE_NAME = Set.of("www", "com", "co", "org", "net", "gov", "edu", "ac", "ne", "or");

	private GkgPages() {
	}

	/**
	 * Reads a GKG file and returns the pages of the articles in {@code wanted} that have a usable title.
	 *
	 * @param seen when the file was published (GDELT's time for its articles), to check each article's own time
	 */
	static Map<String, Page> read(BufferedReader lines, Set<String> wanted, Instant seen) throws IOException {
		record Raw(String url, String host, String title, Instant published) {
		}
		List<Raw> pages = new ArrayList<>();
		// how many different articles each site gives each title: more than one, and it's the site's, not a headline
		Map<String, Set<String>> urlsByTitle = new HashMap<>();
		String line;
		while ((line = lines.readLine()) != null) {
			String[] c = line.split("\t", -1);
			if (c.length < COLUMNS || !c[DOCUMENT_IDENTIFIER].startsWith("http")) {
				continue;
			}
			Matcher t = TITLE.matcher(c[EXTRAS_XML]);
			if (!t.find()) {
				continue;
			}
			String url = c[DOCUMENT_IDENTIFIER];
			String host = host(url);
			String title = clean(t.group(1), host);
			if (title.isEmpty()) {
				continue;
			}
			urlsByTitle.computeIfAbsent(host + '\n' + title, k -> new HashSet<>()).add(url);
			if (wanted.contains(url)) {
				Matcher p = PUBLISHED.matcher(c[EXTRAS_XML]);
				pages.add(new Raw(url, host, title, p.find() ? believable(p.group(1), seen) : null));
			}
		}
		Map<String, Page> found = new HashMap<>();
		for (Raw p : pages) {
			if (urlsByTitle.get(p.host() + '\n' + p.title()).size() == 1) {
				found.putIfAbsent(p.url(), new Page(p.title(), p.published()));
			}
		}
		return found;
	}

	/** A page title made readable, with the site's name taken off; empty when nothing but the site's name is left. */
	static String clean(String raw, String host) {
		String title = raw;
		// decoded twice at most: some sites encode their codes again ("&amp;#x2014;")
		for (int i = 0; i < 2 && title.indexOf('&') >= 0; i++) {
			title = HtmlUtils.htmlUnescape(title);
		}
		title = WHITESPACE.matcher(title).replaceAll(" ").strip();
		String site = siteLetters(host);
		if (site.isEmpty()) {
			return title;
		}
		List<String> parts = new ArrayList<>(List.of(SEPARATOR.split(title)));
		if (parts.size() == 1) {
			return namesSite(title, site) ? "" : title;
		}
		// the parts are only for finding the name: the rest of the title keeps its own separators
		Matcher separators = SEPARATOR.matcher(title);
		List<int[]> cuts = new ArrayList<>();
		while (separators.find()) {
			cuts.add(new int[] { separators.start(), separators.end() });
		}
		int from = 0;
		int to = title.length();
		if (namesSite(parts.getLast(), site)) {
			to = cuts.getLast()[0];
		}
		else if (namesSite(parts.getFirst(), site)) {
			from = cuts.getFirst()[1];
		}
		return title.substring(from, to).strip();
	}

	/**
	 * Whether a part of a title is the site's name: the name and the web address are the same letters
	 * ("Focus Taiwan", focustaiwan.tw), one holds the other ("BBC News", bbc.com), or the address is some of the
	 * name's words in order ("Camden Haven Courier", camdencourier.com.au).
	 */
	static boolean namesSite(String part, String site) {
		String name = letters(part);
		if (name.length() < 3) {
			return false;
		}
		if (site.contains(name) && name.length() >= 4 || name.contains(site) && site.length() >= 3) {
			return true;
		}
		int at = 0;
		int used = 0;
		for (String word : part.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
			if (!word.isEmpty() && site.startsWith(word, at)) {
				at += word.length();
				used++;
			}
		}
		return used >= 2 && at == site.length();
	}

	/** The letters and digits of a host name that name the site: "www.maitlandmercury.com.au" → "maitlandmercury". */
	static String siteLetters(String host) {
		if (host == null) {
			return "";
		}
		List<String> labels = new ArrayList<>(List.of(host.toLowerCase(Locale.ROOT).split("\\.")));
		if (labels.size() > 1) {
			labels.removeLast(); // the top-level domain
		}
		labels.removeIf(NOT_THE_NAME::contains);
		return letters(String.join("", labels));
	}

	private static String letters(String s) {
		return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
	}

	private static String host(String url) {
		try {
			return URI.create(url).getHost();
		}
		catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** The article's own time, if it is plausible: not after GDELT saw it, and not long before. */
	private static Instant believable(String stamp, Instant seen) {
		try {
			Instant published = LocalDateTime.parse(stamp, GdeltIngester.STAMP).toInstant(ZoneOffset.UTC);
			return seen == null || published.isAfter(seen) || published.isBefore(seen.minus(MAX_AGE)) ? null : published;
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}
}
