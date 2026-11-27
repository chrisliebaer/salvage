package de.chrisliebaer.salvage;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Configuration of a single tide {@value #TIDE} that backs up volumes with the test crane. The configuration is expressed as labels of the salvage root container.
 *
 * @param grouping value of the grouping label of the tide
 * @param craneOutput text that the test crane prints to stdout
 * @param craneExitCode exit code of the test crane
 * @param targetVolume volume into which the test crane copies every volume that it backs up
 * @param volumes global names of the volumes that the tide backs up
 */
record TideSetup(String grouping, String craneOutput, int craneExitCode, String targetVolume, List<String> volumes) {
	
	static final String TIDE = "test";
	
	private static final String CRANE = "test";
	private static final String COMPOSE_PROJECT = "salvage-test";
	
	/**
	 * Cron expression of the tide. Tests execute the tide directly, so the schedule only needs to be valid.
	 */
	private static final String CRON = "0 0 1 1 *";
	
	TideSetup {
		volumes = List.copyOf(volumes);
	}
	
	/**
	 * Returns the label of the root container that configures the given property of the crane of the tide.
	 *
	 * @param property crane property, such as {@code pullOnRun}
	 */
	static String craneLabel(String property) {
		return "salvage.cranes." + CRANE + "." + property;
	}
	
	/**
	 * Creates the labels of the salvage root container. The root container also maps the volumes to the tide, which salvage only accepts from containers of a
	 * compose project.
	 *
	 * @param webhooks receiver of all webhooks of the tide
	 */
	Map<String, String> rootLabels(WebhookReceiver webhooks) {
		var tidePrefix = "salvage.tides." + TIDE;
		var cranePrefix = "salvage.cranes." + CRANE;
		
		var labels = new HashMap<String, String>();
		labels.put("salvage.root", "true");
		labels.put(SalvageService.COMPOSE_LABEL_PROJECT, COMPOSE_PROJECT);
		
		labels.put(tidePrefix + ".cron", CRON);
		labels.put(tidePrefix + ".grouping", grouping);
		labels.put(tidePrefix + ".crane", CRANE);
		labels.put(tidePrefix + ".report.tide.success", webhooks.uri(WebhookReceiver.Kind.TIDE_SUCCESS).toString());
		labels.put(tidePrefix + ".report.tide.failure", webhooks.uri(WebhookReceiver.Kind.TIDE_FAILURE).toString());
		labels.put(tidePrefix + ".report.volume.success", webhooks.uri(WebhookReceiver.Kind.VOLUME_SUCCESS).toString());
		labels.put(tidePrefix + ".report.volume.failure", webhooks.uri(WebhookReceiver.Kind.VOLUME_FAILURE).toString());
		
		labels.put(cranePrefix + ".image", TestDocker.CRANE_IMAGE);
		labels.put(cranePrefix + ".env.CRANE_OUTPUT", craneOutput);
		labels.put(cranePrefix + ".env.CRANE_EXIT_CODE", String.valueOf(craneExitCode));
		labels.put(cranePrefix + ".mount." + targetVolume, "/target");
		
		if (!volumes.isEmpty())
			labels.put("salvage.tide." + TIDE, volumes.stream().map(v -> "g:" + v).collect(Collectors.joining(",")));
		
		return labels;
	}
}
