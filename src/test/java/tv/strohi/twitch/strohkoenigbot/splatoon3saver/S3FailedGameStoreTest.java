package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.S3FailedGameStore.FailedGame;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.S3FailedGameStore.GameKind;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class S3FailedGameStoreTest {
	// real api ids are base64 and can contain '/', '+' and '='
	private static final String BATTLE_ID = "VnNIaXN0b3J5RGV0YWlsLXUtYTpSRUNFTlQ6MjAyNi0xMi0yOVQxMjowMDowMFo/+abc=";
	private static final String SHIFT_ID = "Q29vcEhpc3RvcnlEZXRhaWwtdS1hOjIwMjYxMjI5VDEyMDAwMA==";

	@TempDir
	Path tempDir;

	private Path directory;
	private S3FailedGameStore store;

	@BeforeEach
	void setUp() {
		directory = tempDir.resolve("failed-imports");
		store = new S3FailedGameStore(directory);
	}

	@Test
	void savesFailedGameWithItsJson() throws IOException {
		store.recordFailure(GameKind.VS_BATTLE, BATTLE_ID, 1, "{\"data\":{}}", null, new IllegalStateException("broken"));

		var game = store.find(BATTLE_ID).orElseThrow();
		assertEquals(GameKind.VS_BATTLE, game.getKind());
		assertEquals(BATTLE_ID, game.getApiId());
		assertEquals(1, game.getAccountId());
		assertEquals(1, game.getFailCount());
		assertEquals("{\"data\":{}}", game.getJson());
		assertEquals("IllegalStateException: broken", game.getLastError());
		assertNotNull(game.getFirstFailedAt());

		try (var files = Files.list(directory)) {
			var fileNames = files.map(f -> f.getFileName().toString()).collect(Collectors.toList());
			assertEquals(1, fileNames.size(), "exactly one file, no leftover temp file");
			assertTrue(fileNames.get(0).endsWith(".json"));
		}
	}

	@Test
	void updatesExistingGameAndKeepsJsonAndFirstFailure() throws IOException {
		var first = store.recordFailure(GameKind.SALMON_RUN_SHIFT, SHIFT_ID, 1, "{\"saved\":true}", "{\"rotation\":true}", new RuntimeException("first"));

		var second = store.recordFailure(GameKind.SALMON_RUN_SHIFT, SHIFT_ID, 1, null, null, new RuntimeException("second"));

		assertEquals(2, second.getFailCount());
		assertEquals("{\"saved\":true}", second.getJson(), "a failed load must not drop the saved json");
		assertEquals("{\"rotation\":true}", second.getRotationJson(), "a failed load must not drop the saved rotation");
		assertEquals("{\"rotation\":true}", store.find(SHIFT_ID).orElseThrow().getRotationJson());
		assertEquals(first.getFirstFailedAt(), second.getFirstFailedAt());
		assertEquals("RuntimeException: second", second.getLastError());
		assertEquals(1, store.count());
	}

	@Test
	void listsAndRemovesGames() throws IOException {
		store.recordFailure(GameKind.VS_BATTLE, BATTLE_ID, 1, null, null, new RuntimeException("a"));
		store.recordFailure(GameKind.SALMON_RUN_SHIFT, SHIFT_ID, 1, null, null, new RuntimeException("b"));

		assertEquals(Set.of(BATTLE_ID, SHIFT_ID), store.findAll().stream().map(FailedGame::getApiId).collect(Collectors.toSet()));

		assertTrue(store.remove(BATTLE_ID));
		assertFalse(store.remove(BATTLE_ID));
		assertEquals(Optional.empty(), store.find(BATTLE_ID));
		assertEquals(1, store.count());
	}

	@Test
	void returnsNothingWhenDirectoryDoesNotExist() {
		assertEquals(List.of(), store.findAll());
		assertEquals(0, store.count());
	}

	@Test
	void summaryListsOnlyTheFirstGamesAndExplainsTheCommand() {
		var games = new ArrayList<FailedGame>();
		for (int i = 0; i < 7; i++) {
			games.add(FailedGame.builder()
				.kind(GameKind.SALMON_RUN_SHIFT)
				.apiId("shift-" + i)
				.failCount(3)
				.lastError("NoSuchElementException: No value present\nwith `backticks`")
				.build());
		}

		var summary = S3FailedGameStore.formatSummary(games);

		assertTrue(summary.startsWith("## 7 games could not be imported"));
		assertTrue(summary.contains("salmon run shift `shift-4`"));
		assertFalse(summary.contains("shift-5"));
		assertTrue(summary.contains("... and **2** more"));
		assertTrue(summary.contains("`!failed games reimport`"));
		assertFalse(summary.contains("\nwith"), "errors are kept on one line");
		assertTrue(summary.length() < 2000, "fits into one Discord message");
	}
}
