package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.BattleResults;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.BossResult;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.CoopBoss;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.CoopStage;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Image;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Weapon;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The history group of a failed Salmon Run shift is saved as json, to recreate its dummy rotation on
 * reimport. Everything Splatoon3SrRotationService.ensureDummyRotationExists reads has to survive that.
 */
class S3DownloaderHistoryGroupJsonTest {
	@Test
	void historyGroupSurvivesTheJsonRoundTrip() throws Exception {
		var group = new BattleResults.HistoryGroupsNodes();
		group.setMode("REGULAR");
		group.setRule("REGULAR");
		group.setStartTime("2026-12-28T16:00:00Z");
		group.setEndTime("2026-12-30T08:00:00Z");
		group.setPlayCount(3);

		var details = new BattleResults.HistoryGroupsNodesDetails();
		details.setNodes(new BattleResults.HistoryGroupMatch[]{shift("shift-1")});
		group.setHistoryDetails(details);

		var json = S3Downloader.writeHistoryGroupOrNull(group);
		assertNotNull(json);

		var readGroup = S3Downloader.readHistoryGroup(json);

		assertEquals("REGULAR", readGroup.getMode());
		assertEquals("REGULAR", readGroup.getRule());
		assertEquals(Instant.parse("2026-12-28T16:00:00Z"), readGroup.getStartTimeAsInstant());
		assertEquals(Instant.parse("2026-12-30T08:00:00Z"), readGroup.getEndTimeAsInstant());

		var readShift = readGroup.getHistoryDetails().getNodes()[0];
		assertEquals("shift-1", readShift.getId());
		assertEquals(List.of("Splattershot", "Slosher", "Splat Roller", "Splat Charger"),
			Arrays.stream(readShift.getWeapons()).map(Weapon::getName).collect(Collectors.toList()));
		assertEquals("https://example.invalid/splattershot.png", readShift.getWeapons()[0].getImage().getUrl());
		assertEquals("Spawning Grounds", readShift.getCoopStage().getName());
		assertEquals(1, readShift.getAllBossResults().size());
		assertEquals("Cohozuna", readShift.getAllBossResults().get(0).getBoss().getName());
	}

	private static BattleResults.HistoryGroupMatch shift(String id) {
		var shift = new BattleResults.HistoryGroupMatch();
		shift.setId(id);
		shift.setPlayedTime("2026-12-29T12:00:00Z");
		shift.setWeapons(new Weapon[]{weapon("Splattershot"), weapon("Slosher"), weapon("Splat Roller"), weapon("Splat Charger")});

		var stage = new CoopStage();
		stage.setId("stage-1");
		stage.setName("Spawning Grounds");
		stage.setImage(image("https://example.invalid/spawning-grounds.png"));
		shift.setCoopStage(stage);

		var boss = new CoopBoss();
		boss.setId("boss-1");
		boss.setName("Cohozuna");
		var bossResult = new BossResult();
		bossResult.setBoss(boss);
		bossResult.setHasDefeatBoss(true);
		shift.setBossResult(bossResult);

		return shift;
	}

	private static Weapon weapon(String name) {
		var weapon = new Weapon();
		weapon.setName(name);
		weapon.setImage(image(String.format("https://example.invalid/%s.png", name.toLowerCase().replace(' ', '-'))));
		return weapon;
	}

	private static Image image(String url) {
		var image = new Image();
		image.setUrl(url);
		return image;
	}
}
