package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import java.time.Duration;
import java.time.Instant;

/**
 * Remembers that SplatNet 3 rejected the tokens (401). While they're rejected, every job's requests fail
 * until new tokens arrive, so:
 * - only the first rejection and the first working request afterwards are worth a Discord message
 * - requests with the rejected bullet token are paused for a while instead of being sent every few seconds
 */
final class S3TokenRejectionTracker {
	private final Duration pause;

	private String rejectedBulletToken = null;
	private Instant retryRejectedTokenAt = Instant.MIN;
	private boolean rejectionReported = false;

	S3TokenRejectionTracker(Duration pause) {
		this.pause = pause;
	}

	Duration getPause() {
		return pause;
	}

	/**
	 * @return true if requests with this bullet token should not be sent right now
	 */
	synchronized boolean isPaused(String bulletToken, Instant now) {
		return bulletToken != null && bulletToken.equals(rejectedBulletToken) && now.isBefore(retryRejectedTokenAt);
	}

	/**
	 * @return true if this is the first rejection since requests last worked, i.e. worth a message
	 */
	synchronized boolean onRejected(String bulletToken, Instant now) {
		rejectedBulletToken = bulletToken;
		retryRejectedTokenAt = now.plus(pause);

		if (rejectionReported) {
			return false;
		}

		rejectionReported = true;
		return true;
	}

	/**
	 * @return true if requests work again after a reported rejection, i.e. worth a message
	 */
	synchronized boolean onAccepted(String bulletToken) {
		if (bulletToken != null && bulletToken.equals(rejectedBulletToken)) {
			rejectedBulletToken = null;
		}

		if (!rejectionReported) {
			return false;
		}

		rejectionReported = false;
		return true;
	}
}
