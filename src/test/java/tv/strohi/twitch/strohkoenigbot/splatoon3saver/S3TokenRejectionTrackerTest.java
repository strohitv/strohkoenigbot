package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class S3TokenRejectionTrackerTest {
	private static final Instant NOW = Instant.parse("2027-01-02T18:00:00Z");

	private final S3TokenRejectionTracker tracker = new S3TokenRejectionTracker(Duration.ofMinutes(5));

	@Test
	void reportsOnlyTheFirstRejection() {
		assertTrue(tracker.onRejected("old", NOW), "first 401 is worth a message");
		assertFalse(tracker.onRejected("old", NOW.plusSeconds(10)), "the following ones only go to the log");
		assertFalse(tracker.onRejected("old", NOW.plusSeconds(400)));
	}

	@Test
	void pausesTheRejectedTokenForAWhile() {
		tracker.onRejected("old", NOW);

		assertTrue(tracker.isPaused("old", NOW.plusSeconds(60)));
		assertFalse(tracker.isPaused("old", NOW.plusSeconds(300)), "tried again after the pause");
		assertFalse(tracker.isPaused("new", NOW.plusSeconds(60)), "new tokens are never paused");
		assertFalse(tracker.isPaused(null, NOW.plusSeconds(60)));
	}

	@Test
	void reportsOnceWhenRequestsWorkAgain() {
		assertFalse(tracker.onAccepted("old"), "nothing to report without a rejection");

		tracker.onRejected("old", NOW);

		assertTrue(tracker.onAccepted("new"), "first working request after a reported rejection");
		assertFalse(tracker.onAccepted("new"));
		assertTrue(tracker.onRejected("new", NOW.plusSeconds(3600)), "a later rejection is reported again");
	}

	@Test
	void unpausesTheTokenOnceItWorksAgain() {
		tracker.onRejected("token", NOW);
		tracker.onAccepted("token");

		assertFalse(tracker.isPaused("token", NOW.plusSeconds(60)));
	}
}
