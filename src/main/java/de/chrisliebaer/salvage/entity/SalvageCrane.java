package de.chrisliebaer.salvage.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

public record SalvageCrane(String name, String image, boolean pullOnRun, Map<String, String> env, Map<String, String> mounts, int maxConcurrent) {
	
	private static final String LABEL_SALVAGE_IMAGE_SUFFIX = ".image";
	private static final String LABEL_PULL_ON_RUN = ".pullOnRun";
	private static final String LABEL_SALVAGE_ENV = ".env.";
	private static final String LABEL_SALVAGE_MOUNT = ".mount.";
	private static final String LABEL_SALVAGE_MAX_CONCURRENT = ".maxConcurrent";
	
	public static SalvageCrane fromLabels(String name, String prefix, Map<String, String> labels) {
		var imageLabel = prefix + LABEL_SALVAGE_IMAGE_SUFFIX;
		var image = labels.get(imageLabel);
		if (image == null)
			throw new IllegalArgumentException("tried to construct crane '" + name + "', but no image was specified in label '" + imageLabel + "'");
		
		var pullOnRunLabel = prefix + LABEL_PULL_ON_RUN;
		var pullOnRun = switch (labels.get(pullOnRunLabel)) {
			case null -> false;
			case "true" -> true;
			case "false" -> false;
			case String value -> throw new IllegalArgumentException("tried to construct crane '" + name + "', but label '" + pullOnRunLabel + "' has value '" + value
					+ "', allowed values are [true, false]");
		};
		
		var env = new HashMap<String, String>();
		var mounts = new HashMap<String, String>();
		
		for (var entry : labels.entrySet()) {
			var key = entry.getKey();
			var value = entry.getValue();
			
			if (key.startsWith(prefix + LABEL_SALVAGE_ENV)) {
				var envKey = key.substring(prefix.length() + LABEL_SALVAGE_ENV.length());
				env.put(envKey, value);
			} else if (key.startsWith(prefix + LABEL_SALVAGE_MOUNT)) {
				var mountKey = key.substring(prefix.length() + LABEL_SALVAGE_MOUNT.length());
				mounts.put(mountKey, value);
			}
		}
		
		var maxConcurrent = Integer.MAX_VALUE;
		var maxConcurrentLabel = prefix + LABEL_SALVAGE_MAX_CONCURRENT;
		var maxConcurrentValue = labels.get(maxConcurrentLabel);
		if (maxConcurrentValue != null) {
			try {
				maxConcurrent = Integer.parseInt(maxConcurrentValue);
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("tried to construct crane '" + name + "', but label '" + maxConcurrentLabel + "' has value '" + maxConcurrentValue
						+ "', which is not an integer", e);
			}
			if (maxConcurrent < 1)
				throw new IllegalArgumentException("tried to construct crane '" + name + "', but label '" + maxConcurrentLabel + "' has value '" + maxConcurrentValue
						+ "', which is less than 1");
		}
		return new SalvageCrane(name, image, pullOnRun, env, mounts, maxConcurrent);
	}
	
	/**
	 * Contains only the keys of {@link #env()}, since env values contain secrets like storage credentials.
	 */
	@Override
	public String toString() {
		return "SalvageCrane[name=" + name + ", image=" + image + ", pullOnRun=" + pullOnRun + ", envKeys=" + new TreeSet<>(env.keySet()) + ", mounts=" + mounts
				+ ", maxConcurrent=" + maxConcurrent + "]";
	}
}
