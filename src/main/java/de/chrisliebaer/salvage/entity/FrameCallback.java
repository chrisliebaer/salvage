package de.chrisliebaer.salvage.entity;

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.ThreadContext;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Callback handler for consuming the output of a container or exec as lines. Allows to perform blocking operations on the started execution.
 * <p>
 * Docker frames do not align with lines, so this class buffers the output of each stream until a line is complete. Remaining partial lines are passed to the consumer
 * when the stream ends.
 */
public class FrameCallback implements ResultCallback<Frame> {
	
	private static final Duration START_TIMEOUT = Duration.ofMinutes(5);
	
	/**
	 * Output stream of a container or exec.
	 */
	public enum Stream {
		STDOUT,
		STDERR
	}
	
	/**
	 * Consumer of the output lines of a container or exec.
	 */
	@FunctionalInterface
	public interface LineConsumer {
		
		/**
		 * @param stream stream that the line was written to
		 * @param line   line without line terminator
		 */
		void accept(Stream stream, String line);
	}
	
	private final LineConsumer consumer;
	
	/**
	 * Thread context of the thread that creates the callback. docker-java calls the callback on a separate thread, so the consumer is called with this context.
	 */
	private final Map<String, String> threadContext = ThreadContext.getImmutableContext();
	private final CountDownLatch startedLatch = new CountDownLatch(1);
	private final CountDownLatch countDownLatch = new CountDownLatch(1);
	
	/**
	 * Bytes of the incomplete line of each stream. Lines are decoded only once they are complete, since a frame can end within a multibyte character.
	 */
	private final Map<Stream, ByteArrayOutputStream> partialLines = new EnumMap<>(Map.of(
			Stream.STDOUT, new ByteArrayOutputStream(),
			Stream.STDERR, new ByteArrayOutputStream()
	));
	
	private Closeable closeable;
	private volatile Throwable error;
	
	public FrameCallback(LineConsumer consumer) {
		this.consumer = consumer;
	}
	
	@Override
	public void onStart(Closeable closeable) {
		this.closeable = closeable;
		startedLatch.countDown();
	}
	
	@Override
	public synchronized void onNext(Frame frame) {
		var stream = switch (frame.getStreamType()) {
			case STDOUT -> Stream.STDOUT;
			case STDERR -> Stream.STDERR;
			default -> throw new IllegalStateException("unexpected stream type " + frame.getStreamType() + " in frame: " + frame);
		};
		
		var partialLine = partialLines.get(stream);
		for (byte b : frame.getPayload()) {
			if (b == '\n') {
				emit(stream, partialLine);
			} else {
				partialLine.write(b);
			}
		}
	}
	
	@Override
	public synchronized void onError(Throwable throwable) {
		error = throwable;
		emitPartialLines();
		startedLatch.countDown();
		countDownLatch.countDown();
	}
	
	@Override
	public synchronized void onComplete() {
		emitPartialLines();
		countDownLatch.countDown();
	}
	
	@Override
	public void close() throws IOException {
		closeable.close();
	}
	
	/**
	 * Blocks until the docker daemon has started the response of the request. Output that is written before the response starts is not part of the response, so an
	 * attached container must only be started after this method returns.
	 */
	public void awaitStarted() throws Throwable {
		if (!startedLatch.await(START_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS))
			throw new IllegalStateException("failed to connect to the output of the container within " + START_TIMEOUT.toMinutes() + " minutes");
		
		if (error != null) {
			throw error;
		}
	}
	
	public void join() throws Throwable {
		countDownLatch.await();
		
		if (error != null) {
			throw error;
		}
	}
	
	private void emitPartialLines() {
		for (var entry : partialLines.entrySet()) {
			if (entry.getValue().size() > 0)
				emit(entry.getKey(), entry.getValue());
		}
	}
	
	/**
	 * Passes the buffered line to the consumer and clears the buffer. A trailing carriage return of a CRLF line terminator is removed.
	 */
	private void emit(Stream stream, ByteArrayOutputStream partialLine) {
		var line = partialLine.toString(StandardCharsets.UTF_8);
		partialLine.reset();
		if (line.endsWith("\r"))
			line = line.substring(0, line.length() - 1);
		try (var ignored = CloseableThreadContext.putAll(threadContext)) {
			consumer.accept(stream, line);
		}
	}
}
