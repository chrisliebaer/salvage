package de.chrisliebaer.salvage.entity;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;


public record ReportingUrlStore(Optional<URI> tideSuccess, Optional<URI> tideFailure, Optional<URI> volumeSuccess, Optional<URI> volumeFailure, Method method) {
	
	public enum Method {
		POST, GET
	}
	
	private static final String LABEL_TIDE_REPORT_TIDE_SUCCESS_SUFFIX = ".tide.success";
	private static final String LABEL_TIDE_REPORT_TIDE_FAILURE_SUFFIX = ".tide.failure";
	private static final String LABEL_TIDE_REPORT_VOLUME_SUCCESS_SUFFIX = ".volume.success";
	private static final String LABEL_TIDE_REPORT_VOLUME_FAILURE_SUFFIX = ".volume.failure";
	private static final String LABEL_TIDE_REPORT_METHOD = ".method";
	
	public static ReportingUrlStore fromEnv(Map<String, String> labels, String prefix) {
		var tideSuccess = parse(labels, prefix + LABEL_TIDE_REPORT_TIDE_SUCCESS_SUFFIX);
		var tideFailure = parse(labels, prefix + LABEL_TIDE_REPORT_TIDE_FAILURE_SUFFIX);
		var volumeSuccess = parse(labels, prefix + LABEL_TIDE_REPORT_VOLUME_SUCCESS_SUFFIX);
		var volumeFailure = parse(labels, prefix + LABEL_TIDE_REPORT_VOLUME_FAILURE_SUFFIX);
		
		var methodLabel = prefix + LABEL_TIDE_REPORT_METHOD;
		var method = Optional.ofNullable(labels.get(methodLabel))
				.map(value -> parseMethod(methodLabel, value))
				.orElse(Method.POST);
		
		return new ReportingUrlStore(tideSuccess, tideFailure, volumeSuccess, volumeFailure, method);
	}
	
	private static Method parseMethod(String label, String value) {
		try {
			return Method.valueOf(value.toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("label '" + label + "' has value '" + value + "', allowed values are " + Arrays.toString(Method.values()), e);
		}
	}
	
	/**
	 * The exception message contains only the reason and the index of the parse error, since the URL can contain a secret like a webhook token.
	 */
	private static Optional<URI> parse(Map<String, String> labels, String label) {
		var url = labels.get(label);
		if (url == null)
			return Optional.empty();
		
		try {
			return Optional.of(new URI(url));
		} catch (URISyntaxException e) {
			throw new IllegalArgumentException("label '" + label + "' contains a malformed URL: " + e.getReason() + " at index " + e.getIndex());
		}
	}
	
	/**
	 * Contains only which URLs are configured, since URLs like Discord webhook URLs contain a secret token.
	 */
	@Override
	public String toString() {
		return "ReportingUrlStore[tideSuccess=" + tideSuccess.isPresent() + ", tideFailure=" + tideFailure.isPresent() + ", volumeSuccess=" + volumeSuccess.isPresent()
				+ ", volumeFailure=" + volumeFailure.isPresent() + ", method=" + method + "]";
	}
}
