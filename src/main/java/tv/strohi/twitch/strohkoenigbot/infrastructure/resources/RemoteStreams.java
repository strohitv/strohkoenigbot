package tv.strohi.twitch.strohkoenigbot.infrastructure.resources;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;

/**
 * Opens remote resources with timeouts. Without them a hanging server blocks the caller forever,
 * e.g. a scheduled job (and all jobs after it in the same scheduler loop) or a Discord command.
 */
public final class RemoteStreams {
	public static final int CONNECT_TIMEOUT_MILLIS = 10_000;
	public static final int READ_TIMEOUT_MILLIS = 30_000;

	private RemoteStreams() {
	}

	public static InputStream open(String url) throws IOException {
		var connection = new URL(url).openConnection();
		connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
		connection.setReadTimeout(READ_TIMEOUT_MILLIS);
		return connection.getInputStream();
	}
}
