package tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs;

import feign.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Repository;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.model.vs.Splatoon3VsMode;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.model.vs.Splatoon3VsResult;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.DoubledEntries;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.ModeRuleWinCountGame;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.SpecialWinCount;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.TeamPlayerSize;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface Splatoon3VsResultRepository extends CrudRepository<Splatoon3VsResult, Long> {
	Optional<Splatoon3VsResult> findById(long id);
	Optional<Splatoon3VsResult> findTop1ByOrderByPlayedTimeDesc();

	Optional<Splatoon3VsResult> findTopByOrderByIdDesc();

	Optional<Splatoon3VsResult> findByReplayCodeAndMmrLoadFailedTrue(String replayCode);
	Optional<Splatoon3VsResult> findByReplayCodeAndMmrLoadFailedFalseAndReplayJsonNull(String replayCode);
	List<Splatoon3VsResult> findAllByReplayCodeNotNullAndMmrLoadFailedFalseAndReplayJsonNull();

	// Only the codes, read straight from the database: entity queries return battles the current session
	// already holds, which can be outdated when their replay code was saved in another transaction.
	@Query(value = "SELECT result.replayCode" +
		" FROM splatoon_3_vs_result result" +
		" WHERE result.replayCode IS NOT NULL AND result.mmrLoadFailed = false AND result.replayJson IS NULL")
	List<String> findQueuedReplayCodes();

	List<Splatoon3VsResult> findByApiId(String apiId);
	List<Splatoon3VsResult> findByPlayedTimeBetween(Instant playedTimeStart, Instant playedTimeEnd);

	List<Splatoon3VsResult> findByPlayedTimeAfterOrderByPlayedTimeAsc(Instant time);
	List<Splatoon3VsResult> findByMmrLoadFailedTrue();

	List<Splatoon3VsResult> findByPlayedTimeAfterAndMode(Instant playedTimeAfter, Splatoon3VsMode mode);

	Page<Splatoon3VsResult> findAll(Pageable pageable);
	Page<Splatoon3VsResult> findAllByOrderByIdDesc(Pageable pageable);

	@Query(value = "SELECT result.id" +
		" FROM splatoon_3_vs_result result" +
		" ORDER BY result.id desc")
	List<Long> findLatestGameIds(Pageable pageable);

	@Query(value = "SELECT new tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.ModeRuleWinCountGame(mode, rule, COUNT(*))" +
		" FROM splatoon_3_vs_result result" +
		" JOIN splatoon_3_vs_mode mode ON mode = result.mode" +
		" JOIN splatoon_3_vs_rule rule ON rule = result.rule" +
		" WHERE result.ownJudgement = 'WIN'" +
		" AND mode.apiMode not like '%PRIVATE%'" +
		" GROUP BY mode, rule")
	List<ModeRuleWinCountGame> findModeAndRuleWinCounts();

	@Query(value = "SELECT new tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.DoubledEntries(result.apiId, COUNT(*))" +
		" FROM splatoon_3_vs_result result" +
		" GROUP BY result.apiId" +
		" HAVING count(*) > 1")
	List<DoubledEntries> findDoubledEntries();

	@Query(value = "SELECT new tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.TeamPlayerSize(player.team, COUNT(player))" +
		" FROM splatoon_3_vs_result_team_player player" +
		" JOIN splatoon_3_vs_result result on result.id = player.resultId" +
		" WHERE result.mode = :mode" +
		" AND result.ownJudgement = 'WIN'" +
		" GROUP BY player.team" +
		" HAVING max(player.isMyself) = true")
	List<TeamPlayerSize> findTriColorOwnTeamWins(@Param("mode") Splatoon3VsMode mode);

	@Query(value = "SELECT new tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.SpecialWinCount(specialWeapon, COUNT(*))" +
		" FROM splatoon_3_vs_result_team_player player" +
		" JOIN splatoon_3_vs_weapon weapon on weapon = player.weapon" +
		" JOIN splatoon_3_vs_special_weapon specialWeapon on specialWeapon = weapon.specialWeapon" +
		" JOIN splatoon_3_vs_result result on result.id = player.resultId" +
		" WHERE player.isMyself = true" +
		" AND player.specials > 0" +
		" AND result.ownJudgement = 'WIN'" +
		" AND result.mode.apiMode not like '%PRIVATE%'" +
		" AND result.playedTime < :lastGameStartTime" +
		" GROUP BY specialWeapon")
	List<SpecialWinCount> findSpecialWins(@Param("lastGameStartTime") Instant lastGameStartTime);

	@Query(value = "SELECT new tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.model.SpecialWinCount(specialWeapon, COUNT(*))" +
		" FROM splatoon_3_vs_result_team_player player" +
		" JOIN splatoon_3_vs_weapon weapon on weapon = player.weapon" +
		" JOIN splatoon_3_vs_special_weapon specialWeapon on specialWeapon = weapon.specialWeapon" +
		" JOIN splatoon_3_vs_result result on result.id = player.resultId" +
		" WHERE player.isMyself = true" +
		" AND player.specials > 0" +
		" AND result.ownJudgement = 'WIN'" +
		" AND result.mode.apiMode not like '%PRIVATE%'" +
		" AND result.playedTime >= :start" +
		" AND result.playedTime < :end" +
		" GROUP BY specialWeapon")
	List<SpecialWinCount> findSpecialWinsByDateBetween(Instant start, Instant end);
}
