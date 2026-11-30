package io.github.jrpryer.worldinlayers.support;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.zip.GZIPInputStream;

/**
 * Downloads a URL. Ingesters and layers take one of these so tests can swap in canned responses and
 * never touch the network.
 */
@FunctionalInterface
public interface HttpFetcher {

	/** A generic client name: requests never carry anything that identifies the person running the app. */
	String USER_AGENT = "world-map-data-fetcher/0.1 (Java HttpClient)";

	byte[] get(URI uri) throws IOException, InterruptedException;

	default String getString(URI uri) throws IOException, InterruptedException {
		return new String(get(uri), StandardCharsets.UTF_8);
	}

	/**
	 * A real fetcher: follows redirects, fails on any non-200 answer, and un-gzips compressed answers
	 * (Java's HTTP client doesn't, and some servers, such as UN News, compress even when not asked to).
	 */
	static HttpFetcher standard(Duration timeout) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(10))
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
		return uri -> {
			HttpRequest request = HttpRequest.newBuilder(uri)
					.header("User-Agent", USER_AGENT)
					.header("Accept-Encoding", "gzip")
					.timeout(timeout)
					.GET().build();
			HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
			if (response.statusCode() != 200) {
				throw new IOException(uri.getHost() + " answered HTTP " + response.statusCode());
			}
			boolean gzipped = response.headers().firstValue("Content-Encoding").map(v -> v.equalsIgnoreCase("gzip")).orElse(false);
			if (gzipped) {
				try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
					return in.readAllBytes();
				}
			}
			return response.body();
		};
	}
}
