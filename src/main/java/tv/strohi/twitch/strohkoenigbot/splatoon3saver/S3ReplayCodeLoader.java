package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.apache.logging.log4j.Level;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.TwitchBotClient;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.TwitchMessageSender;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogSender;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Attachment;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Target;
import tv.strohi.twitch.strohkoenigbot.data.model.Account;
import tv.strohi.twitch.strohkoenigbot.data.repository.AccountRepository;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.model.vs.Splatoon3VsInksightPlayerStats;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.model.vs.Splatoon3VsResult;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.Splatoon3VsInksightPlayerStatsRepository;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.Splatoon3VsResultRepository;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.InksightReplay;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.ReplayResult;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.ExceptionLogger;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.RequiresNewTransactionRunner;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.ScheduledService;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.ScheduleRequest;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.TickSchedule;

import javax.transaction.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static tv.strohi.twitch.strohkoenigbot.utils.Constants.ALL_TWITCH_CHANNEL_NAMES;

@Component
@Log4j2
@RequiredArgsConstructor
public class S3ReplayCodeLoader implements ScheduledService {
	private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

	private final TwitchBotClient twitchBotClient;
	private final TwitchMessageSender twitchMessageSender;

	private final S3ApiQuerySender apiQuerySender;
	private final LogSender logSender;
	private final LogQueuer logQueuer;
	private final ExceptionLogger exceptionLogger;

	private final AccountRepository accountRepository;
	private final Splatoon3VsResultRepository resultRepository;
	private final Splatoon3VsInksightPlayerStatsRepository inksightPlayerStatsRepository;

	private final RequiresNewTransactionRunner requiresNewTransactionRunner;

	private void downloadReplaysDuringStream() {
		if (twitchBotClient.getWentLiveTime() != null) {
			downloadReplays();
		}
	}

	public void downloadReplays() {
		var account = accountRepository.findByEnableSplatoon3(true).stream()
			.filter(Account::getIsMainAccount)
			.findFirst();

		if (account.isPresent()) {
			var replaysResponse = apiQuerySender.queryS3Api(account.get(), S3RequestKey.Replays);

			try {
				var replays = objectMapper.readValue(replaysResponse, ReplayResult.class);
				var allReplays = replays.getData().getReplays().getNodes();

				var builder = new StringBuilder();

				for (var replay : allReplays) {
					resultRepository.findByPlayedTimeBetween(
							replay.getHistoryDetail().getPlayedTimeAsInstant().minus(10, ChronoUnit.MINUTES),
							replay.getHistoryDetail().getPlayedTimeAsInstant().plus(10, ChronoUnit.MINUTES))
						.stream()
						.filter(result -> result.getReplayCode() == null || result.getReplayCode().isBlank())
						.filter(result -> result.apiIdEquals(replay.getHistoryDetail().getId()))
						.findFirst()
						.ifPresent(result -> {
							// own short transaction: otherwise the battle stays locked until the whole loop is done,
							// and readers like the stream overlay or the replay queue run into Derby lock timeouts
							requiresNewTransactionRunner.run(() -> resultRepository.save(result.toBuilder()
								.replayCode(replay.getReplayCode())
								.build()));

							builder.append("- Replay code `").append(replay.getReplayCode()).append("` was added to battle with id `").append(result.getId()).append("`.\n");
						});
				}

				if (builder.length() > 0) {
					// the replay codes are already committed (own transactions), so the queue can be reloaded right away
					invalidateReplayQueue();

					logQueuer.infoQueue(log, "# Found new replay codes\nTotal amount of replay codes in queue: **%d** battles\n%s", getReplayQueue().size(), builder.toString().trim());
				}

				System.out.println("done");
			} catch (Exception ex) {
				exceptionLogger.logExceptionAsAttachment(log, "could not refresh weapon stats", ex);
			}
		}
	}

	// The replay queue is polled regularly through the REST endpoint, and its query reads the whole battle
	// table (no index fits). It only changes when replay codes are added, replay data is saved or fails,
	// or an admin command resets a replay code, so it's cached and reloaded after those changes. The
	// maximum age is a safety net for changes that don't invalidate the cache.
	private static final Duration REPLAY_QUEUE_MAX_AGE = Duration.ofMinutes(5);
	private volatile List<String> cachedReplayQueue = null;
	private volatile Instant replayQueueLoadedAt = Instant.MIN;

	public List<String> getReplayQueue() {
		var cached = cachedReplayQueue;
		if (cached != null && Instant.now().isBefore(replayQueueLoadedAt.plus(REPLAY_QUEUE_MAX_AGE))) {
			return cached;
		}

		var loaded = resultRepository.findAllByReplayCodeNotNullAndMmrLoadFailedFalseAndReplayJsonNull()
			.stream()
			.map(Splatoon3VsResult::getReplayCode)
			.collect(Collectors.toUnmodifiableList());

		replayQueueLoadedAt = Instant.now();
		cachedReplayQueue = loaded;
		return loaded;
	}

