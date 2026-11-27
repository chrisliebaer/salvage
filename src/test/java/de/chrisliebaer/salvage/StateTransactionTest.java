package de.chrisliebaer.salvage;

import de.chrisliebaer.salvage.entity.ExitCodeBehaviour;
import de.chrisliebaer.salvage.entity.SalvageContainer;
import de.chrisliebaer.salvage.entity.SalvageContainer.ContainerAction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Changes the state of containers on the docker daemon with {@link StateTransaction} and checks the state of the containers after a rollback.
 */
class StateTransactionTest {

	private static final String VOLUME = "salvage-test-state";

	private static TestDocker docker;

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
	void createVolume() throws IOException {
		docker.createVolume(VOLUME, Map.of());
	}

	@AfterEach
	void removeDockerObjects() {
		docker.removeTestContainersAndVolumes();
	}

	@Test
	void rollbackRestoresRemainingContainersAfterFailure() throws Exception {
		var removed = workload("salvage-test-removed", ContainerAction.STOP);
		var paused = workload("salvage-test-paused", ContainerAction.PAUSE);
		var stopped = workload("salvage-test-stopped", ContainerAction.STOP);

		var transaction = new StateTransaction(docker.client());
		transaction.prepare(removed);
		transaction.prepare(paused);
		transaction.prepare(stopped);
		assertFalse(docker.containerState(stopped.id()).getRunning(), "stopped container is running before rollback");
		assertTrue(docker.containerState(paused.id()).getPaused(), "paused container is not paused before rollback");

		// starting a removed container fails, which must not prevent the rollback of the other containers
		docker.client().removeContainerCmd(removed.id()).exec();
		var exception = assertThrows(IllegalStateException.class, transaction::close);

		assertEquals(1, exception.getSuppressed().length, "expected exactly one rollback failure");
		assertTrue(exception.getSuppressed()[0].getMessage().contains(removed.name()), "rollback failure does not contain name of removed container");
		assertTrue(docker.containerState(stopped.id()).getRunning(), "stopped container is not running after rollback");
		assertFalse(docker.containerState(paused.id()).getPaused(), "paused container is still paused after rollback");
	}

	private static SalvageContainer workload(String name, ContainerAction action) {
		var id = docker.startWorkload(name, VOLUME, Map.of());
		return new SalvageContainer(id, name, Optional.empty(), List.of(), action, Optional.empty(), Optional.empty(), new ExitCodeBehaviour.FailIfNonZero());
	}
}
