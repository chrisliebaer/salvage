package de.chrisliebaer.salvage;

import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import de.chrisliebaer.salvage.entity.BackupMeta;
import de.chrisliebaer.salvage.entity.ContainerCommand;
import de.chrisliebaer.salvage.entity.ExitCodeBehaviour;
import de.chrisliebaer.salvage.entity.FrameCallback;
import de.chrisliebaer.salvage.entity.FrameCallback.Stream;
import de.chrisliebaer.salvage.entity.SalvageContainer;
import de.chrisliebaer.salvage.entity.SalvageCrane;
import de.chrisliebaer.salvage.entity.SalvageVolume;
import de.chrisliebaer.salvage.reporting.CaptainHook;
import de.chrisliebaer.salvage.reporting.VolumeLog;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.ThreadContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks that the output of cranes and of container commands is split into lines, independent of how docker splits the output into frames.
 */
class ProcessOutputTest {
	
	private static final String SOURCE_VOLUME = "salvage-test-source";
	private static final String TARGET_VOLUME = "salvage-test-target";
	private static final String WORKLOAD = "salvage-test-workload";
	
	private static final Duration CRANE_REMOVAL_TIMEOUT = Duration.ofSeconds(30);
	
	private static TestDocker docker;
	
	/**
	 * Line as passed to the consumer of {@link FrameCallback}.
	 */
	private record Line(Stream stream, String text) {}
	
	/**
	 * Volume log that stores every line of crane output in {@link #lines}. The tests never report the volume, so the hook throws an exception on every call.
	 */
	private static final class RecordingVolumeLog extends VolumeLog {
		
		private final List<String> lines = new ArrayList<>();
		
		private RecordingVolumeLog(SalvageVolume volume, SalvageCrane crane) {
			super(volume, crane, (CaptainHook) Proxy.newProxyInstance(CaptainHook.class.getClassLoader(), new Class<?>[]{CaptainHook.class}, (proxy, method, args) -> {
				throw new UnsupportedOperationException("unexpected report: " + method.getName());
			}));
		}
		
		@Override
		public void log(String message) {
			lines.add(message);
			super.log(message);
		}
	}
	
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
	
	@AfterEach
	void removeDockerObjects() {
		docker.removeTestContainersAndVolumes();
	}
	
	@Test
	void frameWithSeveralLinesIsSplitIntoLines() {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		
		callback.onNext(frame(StreamType.STDOUT, "first\nsecond\nthi"));
		callback.onNext(frame(StreamType.STDOUT, "rd\n"));
		callback.onComplete();
		
		assertEquals(List.of(new Line(Stream.STDOUT, "first"), new Line(Stream.STDOUT, "second"), new Line(Stream.STDOUT, "third")), lines);
	}
	
	@Test
	void partialLinesOfStdoutAndStderrAreKeptApart() {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		
		callback.onNext(frame(StreamType.STDOUT, "out "));
		callback.onNext(frame(StreamType.STDERR, "err "));
		callback.onNext(frame(StreamType.STDOUT, "line\n"));
		callback.onNext(frame(StreamType.STDERR, "line\n"));
		callback.onComplete();
		
		assertEquals(List.of(new Line(Stream.STDOUT, "out line"), new Line(Stream.STDERR, "err line")), lines);
	}
	
	@Test
	void trailingPartialLineIsPassedOnCompletion() throws Throwable {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		
		callback.onNext(frame(StreamType.STDOUT, "complete\npartial"));
		callback.onNext(frame(StreamType.STDERR, "partial error"));
		callback.onComplete();
		callback.join();
		
		assertEquals(List.of(new Line(Stream.STDOUT, "complete"), new Line(Stream.STDOUT, "partial"), new Line(Stream.STDERR, "partial error")), lines);
	}
	
	@Test
	void trailingPartialLineIsPassedOnError() {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		var error = new IOException("stream failed");
		
		callback.onNext(frame(StreamType.STDOUT, "partial"));
		callback.onError(error);
		
		assertSame(error, assertThrows(IOException.class, callback::join));
		assertEquals(List.of(new Line(Stream.STDOUT, "partial")), lines);
	}
	
