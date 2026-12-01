package de.chrisliebaer.salvage;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.BuildImageResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Event;
import com.github.dockerjava.api.model.EventType;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Docker daemon access for integration tests. Every container, volume and image that this class creates carries {@link #TEST_LABEL}, which
 * {@link #removeTestContainersAndVolumes()} and {@link #removeTestImages()} use to remove them again.
 */
final class TestDocker implements AutoCloseable {
	
	static final String TEST_LABEL = "de.chrisliebaer.salvage.test";
	
	/**
	 * Image of the test crane from the {@code crane} test resource directory. Workload and helper containers use this image as well.
	 */
	static final String CRANE_IMAGE = "salvage-test-crane:latest";
	
	private static final Map<String, String> TEST_LABELS = Map.of(TEST_LABEL, "true");
	
	/**
	 * Mount point of volumes in workload and helper containers. The crane image does not contain this path, so docker does not copy image content into the volume.
	 */
	private static final String DATA_PATH = "/data";
	
	private static final Duration CRANE_REMOVAL_POLL_DELAY = Duration.ofMillis(100);
	
	private final DockerClient docker;
	
	TestDocker() {
		var config = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
		var httpClient = new ApacheDockerHttpClient.Builder()
				.dockerHost(config.getDockerHost())
				.build();
		docker = DockerClientImpl.getInstance(config, httpClient);
		docker.pingCmd().exec();
	}
	
	DockerClient client() {
		return docker;
	}
	
	@Override
	public void close() throws IOException {
		docker.close();
	}
	
	void buildCraneImage() throws URISyntaxException {
		var resource = Objects.requireNonNull(TestDocker.class.getResource("/crane"), "test resource directory 'crane' is missing");
		var directory = Path.of(resource.toURI()).toFile();
		docker.buildImageCmd(directory)
				.withTags(Set.of(CRANE_IMAGE))
				.withLabels(TEST_LABELS)
				.exec(new BuildImageResultCallback())
				.awaitImageId();
	}
	
	void removeTestImages() {
		for (var image : docker.listImagesCmd().withLabelFilter(TEST_LABEL).exec())
			docker.removeImageCmd(image.getId()).withForce(true).exec();
	}
	
	void removeTestContainersAndVolumes() {
		try {
			awaitCraneRemoval(Duration.ofSeconds(30));
		} catch (InterruptedException e) {
			throw new IllegalStateException("interrupted while waiting for removal of crane containers", e);
		}
		
		var containers = docker.listContainersCmd()
				.withShowAll(true)
				.withLabelFilter(List.of(TEST_LABEL))
				.exec();
		for (var container : containers)
			docker.removeContainerCmd(container.getId()).withForce(true).exec();
		
		for (var volume : docker.listVolumesCmd().withFilter("label", List.of(TEST_LABEL)).exec().getVolumes())
			docker.removeVolumeCmd(volume.getName()).exec();
	}
	
	/**
	 * Waits until docker has removed all crane containers of salvage. Crane containers use auto remove, so the removal can still be in progress after the crane has
	 * exited.
	 *
	 * @param timeout maximum time to wait for the removal
	 */
	void awaitCraneRemoval(Duration timeout) throws InterruptedException {
		var deadline = System.nanoTime() + timeout.toNanos();
		while (!docker.listContainersCmd().withShowAll(true).withLabelFilter(List.of(SalvageService.SALVAGE_ENTITY_LABEL)).exec().isEmpty()) {
			if (System.nanoTime() > deadline)
				throw new IllegalStateException("crane containers have not been removed within " + timeout);
			Thread.sleep(CRANE_REMOVAL_POLL_DELAY.toMillis());
		}
	}
	
	/**
	 * Creates a volume and writes the given files into it.
	 *
	 * @param name name of the volume
	 * @param files file content by path relative to the volume root
	 */
	void createVolume(String name, Map<String, String> files) throws IOException {
		docker.createVolumeCmd().withName(name).withLabels(TEST_LABELS).exec();
		if (files.isEmpty())
			return;
		
		var helper = createHelper(name);
		docker.copyArchiveToContainerCmd(helper)
				.withRemotePath(DATA_PATH)
				.withTarInputStream(new ByteArrayInputStream(createArchive(files)))
				.exec();
		docker.removeContainerCmd(helper).exec();
	}
	
	/**
	 * Reads all regular files of a volume.
	 *
	 * @param name name of the volume
	 * @return file content by path relative to the volume root
	 */
	Map<String, String> readVolume(String name) throws IOException {
		var helper = createHelper(name);
		var files = new HashMap<String, String>();
		try (var tar = new TarArchiveInputStream(docker.copyArchiveFromContainerCmd(helper, DATA_PATH).exec())) {
			
			// the archive contains the directory itself as root, which is not part of the volume path
			var prefix = DATA_PATH.substring(1) + "/";
			TarArchiveEntry entry;
			while ((entry = tar.getNextEntry()) != null) {
				if (!entry.isFile())
					continue;
				if (!entry.getName().startsWith(prefix))
					throw new IllegalStateException("archive entry '" + entry.getName() + "' is outside of '" + prefix + "'");
				files.put(entry.getName().substring(prefix.length()), new String(tar.readAllBytes(), StandardCharsets.UTF_8));
			}
		}
		docker.removeContainerCmd(helper).exec();
		return files;
	}
	
	/**
	 * Creates the salvage root container. The container is never started, since salvage only reads its labels.
	 *
	 * @param labels labels of the root container, without {@link #TEST_LABEL}
	 * @return id of the container
	 */
	String createRootContainer(Map<String, String> labels) {
		var allLabels = new HashMap<>(labels);
		allLabels.putAll(TEST_LABELS);
		return docker.createContainerCmd(CRANE_IMAGE)
				.withName("salvage-test-root")
				.withLabels(allLabels)
				.exec()
				.getId();
	}
	
	/**
	 * Starts a long-running container with the given volume mounted.
	 *
	 * @param name name of the container
	 * @param volume volume to mount
	 * @param labels labels of the container, without {@link #TEST_LABEL}
	 * @return id of the container
	 */
	String startWorkload(String name, String volume, Map<String, String> labels) {
		var allLabels = new HashMap<>(labels);
		allLabels.putAll(TEST_LABELS);
		
		// sleep runs as PID 1 and ignores SIGTERM, SIGKILL avoids the stop timeout of docker
		var id = docker.createContainerCmd(CRANE_IMAGE)
				.withName(name)
				.withLabels(allLabels)
				.withEntrypoint("sleep")
				.withCmd("3600")
				.withStopSignal("SIGKILL")
				.withHostConfig(HostConfig.newHostConfig().withBinds(new Bind(volume, new Volume(DATA_PATH))))
				.exec()
				.getId();
		docker.startContainerCmd(id).exec();
		return id;
	}
	
	InspectContainerResponse.ContainerState containerState(String id) {
		return docker.inspectContainerCmd(id).exec().getState();
	}
	
	/**
	 * Returns the current time of the docker daemon, which might differ from the clock of the test JVM.
	 */
	Instant daemonTime() {
		return OffsetDateTime.parse(docker.infoCmd().exec().getSystemTime()).toInstant();
	}
	
	/**
	 * Returns all container events of the docker daemon in the given time range of the daemon clock, ordered by time.
	 */
	List<Event> containerEvents(Instant since, Instant until) throws InterruptedException {
		var events = new ArrayList<Event>();
		docker.eventsCmd()
				.withEventTypeFilter(EventType.CONTAINER)
				.withSince(formatEventTime(since))
				.withUntil(formatEventTime(until))
				.exec(new ResultCallback.Adapter<Event>() {
					@Override
					public void onNext(Event event) {
						events.add(event);
					}
				})
				.awaitCompletion();
		return events;
	}
	
	private static String formatEventTime(Instant instant) {
		return "%d.%09d".formatted(instant.getEpochSecond(), instant.getNano());
	}
	
	/**
	 * Creates a container that is never started and only serves to access the content of a volume.
	 */
	private String createHelper(String volume) {
		return docker.createContainerCmd(CRANE_IMAGE)
				.withLabels(TEST_LABELS)
				.withHostConfig(HostConfig.newHostConfig().withBinds(new Bind(volume, new Volume(DATA_PATH))))
				.exec()
				.getId();
	}
	
	private static byte[] createArchive(Map<String, String> files) throws IOException {
		var out = new ByteArrayOutputStream();
		try (var tar = new TarArchiveOutputStream(out)) {
			tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
			for (var file : files.entrySet()) {
				var bytes = file.getValue().getBytes(StandardCharsets.UTF_8);
				var entry = new TarArchiveEntry(file.getKey());
				entry.setSize(bytes.length);
				tar.putArchiveEntry(entry);
				tar.write(bytes);
				tar.closeArchiveEntry();
			}
		}
		return out.toByteArray();
	}
}