	/**
	 * Reloads the replay queue on the next request. Call it after a battle's replay code, replay json
	 * or mmrLoadFailed flag was changed and committed.
	 */
	public void invalidateReplayQueue() {
		cachedReplayQueue = null;
	}

	/**
	 * Inside a transaction: invalidates once it has ended, so a request in between can't cache the old state.
	 */
	private void invalidateReplayQueueAfterTransaction() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					invalidateReplayQueue();
				}
			});
		} else {
			invalidateReplayQueue();
		}
	}

	@Transactional
	public boolean addReplayData(String replayCode, String replayJson) {
		// every outcome below changes the queue: replay json saved, or the battle marked as failed
		invalidateReplayQueueAfterTransaction();

		var foundReplay = resultRepository.findByReplayCodeAndMmrLoadFailedFalseAndReplayJsonNull(replayCode);

		if (foundReplay.isPresent()) {
			var result = foundReplay.get();
			if (replayJson == null || "ERROR".equalsIgnoreCase(replayJson)) {
				logQueuer.infoQueue(log, "ERROR: Could not save InkSight replay for replay code `%s`", replayCode);

				resultRepository.save(result.toBuilder()
					.mmrLoadFailed(true)
					.build());

				return false;
			}

			try {
				var inksightData = objectMapper.readValue(replayJson, InksightReplay.class);

				var myself = inksightData.getTeams().stream()
					.flatMap(t -> t.getPlayers().stream())
					.filter(p -> "aoebm6vpioek3yek".equalsIgnoreCase(p.getProfileId()))
					.findFirst()
					.orElseThrow();

				var mmr = myself.getStats().getMmr().orElse(result.getMmr());
				var innerMmr = myself.getStats().getInnerMmr() * 4;
				var power = result.getPower() != null
					? result.getPower()
					: myself.getStats().getXPower().orElse(myself.getStats().getMmr().orElse(result.getPower()));
				var zonesXP = myself.getStats().getXPowerZones();
				var towerXP = myself.getStats().getXPowerTower();
				var rainXP = myself.getStats().getXPowerRain();
				var clamsXP = myself.getStats().getXPowerClams();
				var xmmr = myself.getStats().getXmmr();
				var playerLevel = myself.getStats().getPlayerLevel();
				var alivePct = myself.getStats().getAlivePct();

				var inksightHasPowerValues = innerMmr > 0.0 && innerMmr != 1600.0 && zonesXP != 1600.0 && towerXP != 1600.0 && rainXP != 1600.0 && clamsXP != 1600.0;

				var savedResult = resultRepository.save(result.toBuilder()
					.mmrLoadFailed(false)
					.inksightJsonVersion(inksightData.getVersion())
					.replayJson(replayJson)
					.alivePct(alivePct)
					.playerLevel(playerLevel)
					.build());

				if (inksightHasPowerValues) {
					savedResult = resultRepository.save(result.toBuilder()
						.mmr(mmr)
						.innerMmr(innerMmr)
						.xmmr(xmmr)
						.power(power)
						.xPowerZones(zonesXP)
						.xPowerTower(towerXP)
						.xPowerRain(rainXP)
						.xPowerClams(clamsXP)
						.build());
				}

				var gameDuration = Duration.ofSeconds(result.getDuration());
				var ownAliveDuration = Duration.ofSeconds((int) (result.getDuration() * alivePct / 100));
				var ownDeadDuration = gameDuration.minus(ownAliveDuration);

				var summaryMarkdownBuilder = new StringBuilder("# InkSight replay\n")
					.append("- replay code: `").append(replayCode).append("`\n")
					.append("- result id: `").append(result.getId()).append("`\n")
					.append("- version: `").append(inksightData.getVersion()).append("`\n")
					.append("- player: `").append(myself.getName()).append("#").append(myself.getDiscriminator()).append("`\n")
					.append("- db mmr: `").append(savedResult.getMmr()).append("`\n")
					.append("- db power: `").append(savedResult.getPower()).append("`\n")
					.append("- db inner mmr: `").append(savedResult.getInnerMmr()).append("`\n")
					.append("- mmr: `").append(mmr).append("`\n")
					.append("- power: `").append(power).append("`\n")
					.append("- inner mmr: `").append(innerMmr).append("`\n");

				for (var channelName : ALL_TWITCH_CHANNEL_NAMES) {
					twitchMessageSender.send(channelName, String.format("Found new stats for player %s#%s: alive time = %02d:%02d, dead time = %02d:%02d, super jumps: %d, safe super jumps: %d%s, inksight: https://inksight.live/?match=%s",
						myself.getName(),
						myself.getDiscriminator(),
						ownAliveDuration.toMinutesPart(),
						ownAliveDuration.toSecondsPart(),
						ownDeadDuration.toMinutesPart(),
						ownDeadDuration.toSecondsPart(),
						myself.getStats().getSuperJumpsAttempted(),
						myself.getStats().getSuperJumpsSuccessful(),
						getEstimatedPowerString(myself, ", %s"),
						inksightData.getMatchToken()));
				}

				if (inksightData.getHasFlag()) {
					var flaggedPlayers = inksightData.getTeams().stream()
						.flatMap(t -> t.getPlayers().stream())
						.filter(p -> !p.getAnticheat().getInternalReports().isEmpty())
						.collect(Collectors.toList());
					summaryMarkdownBuilder.append("\n## Found flags\n");

					for (var player : flaggedPlayers) {
						summaryMarkdownBuilder.append("- player: `").append(player.getName()).append("#").append(player.getDiscriminator()).append("\n");
						for (var flag : player.getAnticheat().getInternalReports()) {
							summaryMarkdownBuilder.append("    - ").append(flag).append("\n");
						}

						logQueuer.infoQueue(log, "### Found notes on replay\n- player `%s#%s`:\n- %s", player.getName(), player.getDiscriminator(), player.getAnticheat().getInternalReports().stream().reduce((a, b) -> String.format("%s\n- %s", a, b)).orElse(""));

						for (var channelName : ALL_TWITCH_CHANNEL_NAMES) {
							twitchMessageSender.send(channelName, String.format("Found notes on player %s#%s: %s", player.getName(), player.getDiscriminator(), player.getAnticheat().getInternalReports().stream().reduce((a, b) -> String.format("%s, %s", a, b)).orElse("")));
						}
					}
				}

				var allPlayersFromResult = savedResult.getTeams().stream()
					.flatMap(t -> t.getTeamPlayers().stream())
					.collect(Collectors.toList());

				var teamNumber = 1;
				for (var team : inksightData.getTeams()) {
					summaryMarkdownBuilder.append("\n## Team ").append(teamNumber).append("\n")
						.append("- result: `").append(team.getIsWinner() ? "WIN" : "LOSE").append("`\n");
					teamNumber++;

					for (var player : team.getPlayers()) {
						var playerFromResult = allPlayersFromResult.stream()
							.filter(p -> p.getName().trim().equals(player.getName().trim()) && p.getNameId().trim().equals(Optional.ofNullable(player.getDiscriminator()).orElse("").trim()))
							.findFirst()
							.orElse(null);

						var playerMmr = player.getStats().getMmr().orElse(result.getMmr());
						var playerInnerMmr = player.getStats().getInnerMmr() * 4;
						var playerXmmr = player.getStats().getXmmr();
						var playerPower = player.getStats().getXPower().orElse(player.getStats().getMmr().orElse(null));
						var playerZonesXP = player.getStats().getXPowerZones();
						var playerTowerXP = player.getStats().getXPowerTower();
						var playerRainXP = player.getStats().getXPowerRain();
						var playerClamsXP = player.getStats().getXPowerClams();
						var playerPlayerLevel = player.getStats().getPlayerLevel();
						var playerAlivePct = player.getStats().getAlivePct();

						var aliveDuration = Duration.ofSeconds((int) (result.getDuration() * playerAlivePct / 100));
						var deadDuration = gameDuration.minus(aliveDuration);

						summaryMarkdownBuilder.append("\n### Player #`")
							.append(playerFromResult != null ? playerFromResult.getPlayerId() : "UNKNOWN ID")
							.append("`: `")
							.append(player.getName()).append("#")
							.append(player.getDiscriminator()).append("`\n");

						if (playerFromResult != null) {
							var inksightPlayer = inksightPlayerStatsRepository.save(Splatoon3VsInksightPlayerStats.builder()
								.playerLevel(playerPlayerLevel)
								.alivePct(playerAlivePct)
								.result(savedResult)
								.player(playerFromResult.getPlayer())
								.build());

							if (inksightHasPowerValues) {
								inksightPlayer = inksightPlayerStatsRepository.save(Splatoon3VsInksightPlayerStats.builder()
									.power(playerPower)
									.mmr(playerMmr)
									.innerMmr(playerInnerMmr)
									.xmmr(playerXmmr)
									.xPowerZones(playerZonesXP)
									.xPowerTower(playerTowerXP)
									.xPowerRain(playerRainXP)
									.xPowerClams(playerClamsXP)
									.build());
							}

							summaryMarkdownBuilder
								.append("- DB Power: `").append(String.format("%.1f", inksightPlayer.getPower())).append("`\n")
								.append("- DB MMR: `").append(String.format("%.1f", inksightPlayer.getMmr())).append("`\n")
								.append("- DB Inner MMR: `").append(String.format("%.1f", inksightPlayer.getInnerMmr())).append("`\n")
								.append("- DB XP Splat Zones: `").append(String.format("%.1f", inksightPlayer.getXPowerZones())).append("`\n")
								.append("- DB XP Tower Control: `").append(String.format("%.1f", inksightPlayer.getXPowerTower())).append("`\n")
								.append("- DB XP Rainmaker: `").append(String.format("%.1f", inksightPlayer.getXPowerRain())).append("`\n")
								.append("- DB XP Clam Blitz: `").append(String.format("%.1f", inksightPlayer.getXPowerClams())).append("`\n");
						} else {
							logQueuer.infoQueue(log, "### ERROR during inksight player stats entry creation\n- player `%s#%s` was not in the game\n- result id: `%d`", player.getName(), player.getDiscriminator(), result.getId());
						}

						summaryMarkdownBuilder
							.append("- Power: `").append(String.format("%.1f", playerPower)).append("`\n")
							.append("- MMR: `").append(String.format("%.1f", playerMmr)).append("`\n")
							.append("- Inner MMR: `").append(String.format("%.1f", playerInnerMmr)).append("`\n")
							.append("- XP Splat Zones: `").append(String.format("%.1f", playerZonesXP)).append("`\n")
							.append("- XP Tower Control: `").append(String.format("%.1f", playerTowerXP)).append("`\n")
							.append("- XP Rainmaker: `").append(String.format("%.1f", playerRainXP)).append("`\n")
							.append("- XP Clam Blitz: `").append(String.format("%.1f", playerClamsXP)).append("`\n")
							.append("- Player Level: `").append(String.format("%d", playerPlayerLevel)).append("`\n")
							.append("- Alive Percentage: `").append(String.format("%.1f", playerAlivePct)).append("`\n")
							.append("- = Alive time: `").append(aliveDuration.toMinutesPart()).append(":").append(aliveDuration.toSecondsPart()).append("`\n")
							.append("- = Dead time: `").append(deadDuration.toMinutesPart()).append(":").append(deadDuration.toSecondsPart()).append("`\n")
							.append(getEstimatedPowerString(player, "- %s\n"));
					}
				}

				logQueuer.infoQueue(log, List.of(Target.adminTarget()), List.of(Attachment.withDefaultName(summaryMarkdownBuilder.toString())), "# Found new InkSight replay\nUrl: https://inksight.live/?match=%s", inksightData.getMatchToken());
//				logSender.sendLogsAsAttachment(log, Level.INFO, String.format("# Found new InkSight replay (NOT QUEUED)\nUrl: https://inksight.live/?match=%s", inksightData.getMatchToken()), summaryMarkdownBuilder.toString());
				return true;
			} catch (Exception ex) {
				if (ex instanceof UnrecognizedPropertyException) {
					logQueuer.queueLogsAsAttachment(log, Level.ERROR, "Could not parse replayJson!", replayJson);
				}

				resultRepository.save(result.toBuilder()
					.mmrLoadFailed(true)
					.build());
				exceptionLogger.logExceptionAsAttachment(log, String.format("Error during adding replay json to Match with code `%s`", replayCode), ex);
			}
		}

		return false;
	}

	private String getEstimatedPowerString(InksightReplay.PlayerData myself, String template) {
		var result = "";

		if (myself.getStats().getEstPwr() != null) {
			result += String.format(template, String.format("est. Power: %.2f", myself.getStats().getEstPwr()));
		}

		if (myself.getStats().getEstXp() != null) {
			result += String.format(template, String.format("est. XP: %.2f", myself.getStats().getEstXp()));
		}

		return result;
	}

	@Override
	public List<ScheduleRequest> createScheduleRequests() {
		return List.of(ScheduleRequest.builder()
				.name("S3ReplayCodeLoader_loadDuringStream")
				.schedule(TickSchedule.getScheduleString(6))
				.runnable(this::downloadReplaysDuringStream)
				.build(),
			ScheduleRequest.builder()
				.name("S3ReplayCodeLoader_loadEveryHour")
				.schedule(TickSchedule.getScheduleString(TickSchedule.everyHours(1)))
				.runnable(this::downloadReplays)
				.build());
	}

	@Override
	public List<ScheduleRequest> createSingleRunRequests() {
		return List.of();
	}
}
