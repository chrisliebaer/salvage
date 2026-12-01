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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * HTTP server in the test JVM that records the webhooks of salvage. Salvage runs in the test JVM as well and sends the webhooks to the loopback interface.
 */
final class WebhookReceiver implements AutoCloseable {
	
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
	
	/**
	 * HTTP response of the receiver to a webhook.
	 *
	 * @param status HTTP status code
	 * @param body response body, empty for no body
	 */
	record Response(int status, String body) {}
	
	private static final Response NO_CONTENT = new Response(204, "");
	
	private final HttpServer server;
	private final Map<Kind, Response> responses = new ConcurrentHashMap<>();
	private final LinkedBlockingQueue<Webhook> received = new LinkedBlockingQueue<>();
	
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
	 * Configures the response to all following webhooks of the given kind. Without configuration, the receiver answers with {@code 204 No Content}.
	 */
	void respond(Kind kind, Response response) {
		responses.put(kind, response);
	}
	
	/**
	 * Waits for the given number of webhooks.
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
		
		return webhooks;
	}
	
	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			if (!"POST".equals(exchange.getRequestMethod()))
				throw new IllegalStateException("unexpected webhook method: " + exchange.getRequestMethod());
			
			var kind = Kind.fromPath(exchange.getRequestURI().getPath());
			var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			received.add(new Webhook(kind, JsonParser.parseString(body).getAsJsonObject()));
			
			var response = responses.getOrDefault(kind, NO_CONTENT);
			var responseBody = response.body().getBytes(StandardCharsets.UTF_8);
			if (responseBody.length == 0) {
				exchange.sendResponseHeaders(response.status(), -1);
			} else {
				exchange.sendResponseHeaders(response.status(), responseBody.length);
				exchange.getResponseBody().write(responseBody);
			}
		}
	}
}
