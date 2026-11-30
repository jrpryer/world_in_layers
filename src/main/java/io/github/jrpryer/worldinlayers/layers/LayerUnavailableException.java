package io.github.jrpryer.worldinlayers.layers;

/** Thrown when a layer's upstream source (e.g. the USGS feed) can't be reached; the API answers 502. */
public class LayerUnavailableException extends RuntimeException {

	public LayerUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}
}
