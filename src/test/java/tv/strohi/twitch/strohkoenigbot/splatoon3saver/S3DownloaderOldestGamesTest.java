package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.BattleResults;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class S3DownloaderOldestGamesTest {
	private static final Instant NOW = Instant.parse("2026-12-29T20:00:00Z");

	@Test
	void picksTheGamesWithTheOldestPlayedTime() {
		// shuffled on purpose: the played time decides, not the position
		var games = new ArrayList<BattleResults.HistoryGroupMatch>();
		for (int minutesAgo : List.of(5, 50, 1, 30, 40, 10, 45, 20, 35, 15, 25)) {
			games.add(game("game-" + minutesAgo, NOW.minus(minutesAgo, ChronoUnit.MINUTES).toString()));
		}

		var oldest = S3Downloader.findOldestGameIds(games, 3);

		assertEquals(Set.of("game-50", "game-45", "game-40"), oldest);
	}

	@Test
	void usesTheEndOfTheListWhenAPlayedTimeIsMissing() {
		// SplatNet lists the newest game first
		var games = IntStream.range(0, 12)
			.mapToObj(i -> game("game-" + i, i == 3 ? null : NOW.minus(i, ChronoUnit.MINUTES).toString()))
			.collect(Collectors.toList());

		var oldest = S3Downloader.findOldestGameIds(games, 10);

		assertEquals(IntStream.range(2, 12).mapToObj(i -> "game-" + i).collect(Collectors.toSet()), oldest);
	}

	@Test
	void returnsAllGamesOfAShortList() {
		var games = List.of(game("a", NOW.toString()), game("b", "not a timestamp"));

		assertEquals(Set.of("a", "b"), S3Downloader.findOldestGameIds(games, 10));
	}

	@Test
	void returnsNothingForAnEmptyList() {
		assertEquals(Set.of(), S3Downloader.findOldestGameIds(List.of(), 10));
	}

	private static BattleResults.HistoryGroupMatch game(String id, String playedTime) {
		var game = new BattleResults.HistoryGroupMatch();
		game.setId(id);
		game.setPlayedTime(playedTime);
		return game;
	}
}
