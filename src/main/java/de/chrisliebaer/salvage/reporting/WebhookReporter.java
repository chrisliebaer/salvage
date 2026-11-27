package de.chrisliebaer.salvage.reporting;

import de.chrisliebaer.salvage.SalvageMain;
import de.chrisliebaer.salvage.entity.ReportingUrlStore;
import de.chrisliebaer.salvage.entity.SalvageCrane;
import de.chrisliebaer.salvage.entity.SalvageTide;
import de.chrisliebaer.salvage.entity.SalvageVolume;
import lombok.extern.log4j.Log4j2;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.ThreadContext;
import org.apache.logging.log4j.core.lookup.StrSubstitutor;
import org.codehaus.plexus.util.IOUtil;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

@Log4j2
public class WebhookReporter implements CaptainHook {
	
	private static final String AVATAR_URL = "https://raw.githubusercontent.com/chrisliebaer/salvage/master/logo.png";
	private static final int MAX_EXCEPTION_LENGTH = 3000;
	
	/**
	 * Maximum length of the description of a discord embed.
	 */
	private static final int DISCORD_DESCRIPTION_LIMIT = 4096;
	
	/**
	 * Maximum length of a field value of a discord embed.
	 */
	private static final int DISCORD_FIELD_VALUE_LIMIT = 1024;
	
	/**
	 * Maximum length of the text that a template adds to a substituted value in the description.
	 */
	private static final int DESCRIPTION_TEMPLATE_TEXT_LIMIT = 100;
	
	/**
	 * Maximum time from sending a webhook request until the response headers arrive.
	 */
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
	
	private static final String TEMPLATE_VOLUME_SUCCESS;
	private static final String TEMPLATE_VOLUME_FAILURE;
	private static final String TEMPLATE_TIDE_SUCCESS;
	private static final String TEMPLATE_TIDE_FAILURE;
	private static final String TEMPLATE_TIDE_FAILURE_WITH_VOLUMES;
	
	static {
		try {
			var cl = WebhookReporter.class.getClassLoader();
			TEMPLATE_VOLUME_SUCCESS = IOUtil.toString(cl.getResourceAsStream("report-templates/discordVolumeSuccess.json"));
			TEMPLATE_VOLUME_FAILURE = IOUtil.toString(cl.getResourceAsStream("report-templates/discordVolumeFailure.json"));
			TEMPLATE_TIDE_SUCCESS = IOUtil.toString(cl.getResourceAsStream("report-templates/discordTideSuccess.json"));
			TEMPLATE_TIDE_FAILURE = IOUtil.toString(cl.getResourceAsStream("report-templates/discordTideFailure.json"));
			TEMPLATE_TIDE_FAILURE_WITH_VOLUMES = IOUtil.toString(cl.getResourceAsStream("report-templates/discordTideFailureWithVolumes.json"));
		} catch (IOException e) {
			throw new RuntimeException("Failed to load report templates", e);
		}
	}
	
	
	private final ReportingUrlStore store;
	private final String host;
	private final HttpClient client;
	
	
	public WebhookReporter(ReportingUrlStore store, String host, HttpClient client) {
		this.store = store;
		this.host = host;
		this.client = client;
	}
	
	private Map<String, String> defaultMap() {
		var map = new HashMap<String, String>();
		map.put("host", host);
		map.put("avatar", AVATAR_URL);
		return map;
	}
	
	@Override
	public void reportVolumeSuccess(SalvageVolume volume, SalvageCrane crane, Duration duration) {
		store.volumeSuccess().ifPresent(uri -> {
			var map = defaultMap();
			map.put("volume", volume.name());
			map.put("crane", crane.name());
			map.put("duration", SalvageMain.formatDuration(duration));
			
			send(map, uri, TEMPLATE_VOLUME_SUCCESS, "backup success of volume '" + volume.name() + "'");
		});
	}
	
	@Override
	public void reportVolumeFailure(SalvageVolume volume, SalvageCrane crane, String message, Duration duration) {
		store.volumeFailure().ifPresent(uri -> {
			var map = defaultMap();
			map.put("volume", volume.name());
			map.put("crane", crane.name());
			map.put("duration", SalvageMain.formatDuration(duration));
			map.put("exception", abbreviateStart(message, MAX_EXCEPTION_LENGTH));
			
			send(map, uri, TEMPLATE_VOLUME_FAILURE, "backup failure of volume '" + volume.name() + "'");
		});
	}
	
	
	@Override
	public void reportTideSuccess(SalvageTide tide, Collection<SalvageVolume> volumes, Duration duration) {
		store.tideSuccess().ifPresent(uri -> {
			var map = defaultMap();
			map.put("tide", tide.name());
			map.put("volumes", formatVolumes(volumes, DISCORD_DESCRIPTION_LIMIT - DESCRIPTION_TEMPLATE_TEXT_LIMIT));
			map.put("duration", SalvageMain.formatDuration(duration));
			
			send(map, uri, TEMPLATE_TIDE_SUCCESS, "success of tide '" + tide.name() + "'");
		});
	}
	
