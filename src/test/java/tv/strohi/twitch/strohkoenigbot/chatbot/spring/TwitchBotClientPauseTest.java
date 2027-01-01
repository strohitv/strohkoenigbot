package tv.strohi.twitch.strohkoenigbot.chatbot.spring;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pausing the stream time (OBS calls /bot/trigger-pause and /bot/trigger-unpause). Same settings as
 * StrohkoenigbotStartupTest, so Spring reuses its context.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:derby:memory:startupTest;create=true",
	"spring.liquibase.url=jdbc:derby:memory:startupTest;create=true",
	"strohkoenigbot.scheduling.enabled=false",
	"derby.stream.error.field=java.lang.System.err"
})
class TwitchBotClientPauseTest {
	private static final String PAUSE_CONFIG = "TwitchBotClient_pause";

	@Autowired
	private TwitchBotClient twitchBotClient;

	@Autowired
	private ConfigurationRepository configurationRepository;

	@BeforeEach
	@AfterEach
	void removePauses() {
		configurationRepository.deleteAll(configurationRepository.findAllByConfigName(PAUSE_CONFIG));
	}

	@Test
	void pausesAndResumes() {
		twitchBotClient.triggerPause();

		var pauses = twitchBotClient.getPauses();
		assertEquals(1, pauses.size());
		assertNull(pauses.get(0)[1], "pause is open");

		twitchBotClient.triggerUnpause();

		pauses = twitchBotClient.getPauses();
		assertEquals(1, pauses.size());
		assertNotNull(pauses.get(0)[1], "pause is closed");
		assertFalse(pauses.get(0)[1].isBefore(pauses.get(0)[0]));
	}

	@Test
	void ignoresRepeatedPauseAndUnpause() {
		twitchBotClient.triggerPause();
		twitchBotClient.triggerPause();
		assertEquals(1, twitchBotClient.getPauses().size(), "a second pause click must not open a second pause");

		twitchBotClient.triggerUnpause();
		var closed = twitchBotClient.getPauses().get(0);
		twitchBotClient.triggerUnpause();
		assertArrayEquals(closed, twitchBotClient.getPauses().get(0), "a second unpause must not change the pause");

		twitchBotClient.triggerPause();
		assertEquals(2, twitchBotClient.getPauses().size(), "a new pause after the first one ended");
		assertEquals(1, twitchBotClient.getPauses().stream().filter(p -> p[1] == null).count());
	}

	@Test
	void closesOpenPauseEvenWhenItIsNotTheLastEntry() {
		var now = Instant.now();
		// the open pause is saved before a closed one, so it isn't the last entry the database returns
		savePause(String.format("%d", now.minusSeconds(60).toEpochMilli()));
		savePause(String.format("%d;%d", now.minusSeconds(600).toEpochMilli(), now.minusSeconds(500).toEpochMilli()));

		twitchBotClient.triggerUnpause();

		assertTrue(twitchBotClient.getPauses().stream().allMatch(p -> p[1] != null), "no pause may stay open");
	}

	@Test
	void closesSeveralOpenPausesWithoutOverlap() {
		var now = Instant.now();
		var earliest = now.minusSeconds(120);
		var later = now.minusSeconds(60);
		savePause(String.format("%d", later.toEpochMilli()));
		savePause(String.format("%d", earliest.toEpochMilli()));

		twitchBotClient.triggerUnpause();

		var total = twitchBotClient.getPauses().stream()
			.map(p -> Duration.between(p[0], p[1]))
			.reduce(Duration.ZERO, Duration::plus);
		var sinceEarliest = Duration.between(earliest, Instant.now());

		assertTrue(total.compareTo(sinceEarliest) <= 0, "pause time is only counted once: " + total + " vs " + sinceEarliest);
		assertTrue(total.compareTo(Duration.ofSeconds(119)) >= 0, "the earliest pause lasts until now");
	}

	@Test
	void recognizesTheRestoredStream() {
		var start = Instant.parse("2027-01-01T18:00:00.123Z");

		assertTrue(TwitchBotClient.isSameStreamStart(String.format("%d", start.toEpochMilli()), start));
		assertFalse(TwitchBotClient.isSameStreamStart(String.format("%d", start.toEpochMilli()), start.plusMillis(1)));
		assertFalse(TwitchBotClient.isSameStreamStart(null, start));
		assertFalse(TwitchBotClient.isSameStreamStart("not a number", start));
		assertFalse(TwitchBotClient.isSameStreamStart(String.format("%d", start.toEpochMilli()), null));
	}

	private void savePause(String value) {
		configurationRepository.save(Configuration.builder().configName(PAUSE_CONFIG).configValue(value).build());
	}
}
