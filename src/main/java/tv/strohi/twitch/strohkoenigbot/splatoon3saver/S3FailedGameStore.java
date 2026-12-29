package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Keeps battles and Salmon Run shifts that could not be imported on disk, so they are not lost once
 * SplatNet stops listing them. One JSON file per game in {@code game-results/failed-imports}.
 */
@Component
@Log4j2
public class S3FailedGameStore {
	private static final Path DEFAULT_DIRECTORY = Path.of("game-results", "failed-imports");
	private static final int MAX_GAMES_IN_SUMMARY = 5;

	private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
	private final Path directory;

	@Autowired
	public S3FailedGameStore() {
		this(DEFAULT_DIRECTORY);
	}

	S3FailedGameStore(Path directory) {
		this.directory = directory;
	}

	/**
	 * Saves the game, or updates the saved one: keeps the first failure time and an already saved
	 * json if this attempt could not load one.
	 *
	 * @param json         the game detail response from SplatNet, or null if it could not be loaded
	 * @param rotationJson Salmon Run only: the history group the shift was listed in, used to recreate
	 *                     its rotation on reimport. Null for battles or if unknown.
	 */
	public synchronized FailedGame recordFailure(GameKind kind, String apiId, long accountId, String json, String rotationJson, Exception error) throws IOException {
		var now = Instant.now();
		var existing = find(apiId);

		var game = existing
			.map(saved -> saved.toBuilder()
				.lastFailedAt(now)
				.failCount(saved.getFailCount() + 1)
				.lastError(describe(error))
				.json(json != null ? json : saved.getJson())
				.rotationJson(rotationJson != null ? rotationJson : saved.getRotationJson())
				.build())
			.orElseGet(() -> FailedGame.builder()
				.kind(kind)
				.apiId(apiId)
				.accountId(accountId)
				.firstFailedAt(now)
				.lastFailedAt(now)
				.failCount(1)
				.lastError(describe(error))
				.json(json)
				.rotationJson(rotationJson)
				.build());

		write(game);
		return game;
	}

	public synchronized Optional<FailedGame> find(String apiId) {
		var file = fileFor(apiId);
		if (!Files.exists(file)) {
			return Optional.empty();
		}

		try {
			return Optional.of(objectMapper.readValue(file.toFile(), FailedGame.class));
		} catch (IOException e) {
			log.error("could not read failed game file '{}'", file, e);
			return Optional.empty();
		}
	}

	/**
	 * @return all saved games, oldest failure first. Unreadable files are skipped and logged.
	 */
	public synchronized List<FailedGame> findAll() {
		if (!Files.isDirectory(directory)) {
			return List.of();
		}

		var games = new ArrayList<FailedGame>();
		try (var files = Files.list(directory)) {
			for (var file : files.filter(f -> f.getFileName().toString().endsWith(".json")).collect(Collectors.toList())) {
				try {
					games.add(objectMapper.readValue(file.toFile(), FailedGame.class));
				} catch (IOException e) {
					log.error("could not read failed game file '{}'", file, e);
				}
			}
		} catch (IOException e) {
			log.error("could not list failed games in '{}'", directory, e);
		}

		games.sort(Comparator.comparing(FailedGame::getFirstFailedAt, Comparator.nullsLast(Comparator.naturalOrder())));
		return games;
	}

	public int count() {
		return findAll().size();
	}

	/**
	 * @return true if a saved game was removed
	 */
	public synchronized boolean remove(String apiId) {
		try {
			return Files.deleteIfExists(fileFor(apiId));
		} catch (IOException e) {
			log.error("could not delete failed game '{}'", apiId, e);
			return false;
		}
	}

	private void write(FailedGame game) throws IOException {
		Files.createDirectories(directory);

		// write to a temporary file first, so a crash can't leave a half-written file behind
		var file = fileFor(game.getApiId());
		var tempFile = Files.createTempFile(directory, "failed-game", ".tmp");
		try {
			Files.write(tempFile, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(game));
			Files.move(tempFile, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	private Path fileFor(String apiId) {
		// api ids are base64 and can contain '/', so derive a safe file name from them
		return directory.resolve(UUID.nameUUIDFromBytes(apiId.getBytes(StandardCharsets.UTF_8)) + ".json");
	}

	/**
	 * Short Discord message listing the given games (only the first few, to stay below Discord's
	 * message length limit).
	 */
	public static String formatSummary(List<FailedGame> games) {
		var builder = new StringBuilder(String.format("## %d game%s could not be imported", games.size(), games.size() == 1 ? "" : "s"))
			.append("\nThey are saved to disk, so they don't get lost when SplatNet stops listing them.");

		games.stream()
			.limit(MAX_GAMES_IN_SUMMARY)
			.forEach(game -> builder.append(String.format("\n- %s `%s`: failed **%d** time%s, last error: `%s`",
				game.getKind().getDisplayName(),
				game.getApiId(),
				game.getFailCount(),
				game.getFailCount() == 1 ? "" : "s",
				shorten(game.getLastError(), 120))));

		if (games.size() > MAX_GAMES_IN_SUMMARY) {
			builder.append(String.format("\n- ... and **%d** more", games.size() - MAX_GAMES_IN_SUMMARY));
		}

		return builder
			.append("\nUse `!failed games reimport` to try importing them again, `!failed games` to list them.")
			.toString();
	}

	private static String shorten(String text, int maxLength) {
		if (text == null) {
			return "unknown";
		}

		var singleLine = text.replace('\n', ' ').replace('`', '\'');
		return singleLine.length() > maxLength ? singleLine.substring(0, maxLength - 3) + "..." : singleLine;
	}

	private static String describe(Exception error) {
		if (error == null) {
			return null;
		}

		return error.getMessage() != null
			? String.format("%s: %s", error.getClass().getSimpleName(), error.getMessage())
			: error.getClass().getSimpleName();
	}

	@Getter
	@RequiredArgsConstructor
	public enum GameKind {
		VS_BATTLE("battle", S3RequestKey.GameDetail, "vsResultId"),
		SALMON_RUN_SHIFT("salmon run shift", S3RequestKey.SalmonDetail, "coopHistoryDetailId");

		private final String displayName;
		private final S3RequestKey detailRequestKey;
		private final String detailIdVariable;
	}

	@Data
	@NoArgsConstructor
	@AllArgsConstructor
	@Builder(toBuilder = true)
	public static class FailedGame {
		private GameKind kind;
		private String apiId;
		private long accountId;
		private Instant firstFailedAt;
		private Instant lastFailedAt;
		private int failCount;
		private String lastError;
		/**
		 * the game detail response from SplatNet, null if it could not be loaded
		 */
		private String json;
		/**
		 * Salmon Run only: the history group (rotation) the shift was listed in, to recreate its
		 * dummy rotation on reimport. Null for battles and for files saved before this existed.
		 */
		private String rotationJson;
	}
}
