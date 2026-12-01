package de.chrisliebaer.salvage;

import com.github.dockerjava.api.model.Event;
import de.chrisliebaer.salvage.WebhookReceiver.Kind;
import de.chrisliebaer.salvage.WebhookReceiver.Webhook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executes tides of salvage against the docker daemon and checks the webhooks of salvage and the resulting state of containers and volumes.
 */
class TideIntegrationTest {
	
	private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(30);
	
	private static final String SOURCE_VOLUME = "salvage-test-source";
	private static final String TARGET_VOLUME = "salvage-test-target";
	private static final String WORKLOAD = "salvage-test-workload";
	
	/**
	 * Content of {@link #SOURCE_VOLUME}. Salvage can not back up empty volumes.
	 */
	private static final Map<String, String> SOURCE_FILES = Map.of(
			"file.txt", "salvage test content\n",
			"nested/other.txt", "more salvage test content\n"
	);
	
	private static TestDocker docker;
	
	private WebhookReceiver webhooks;
	
	@BeforeAll
	static void buildCraneImage() throws URISyntaxException {
		docker = new TestDocker();
		docker.removeTestContainersAndVolumes();
		docker.removeTestImages();
		docker.buildCraneImage();
	}
	
	@AfterAll
	static void removeCraneImage() throws IOException {
		docker.removeTestImages();
		docker.close();
	}
	
	@BeforeEach
	void createVolumes() throws IOException {
		webhooks = new WebhookReceiver();
		docker.createVolume(SOURCE_VOLUME, SOURCE_FILES);
		docker.createVolume(TARGET_VOLUME, Map.of());
	}
	
	@AfterEach
	void removeDockerObjects() {
		webhooks.close();
		docker.removeTestContainersAndVolumes();
	}
	
	@Test
	void successfulTideBacksUpVolume() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		
		new SalvageService().executeTideOnce(TideSetup.TIDE);
		
		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		assertEquals("Volume `" + SOURCE_VOLUME + "` backed up!", single(received, Kind.VOLUME_SUCCESS).title());
		assertEquals("Tide `" + TideSetup.TIDE + "` completed!", single(received, Kind.TIDE_SUCCESS).title());
		assertEquals("The following volumes have been saved: `" + SOURCE_VOLUME + "`", single(received, Kind.TIDE_SUCCESS).description());
		assertEquals(SOURCE_FILES, docker.readVolume(TARGET_VOLUME));
	}
	
	@Test
	void craneExitCodeFailsVolumeAndTide() throws Exception {
		createRoot(new TideSetup("individual", "crane says goodbye", 3, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		
		new SalvageService().executeTideOnce(TideSetup.TIDE);
		
		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		var volumeFailure = single(received, Kind.VOLUME_FAILURE);
		assertEquals("Volume `" + SOURCE_VOLUME + "` failed!", volumeFailure.title());
		assertContains(volumeFailure.description(), "backup of volume '" + SOURCE_VOLUME + "' failed with exit code 3");
		var tideFailure = single(received, Kind.TIDE_FAILURE);
		assertEquals("Tide `" + TideSetup.TIDE + "` failed!", tideFailure.title());
		assertContains(tideFailure.description(), "volume backup '" + SOURCE_VOLUME + "' reported: backup of volume '" + SOURCE_VOLUME + "' failed with exit code 3");
	}
	
	@Test
	void failingPreCommandFailsTideWithoutBackup() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		var workload = docker.startWorkload(WORKLOAD, SOURCE_VOLUME, Map.of("salvage.command.pre", "false"));
		
		new SalvageService().executeTideOnce(TideSetup.TIDE);
		
		var received = webhooks.awaitExactly(1, WEBHOOK_TIMEOUT);
		var tideFailure = single(received, Kind.TIDE_FAILURE);
		assertEquals("Tide `" + TideSetup.TIDE + "` failed!", tideFailure.title());
		assertContains(tideFailure.description(), "fatal error, check logs and report issue");
		assertEquals(Map.of(), docker.readVolume(TARGET_VOLUME));
		assertTrue(docker.containerState(workload).getRunning(), "workload container is not running");
	}
	
	@Test
	void stopActionStopsContainerDuringBackup() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		var workload = docker.startWorkload(WORKLOAD, SOURCE_VOLUME, Map.of("salvage.action", "stop"));
		
		var since = docker.daemonTime();
		new SalvageService().executeTideOnce(TideSetup.TIDE);
		var until = docker.daemonTime();
		
		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		single(received, Kind.VOLUME_SUCCESS);
		single(received, Kind.TIDE_SUCCESS);
		assertEquals(SOURCE_FILES, docker.readVolume(TARGET_VOLUME));
		assertTrue(docker.containerState(workload).getRunning(), "workload container is not running");
		
		var lifecycle = docker.containerEvents(since, until).stream()
				.filter(e -> "start".equals(e.getAction()) || "die".equals(e.getAction()))
				.map(e -> role(e, workload) + " " + e.getAction())
				.filter(s -> !s.startsWith("other "))
				.toList();
		assertEquals(List.of("workload die", "crane start", "crane die", "workload start"), lifecycle);
	}
	
	private void createRoot(TideSetup setup) {
		docker.createRootContainer(setup.rootLabels(webhooks));
	}
	
	/**
	 * Classifies the container of an event as {@code workload}, {@code crane} or {@code other}.
	 */
	private static String role(Event event, String workload) {
		var actor = event.getActor();
		if (workload.equals(actor.getId()))
			return "workload";
		if ("crane".equals(actor.getAttributes().get(SalvageService.SALVAGE_ENTITY_LABEL)))
			return "crane";
		return "other";
	}
	
	private static Webhook single(List<Webhook> webhooks, Kind kind) {
		var matching = webhooks.stream().filter(w -> w.kind() == kind).toList();
		assertEquals(1, matching.size(), "expected exactly one webhook of kind " + kind + " in " + webhooks);
		return matching.getFirst();
	}
	
	private static void assertContains(String actual, String expected) {
		assertTrue(actual.contains(expected), "expected '" + actual + "' to contain '" + expected + "'");
	}
}