	@Override
	public void reportTideFailure(SalvageTide tide, String message, Duration duration) {
		store.tideFailure().ifPresent(uri -> {
			var map = defaultMap();
			map.put("tide", tide.name());
			map.put("duration", SalvageMain.formatDuration(duration));
			map.put("exception", StringUtils.abbreviate(message, MAX_EXCEPTION_LENGTH));
			
			send(map, uri, TEMPLATE_TIDE_FAILURE, "failure of tide '" + tide.name() + "'");
		});
	}
	
	@Override
	public void reportTideFailure(SalvageTide tide, Collection<SalvageVolume> success, Collection<SalvageVolume> failure, String message, Duration duration) {
		store.tideFailure().ifPresent(uri -> {
			var map = defaultMap();
			map.put("tide", tide.name());
			map.put("duration", SalvageMain.formatDuration(duration));
			map.put("exception", StringUtils.abbreviate(message, MAX_EXCEPTION_LENGTH));
			
			if (success.isEmpty()) {
				map.put("success", "None");
			} else {
				map.put("success", formatVolumes(success, DISCORD_FIELD_VALUE_LIMIT));
			}
			
			if (failure.isEmpty()) {
				map.put("failure", "None");
			} else {
				map.put("failure", formatVolumes(failure, DISCORD_FIELD_VALUE_LIMIT));
			}
			
			send(map, uri, TEMPLATE_TIDE_FAILURE_WITH_VOLUMES, "failure of tide '" + tide.name() + "'");
		});
		
	}
	
	/**
	 * Abbreviates the given text to the given length by removing characters from the start.
	 */
	private static String abbreviateStart(String text, int maxLength) {
		var marker = "...";
		if (text.length() <= maxLength)
			return text;
		return marker + text.substring(text.length() - maxLength + marker.length());
	}
	
	/**
	 * Formats the names of the given volumes as a list with at most the given length. The list ends with the number of omitted volumes if the names of all volumes
	 * exceed the length.
	 */
	private static String formatVolumes(Collection<SalvageVolume> volumes, int maxLength) {
		var names = volumes.stream().map(v -> "`" + v.name() + "`").toList();
		var all = String.join(", ", names);
		if (all.length() <= maxLength)
			return all;
		
		var omittedReserve = (", " + names.size() + " more").length();
		var shown = new ArrayList<String>();
		var length = 0;
		for (var name : names) {
			length += (shown.isEmpty() ? 0 : ", ".length()) + name.length();
			if (length + omittedReserve > maxLength)
				break;
			shown.add(name);
		}
		shown.add((names.size() - shown.size()) + " more");
		return String.join(", ", shown);
	}
	
	/**
	 * Sends the webhook and logs the result of the delivery.
	 *
	 * @param subject reported event for log messages
	 */
	private void send(Map<String, String> map, URI url, String template, String subject) {
		HttpRequest req;
		if (store.method() == ReportingUrlStore.Method.GET) {
			req = HttpRequest.newBuilder(url)
					.timeout(REQUEST_TIMEOUT)
					.GET()
					.build();
		} else {
			map.replaceAll((k, v) -> StringEscapeUtils.escapeJson(v));
			StrSubstitutor sub = new StrSubstitutor(map);
			var body = sub.replace(template);
			req = HttpRequest.newBuilder(url)
					.timeout(REQUEST_TIMEOUT)
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(body))
					.build();
		}
		
		// the response is handled on a thread of the http client, which does not carry the thread context of the reporting thread
		var context = ThreadContext.getImmutableContext();
		client.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((response, e) -> {
			try (var ignored = CloseableThreadContext.putAll(context)) {
				if (e != null)
					log.error("failed to send webhook for {}", subject, e);
				else if (response.statusCode() < 200 || response.statusCode() >= 300)
					log.error("webhook for {} was rejected with status {} and response body: {}", subject, response.statusCode(), response.body());
				else
					log.debug("delivered webhook for {} with status {}", subject, response.statusCode());
			}
		});
	}
}
