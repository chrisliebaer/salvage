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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executes tides of salvage against the docker daemon and checks the failure messages in the webhooks of salvage and the delivery of webhooks.
 */
class ReportingIntegrationTest {

	private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(30);

	private static final String SOURCE_VOLUME = "salvage-test-source";
	private static final String TARGET_VOLUME = "salvage-test-target";

	/**
	 * Volume that the tide maps but that does not exist on the docker daemon.
	 */
	private static final String MISSING_VOLUME = "salvage-test-missing";

	private static final Map<String, String> SOURCE_FILES = Map.of("file.txt", "salvage test content\n");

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

	/**
	 * The test crane image only exists on the docker daemon, so the pull fails while the image is present. The tide records the pull failure and continues, the
	 * missing volume then fails the tide a second time.
	 */
	@Test
	void pullFailureAndLaterFailureAreBothReported() throws Exception {
		var setup = new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME, MISSING_VOLUME));
		var labels = new HashMap<>(setup.rootLabels(webhooks));
		labels.put(TideSetup.craneLabel("pullOnRun"), "true");
		docker.createRootContainer(labels);

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(1, WEBHOOK_TIMEOUT);
		var tideFailure = single(received, Kind.TIDE_FAILURE);
		assertContains(tideFailure.description(), "failed to pull crane 'test' image '" + TestDocker.CRANE_IMAGE + "' but local image is still present");
		assertContains(tideFailure.description(), "no volume named '" + MISSING_VOLUME + "' exists");
	}

	@Test
	void volumeFailureContainsLastCraneOutputLines() throws Exception {
		var lines = IntStream.rangeClosed(1, 25).mapToObj("crane-output-%02d"::formatted).toList();
		docker.createRootContainer(new TideSetup("individual", String.join("\n", lines), 3, TARGET_VOLUME, List.of(SOURCE_VOLUME)).rootLabels(webhooks));

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		var description = single(received, Kind.VOLUME_FAILURE).description();
		assertContains(description, String.join("\n", lines.subList(5, 25)));
		assertFalse(description.contains(lines.get(4)), "expected '" + description + "' to not contain '" + lines.get(4) + "'");
		assertContains(description, "backup of volume '" + SOURCE_VOLUME + "' failed with exit code 3");
	}

	@Test
	void rejectedWebhookDoesNotAffectTide() throws Exception {
		webhooks.respond(Kind.VOLUME_SUCCESS, new WebhookReceiver.Response(400, "{\"message\": \"Invalid Form Body\", \"code\": 50035}"));
		docker.createRootContainer(new TideSetup("individual", "crane says hello", 0, TARGET_VOLUME, List.of(SOURCE_VOLUME)).rootLabels(webhooks));

		new SalvageService().executeTideOnce(TideSetup.TIDE);

		var received = webhooks.awaitExactly(2, WEBHOOK_TIMEOUT);
		single(received, Kind.VOLUME_SUCCESS);
		single(received, Kind.TIDE_SUCCESS);
		assertEquals(SOURCE_FILES, docker.readVolume(TARGET_VOLUME));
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
