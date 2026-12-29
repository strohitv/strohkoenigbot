package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.S3FailedGameStore.GameKind;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.BattleResult;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Battles and shifts get sorted by their played time. A game without one has to be treated as a
 * failed game, otherwise the sorting throws and stops the whole import.
 */
class S3DownloaderGameDetailCheckTest {
	private static final ObjectMapper MAPPER = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	@Test
	void acceptsBattleAndShiftWithPlayedTime() {
		assertDoesNotThrow(() -> S3Downloader.checkGameDetail(GameKind.VS_BATTLE, "battle",
			parse("{\"data\":{\"vsHistoryDetail\":{\"id\":\"battle\",\"playedTime\":\"2026-12-29T12:00:00Z\"}}}")));
		assertDoesNotThrow(() -> S3Downloader.checkGameDetail(GameKind.SALMON_RUN_SHIFT, "shift",
			parse("{\"data\":{\"coopHistoryDetail\":{\"id\":\"shift\",\"playedTime\":\"2026-12-29T12:00:00Z\"}}}")));
	}

	@Test
	void rejectsMissingOrInvalidPlayedTime() {
		var missing = assertThrows(IllegalStateException.class, () -> S3Downloader.checkGameDetail(GameKind.VS_BATTLE, "battle",
			parse("{\"data\":{\"vsHistoryDetail\":{\"id\":\"battle\"}}}")));
		assertTrue(missing.getMessage().contains("no valid played time"));

		assertThrows(IllegalStateException.class, () -> S3Downloader.checkGameDetail(GameKind.SALMON_RUN_SHIFT, "shift",
			parse("{\"data\":{\"coopHistoryDetail\":{\"id\":\"shift\",\"playedTime\":\"yesterday\"}}}")));
	}

	@Test
	void rejectsMissingDetail() {
		assertThrows(IllegalStateException.class, () -> S3Downloader.checkGameDetail(GameKind.VS_BATTLE, "battle", null));
		assertThrows(IllegalStateException.class, () -> S3Downloader.checkGameDetail(GameKind.VS_BATTLE, "battle", parse("{\"errors\":[]}")));

		// a shift detail is not a battle detail
		assertThrows(IllegalStateException.class, () -> S3Downloader.checkGameDetail(GameKind.VS_BATTLE, "shift",
			parse("{\"data\":{\"coopHistoryDetail\":{\"id\":\"shift\",\"playedTime\":\"2026-12-29T12:00:00Z\"}}}")));
	}

	private static BattleResult parse(String json) {
		try {
			return MAPPER.readValue(json, BattleResult.class);
		} catch (Exception e) {
			throw new IllegalArgumentException(e);
		}
	}
}