	@Test
	void multibyteCharacterSplitAcrossFramesIsDecoded() {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		var bytes = "Grüße\n".getBytes(StandardCharsets.UTF_8);
		
		// splits the two bytes of 'ü'
		callback.onNext(new Frame(StreamType.STDOUT, Arrays.copyOfRange(bytes, 0, 3)));
		callback.onNext(new Frame(StreamType.STDOUT, Arrays.copyOfRange(bytes, 3, bytes.length)));
		callback.onComplete();
		
		assertEquals(List.of(new Line(Stream.STDOUT, "Grüße")), lines);
	}
	
	@Test
	void carriageReturnOfLineTerminatorIsRemoved() {
		var lines = new ArrayList<Line>();
		var callback = new FrameCallback((stream, line) -> lines.add(new Line(stream, line)));
		
		callback.onNext(frame(StreamType.STDOUT, "windows\r\n  indented\n\n"));
		callback.onComplete();
		
		assertEquals(List.of(new Line(Stream.STDOUT, "windows"), new Line(Stream.STDOUT, "  indented"), new Line(Stream.STDOUT, "")), lines);
	}
	
	@Test
	void consumerIsCalledWithThreadContextOfCreatingThread() throws InterruptedException {
		var contexts = new ArrayList<String>();
		FrameCallback callback;
		try (var ignored = CloseableThreadContext.put("container", "creator")) {
			callback = new FrameCallback((stream, line) -> contexts.add(ThreadContext.get("container")));
		}
		
		var stream = new Thread(() -> {
			callback.onNext(frame(StreamType.STDOUT, "line\npartial"));
			callback.onComplete();
		});
		stream.start();
		stream.join();
		
		assertEquals(List.of("creator", "creator"), contexts);
	}
	
	@Test
	void rawFrameIsRejected() {
		var callback = new FrameCallback((stream, line) -> {
			throw new AssertionError("unexpected line: " + line);
		});
		
		assertThrows(IllegalStateException.class, () -> callback.onNext(frame(StreamType.RAW, "tty output\n")));
	}
	
	@Test
	void craneOutputIsPassedToVolumeLogAsLines() throws Throwable {
		docker.createVolume(SOURCE_VOLUME, Map.of("file.txt", "salvage test content\n"));
		docker.createVolume(TARGET_VOLUME, Map.of());
		
		var volume = new SalvageVolume(SOURCE_VOLUME, new BackupMeta.VolumeMeta(SOURCE_VOLUME, Map.of(), "local", Map.of()));
		var crane = new SalvageCrane("test", TestDocker.CRANE_IMAGE, false, Map.of(
				"CRANE_OUTPUT", "first\nsecond",
				"CRANE_PARTIAL_OUTPUT", "partial",
				"CRANE_EXIT_CODE", "0"
		), Map.of(TARGET_VOLUME, "/target"), Integer.MAX_VALUE);
		var now = System.currentTimeMillis();
		var hostMeta = new BackupMeta.HostMeta(now, now, "salvage-test");
		var volumeLog = new RecordingVolumeLog(volume, crane);
		
		new SalvageVessel(docker.client(), volume, crane, hostMeta, volumeLog).start();
		docker.awaitCraneRemoval(CRANE_REMOVAL_TIMEOUT);
		
		assertEquals(List.of("first", "second", "partial"), volumeLog.lines);
	}
	
	@Test
	void commandWithOutputOnBothStreamsReturnsExitCode() throws Throwable {
		docker.createVolume(SOURCE_VOLUME, Map.of());
		var id = docker.startWorkload(WORKLOAD, SOURCE_VOLUME, Map.of());
		var container = new SalvageContainer(id, WORKLOAD, Optional.empty(), List.of(), SalvageContainer.ContainerAction.IGNORE, Optional.empty(), Optional.empty(),
				new ExitCodeBehaviour.FailIfNonZero());
		var command = new ContainerCommand(List.of("sh", "-c", "printf 'out one\\nout two\\nout partial'; printf 'err one\\nerr partial' >&2; exit 4"), "");
		
		try (var ignored = CloseableThreadContext.put("container", WORKLOAD)) {
			assertEquals(4, command.run(docker.client(), container));
		}
	}
	
	private static Frame frame(StreamType type, String payload) {
		return new Frame(type, payload.getBytes(StandardCharsets.UTF_8));
	}
}
