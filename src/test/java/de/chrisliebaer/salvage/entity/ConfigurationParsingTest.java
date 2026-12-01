package de.chrisliebaer.salvage.entity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.command.InspectContainerResponse;
import org.junit.jupiter.api.Test;

import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parses salvage configurations from labels without a Docker daemon.
 */
class ConfigurationParsingTest {
	
	private static final String SECRET = "s3cr3t-value";
	private static final String WEBHOOK_URL = "https://discord.com/api/webhooks/123/" + SECRET;
	
	private static Map<String, String> craneLabels() {
		var labels = new HashMap<String, String>();
		labels.put("salvage.cranes.s3.image", "crane-image");
		labels.put("salvage.cranes.s3.env.S3_SECRET", SECRET);
		labels.put("salvage.cranes.s3.mount.target", "/target");
		return labels;
	}
	
	private static Map<String, String> tideLabels() {
		var labels = craneLabels();
		labels.put("salvage.tides.daily.cron", "0 3 * * *");
		labels.put("salvage.tides.daily.crane", "s3");
		labels.put("salvage.tides.daily.grouping", "smart");
		labels.put("salvage.tides.daily.report.tide.failure", WEBHOOK_URL);
		return labels;
	}
	
	/**
	 * Requires the environment variable {@code MACHINE}, which the Gradle test task sets.
	 */
	private static SalvageConfiguration configuration(Map<String, String> labels) throws Exception {
		var json = Map.of("Id", "own-container", "Config", Map.of("Labels", labels));
		var mapper = new ObjectMapper();
		var container = mapper.readValue(mapper.writeValueAsString(json), InspectContainerResponse.class);
		return SalvageConfiguration.fromContainerInspect(container);
	}
	
	private static HashMap<String, SalvageCrane> cranes(Map<String, String> labels) {
		var cranes = new HashMap<String, SalvageCrane>();
		cranes.put("s3", SalvageCrane.fromLabels("s3", "salvage.cranes.s3", labels));
		return cranes;
	}
	
	@Test
	void craneWithoutMaxConcurrentIsUnlimited() {
		var crane = SalvageCrane.fromLabels("s3", "salvage.cranes.s3", craneLabels());
		assertEquals(Integer.MAX_VALUE, crane.maxConcurrent());
	}
	
	@Test
	void craneWithoutPullOnRunDoesNotPull() {
		var crane = SalvageCrane.fromLabels("s3", "salvage.cranes.s3", craneLabels());
		assertFalse(crane.pullOnRun());
	}
	
	@Test
	void craneWithValidPullOnRunIsParsed() {
		var labels = craneLabels();
		labels.put("salvage.cranes.s3.pullOnRun", "true");
		assertTrue(SalvageCrane.fromLabels("s3", "salvage.cranes.s3", labels).pullOnRun());
		
		labels.put("salvage.cranes.s3.pullOnRun", "false");
		assertFalse(SalvageCrane.fromLabels("s3", "salvage.cranes.s3", labels).pullOnRun());
	}
	
	@Test
	void reportWithInvalidMethodFails() {
		var labels = Map.of("salvage.tides.daily.report.method", "put");
		
		var e = assertThrows(IllegalArgumentException.class, () -> ReportingUrlStore.fromEnv(labels, "salvage.tides.daily.report"));
		assertTrue(e.getMessage().contains("'salvage.tides.daily.report.method'"), e.getMessage());
		assertTrue(e.getMessage().contains("'put'"), e.getMessage());
		assertTrue(e.getMessage().contains("[POST, GET]"), e.getMessage());
	}
	
	@Test
	void reportWithMalformedUrlFails() {
		var label = "salvage.tides.daily.report.tide.failure";
		var labels = Map.of(label, WEBHOOK_URL + " x");
		
		var e = assertThrows(IllegalArgumentException.class, () -> ReportingUrlStore.fromEnv(labels, "salvage.tides.daily.report"));
		assertTrue(e.getMessage().contains("'" + label + "'"), e.getMessage());
		assertInstanceOf(URISyntaxException.class, e.getCause());
	}
	
	@Test
	void tideLabelWithoutPropertyFails() {
		var labels = tideLabels();
		labels.put("salvage.tides.weekly", "0 3 * * 0");
		
		var e = assertThrows(IllegalArgumentException.class, () -> configuration(labels));
		assertTrue(e.getMessage().contains("'salvage.tides.weekly'"), e.getMessage());
	}
	
	@Test
	void craneLabelWithoutPropertyFails() {
		var labels = tideLabels();
		labels.put("salvage.cranes.local", "crane-image");
		
		var e = assertThrows(IllegalArgumentException.class, () -> configuration(labels));
		assertTrue(e.getMessage().contains("'salvage.cranes.local'"), e.getMessage());
	}
	
	@Test
	void configurationParsesValidLabels() throws Exception {
		var configuration = configuration(tideLabels());
		assertEquals(1, configuration.tides().size());
		assertEquals("s3", configuration.tides().getFirst().crane().name());
	}
}
