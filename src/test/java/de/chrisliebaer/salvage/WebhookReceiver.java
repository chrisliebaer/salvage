package de.chrisliebaer.salvage;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * HTTP server in the test JVM that records the webhooks of salvage. Salvage runs in the test JVM as well and sends the webhooks to the loopback interface.
 */
final class WebhookReceiver implements AutoCloseable {
	
	/**
	 * Time to wait for webhooks that exceed the expected number of webhooks. Salvage starts the delivery of all webhooks of a tide before the tide execution
	 * returns, so this time only covers the delivery.
	 */
	private static final Duration QUIET_PERIOD = Duration.ofMillis(500);
	
	enum Kind {
		TIDE_SUCCESS("/tide/success"),
		TIDE_FAILURE("/tide/failure"),
		VOLUME_SUCCESS("/volume/success"),
		VOLUME_FAILURE("/volume/failure");
		
		private final String path;
		
		Kind(String path) {
			this.path = path;
		}
		
		static Kind fromPath(String path) {
			for (var kind : values()) {
				if (kind.path.equals(path))
					return kind;
			}
			throw new IllegalArgumentException("unknown webhook path: " + path);
		}
	}
	
	/**
	 * Webhook as received from salvage.
	 *
	 * @param kind kind of the webhook, derived from the request path
	 * @param body discord webhook payload
	 */
	record Webhook(Kind kind, JsonObject body) {
		
		String title() {
			return embed().get("title").getAsString();
		}
		
		String description() {
			return embed().get("description").getAsString();
		}
		
		private JsonObject embed() {
			var embeds = body.getAsJsonArray("embeds");
			if (embeds.size() != 1)
				throw new IllegalStateException("expected exactly one embed in webhook payload: " + body);
			return embeds.get(0).getAsJsonObject();
		}
	}
	
	private final HttpServer server;
	private final LinkedBlockingQueue<Webhook> received = new LinkedBlockingQueue<>();
	
	/**
	 * Errors of rejected webhook requests. The HTTP server only logs exceptions of handlers, so {@link #awaitExactly} throws these errors as assertion errors.
	 */
	private final LinkedBlockingQueue<RuntimeException> rejected = new LinkedBlockingQueue<>();
	
	WebhookReceiver() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.start();
	}
	
	@Override
	public void close() {
		server.stop(0);
	}
	
	URI uri(Kind kind) {
		var address = server.getAddress();
		return URI.create("http://" + address.getHostString() + ":" + address.getPort() + kind.path);
	}
	
	/**
	 * Waits for the given number of webhooks and fails if salvage sends more webhooks than that.
	 *
	 * @param count expected number of webhooks
	 * @param timeout maximum time to wait for the expected webhooks
	 * @return the received webhooks in order of arrival
	 */
	List<Webhook> awaitExactly(int count, Duration timeout) throws InterruptedException {
		var deadline = System.nanoTime() + timeout.toNanos();
		var webhooks = new ArrayList<Webhook>();
		while (webhooks.size() < count) {
			var webhook = received.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			if (webhook == null)
				throw new AssertionError("expected " + count + " webhooks within " + timeout + " but received " + webhooks.size() + ": " + webhooks, rejected.peek());
			webhooks.add(webhook);
		}
		
		var excess = received.poll(QUIET_PERIOD.toNanos(), TimeUnit.NANOSECONDS);
		if (excess != null)
			throw new AssertionError("expected " + count + " webhooks but received more: " + webhooks + ", " + excess);
		return webhooks;
	}
	
	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			if (!"POST".equals(exchange.getRequestMethod()))
				throw new IllegalStateException("unexpected webhook method: " + exchange.getRequestMethod());
			
			var kind = Kind.fromPath(exchange.getRequestURI().getPath());
			var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			received.add(new Webhook(kind, JsonParser.parseString(body).getAsJsonObject()));
			exchange.sendResponseHeaders(204, -1);
		}
	}
}
