package de.chrisliebaer.salvage;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executes failing tides of salvage against the docker daemon and checks that the tide failure webhook describes the failure.
 */
class TideFailureReportTest {

	private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(30);

	private static final String SOURCE_VOLUME = "salvage-test-source";
	private static final String TARGET_VOLUME = "salvage-test-target";
	private static final String WORKLOAD = "salvage-test-workload";

	/**
	 * Name of the salvage root container that {@link TestDocker#createRootContainer} creates. The root container maps the volumes to the tide.
	 */
	private static final String ROOT = "salvage-test-root";

	/**
	 * Volume that the tide requests, but that does not exist on the docker daemon.
	 */
	private static final String MISSING_VOLUME = "salvage-test-missing";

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
		docker.createVolume(SOURCE_VOLUME, Map.of("file.txt", "salvage test content\n"));
		docker.createVolume(TARGET_VOLUME, Map.of());
	}

	@AfterEach
	void removeDockerObjects() {
		webhooks.close();
		docker.removeTestContainersAndVolumes();
	}

	@Test
	void failingPreCommandReportsContainer() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		docker.startWorkload(WORKLOAD, SOURCE_VOLUME, Map.of("salvage.command.pre", "false"));

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(1, WEBHOOK_TIMEOUT);
		var description = single(received, Kind.TIDE_FAILURE).description();
		assertFalse(description.contains("fatal error"), "expected '" + description + "' to not report a fatal error");
		assertContains(description, "container '/" + WORKLOAD + "'");
		assertContains(description, "failed to establish pre backup state of container '/" + WORKLOAD + "'");
		assertContains(description, "exited with code 1");
	}

	@Test
	void failingPostCommandFailsTideAndReportsContainer() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)));
		docker.startWorkload(WORKLOAD, SOURCE_VOLUME, Map.of(
				"salvage.action", "ignore",
				"salvage.command.pre", "true",
				"salvage.command.post", "false"
		));

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		single(received, Kind.VOLUME_SUCCESS);
		var tideFailure = single(received, Kind.TIDE_FAILURE);
		assertEquals("Tide `" + TideSetup.TIDE + "` failed!", tideFailure.title());
		assertContains(tideFailure.description(), "container '/" + WORKLOAD + "'");
	}

	@Test
	void missingGlobalVolumeReportsRequestingContainer() throws Exception {
		createRoot(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME, MISSING_VOLUME)));

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(1, WEBHOOK_TIMEOUT);
		var description = single(received, Kind.TIDE_FAILURE).description();
		assertFalse(description.contains("fatal error"), "expected '" + description + "' to not report a fatal error");
		assertContains(description, "container '/" + ROOT + "'");
		assertContains(description, "'g:" + MISSING_VOLUME + "'");
		assertContains(description, "'salvage.tide." + TideSetup.TIDE + "'");
	}

	private void createRoot(TideSetup setup) {
		docker.createRootContainer(setup.rootLabels(webhooks));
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
