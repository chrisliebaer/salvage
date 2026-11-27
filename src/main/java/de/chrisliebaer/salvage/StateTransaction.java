package de.chrisliebaer.salvage;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import de.chrisliebaer.salvage.entity.SalvageContainer;
import lombok.AllArgsConstructor;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * This class is responsible for changing and maintaining the state of containers during backups. It implements AutoCloseable to be able to roll back the state of
 * containers in all cases.
 */
@Log4j2
@AllArgsConstructor
public class StateTransaction implements AutoCloseable {
	
	/**
	 * Number of times to try waiting on container to reach stable state.
	 */
	private static final int RETRY_COUNT = 3;
	
	/**
	 * Number of milliseconds to wait between retries.
	 */
	private static final int RETRY_DELAY = 5000;
	
	private final DockerClient docker;
	private final Map<SalvageContainer, AffectedContainer> affectedContainers = new IdentityHashMap<>();
	
	@Override
	public void close() {
		if (affectedContainers.isEmpty())
			return;
		
		var containers = List.copyOf(affectedContainers.keySet());
		log.warn("found {} containers in backup state, assuming failure and rolling back container state: {}", containers.size(), names(containers));
		
		// restore every container, even if some fail, to leave as few containers as possible in backup state
		var failures = new ArrayList<Throwable>();
		for (var container : containers) {
			log.info("rolling back container {}", container.name());
			try {
				restore(container);
			} catch (Throwable e) {
				failures.add(new IllegalStateException("failed to roll back container state for container '" + container.name() + "'", e));
			}
		}
		
		if (!failures.isEmpty()) {
			var exception = new IllegalStateException("failed to roll back container state for " + failures.size() + " of " + containers.size() + " containers");
			failures.forEach(exception::addSuppressed);
			throw exception;
		}
	}
	
	private static String names(List<SalvageContainer> containers) {
		return containers.stream().map(SalvageContainer::name).collect(Collectors.joining(", "));
	}
	
	public void prepare(SalvageContainer container) throws InterruptedException {
		var remainingRetries = RETRY_COUNT;
		
		InspectContainerResponse inspect;
		do {
			// if container is restarting, give it some time to finish
			inspect = docker.inspectContainerCmd(container.id()).exec();
			var state = inspect.getState();
			if (state.getRestarting()) {
				log.debug("container {} is restarting, waiting {}ms ({} tries remaining)", container.name(), RETRY_DELAY, remainingRetries);
				Thread.sleep(RETRY_DELAY);
			} else {
				break;
			}
			
		} while (remainingRetries-- > 0 && (inspect.getState().getRestarting()));
		var state = inspect.getState();
		
		// abort, rather than perform backup with container in unknown state
		if (state.getRestarting()) {
			throw new IllegalStateException("container '" + container.name() + "' has not reached stable state after " + RETRY_COUNT + " retries (status: " + state.getStatus() + ")");
		}
		
		// run preparation command if container has one and is running (not paused)
		boolean preCommandRun = false;
		if (container.commandPre().isPresent() && state.getRunning() && !state.getPaused()) {
			var command = container.commandPre().get();
			log.info("running preparation command '{}' on container {}", command, container.name());
			long exitCode;
			try {
				exitCode = command.run(docker, container);
			} catch (Throwable e) {
				throw new IllegalStateException("preparation command '" + command + "' failed on container '" + container.name() + "'", e);
			}
			
			if (container.exitCodeBehaviour().check(exitCode)) {
				log.info("preparation command '{}' on container {} exited with code {}", command, container.name(), exitCode);
			} else {
				throw new IllegalStateException("preparation command '" + command + "' on container '" + container.name() + "' exited with code " + exitCode
						+ " (exit code behaviour: " + container.exitCodeBehaviour() + ")");
			}
			
			preCommandRun = true;
		} else if (container.commandPre().isPresent()) {
			log.info("container {} is not running or is paused (status: {}), skipping preparation and post command", container.name(), state.getStatus());
		}
		
		
		RestoreFunction restoreFn = (d, c) -> {
			// default: do nothing
		};
		
		// alter container state, if necessary
		switch (container.action()) {
			case IGNORE -> log.debug("container {} has no action, skipping", container.name());
			case STOP -> {
				// container must be running and not paused, if it's not running at all, there is no need to stop it (but we must not start it again)
				if (state.getRunning()) {
					if (state.getPaused()) {
						throw new IllegalStateException("container '" + container.name() + "' is paused, cannot stop");
					}
					log.info("stopping container {}", container.name());
					try {
						docker.stopContainerCmd(container.id()).exec();
					} catch (Throwable e) {
						throw new IllegalStateException("failed to stop container '" + container.name() + "'", e);
					}
					
					restoreFn = (d, c) -> {
						log.info("starting container {}", c.name());
						d.startContainerCmd(c.id()).exec();
					};
				} else {
					log.debug("container {} is not running (status: {}), skipping stop", container.name(), state.getStatus());
				}
			}
			case PAUSE -> {
				// if container is running, we need to pause it (otherwise we don't need to do anything)
				if (state.getRunning() && !state.getPaused()) {
					log.info("pausing container {}", container.name());
					try {
						docker.pauseContainerCmd(container.id()).exec();
					} catch (Throwable e) {
						throw new IllegalStateException("failed to pause container '" + container.name() + "'", e);
					}
					
					restoreFn = (d, c) -> {
						log.info("unpausing container {}", c.name());
						d.unpauseContainerCmd(c.id()).exec();
					};
				} else {
					log.debug("container {} is not running or is already paused (status: {}), skipping pause", container.name(), state.getStatus());
				}
			}
		}
		
		// add container to tracking list, so we can perform rollback if necessary
		affectedContainers.put(container, new AffectedContainer(restoreFn, preCommandRun));
	}
	
	public void restore(SalvageContainer container) throws Throwable {
		var affected = affectedContainers.remove(container);
		try {
			affected.restoreFn().run(docker, container);
		} catch (Throwable e) {
			throw new IllegalStateException("failed to revert action " + container.action() + " on container '" + container.name() + "'", e);
		}
		
		if (affected.preCommandRun() && container.commandPost().isPresent()) {
			var command = container.commandPost().get();
			log.info("running post command '{}' on container {}", command, container.name());
			long exitCode;
			try {
				exitCode = command.run(docker, container);
			} catch (Throwable e) {
				throw new IllegalStateException("post command '" + command + "' failed on container '" + container.name() + "'", e);
			}
			
			if (container.exitCodeBehaviour().check(exitCode)) {
				log.info("post command '{}' on container {} exited with code {}", command, container.name(), exitCode);
			} else {
				throw new IllegalStateException("post command '" + command + "' on container '" + container.name() + "' exited with code " + exitCode
						+ " (exit code behaviour: " + container.exitCodeBehaviour() + ")");
			}
		}
	}
	
	/**
	 * This class is used to store the dynamic restore function for a container, depending on the action that was performed and which state it was in before.
	 *
	 * @param restoreFn     the restore function.
	 * @param preCommandRun whether the preparation command was run, meaning that we also need to run the post command.
	 */
	private record AffectedContainer(RestoreFunction restoreFn, boolean preCommandRun) {}
	
	/**
	 * This interface is responsible for restoring the state of a container after a backup.
	 */
	private interface RestoreFunction {
		
		void run(DockerClient docker, SalvageContainer container) throws Throwable;
	}
}
