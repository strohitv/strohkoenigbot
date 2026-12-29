package tv.strohi.twitch.strohkoenigbot.infrastructure.resources;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;

/**
 * Opens remote resources with timeouts. Without them a hanging server blocks the caller forever,
 * e.g. a stream overlay job that downloads images inside its database transaction.
 */
final class RemoteStreams {
	static final int CONNECT_TIMEOUT_MILLIS = 10_000;
	static final int READ_TIMEOUT_MILLIS = 30_000;

	private RemoteStreams() {
	}

	static InputStream open(String url) throws IOException {
		var connection = new URL(url).openConnection();
		connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
		connection.setReadTimeout(READ_TIMEOUT_MILLIS);
		return connection.getInputStream();
	}
}
