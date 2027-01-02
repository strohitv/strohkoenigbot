package tv.strohi.twitch.strohkoenigbot.chatbot.actions;

import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Brand;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Gear;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.GearPower;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class S3ListGearActionTest {
	private static final Gear CAP = gear("HeadGear", "Zekko Cap", 5);
	private static final Gear HAT = gear("HeadGear", "Zekko Hat", 4);
	private static final Gear BOOTS = gear("ShoesGear", "Zekko Boots", 3);

	@Test
	void discordListHasAHeadingOnlyForTypesWithGear() {
		var reply = S3ListGearAction.formatForDiscord(List.of(CAP, BOOTS, HAT), "brand zekko");

		assertEquals("## 3 gear found (brand zekko)"
				+ "\n### Head"
				+ "\n- Zekko Cap (Zekko) 5★ | main RSU | subs -"
				+ "\n- Zekko Hat (Zekko) 4★ | main RSU | subs -"
				+ "\n### Shoes"
				+ "\n- Zekko Boots (Zekko) 3★ | main RSU | subs -",
			reply);
	}

	@Test
	void discordListIsNeverCutOff() {
		var manyGear = IntStream.range(0, 200).mapToObj(i -> gear("HeadGear", "Cap " + i, 5)).collect(Collectors.toList());

		var reply = S3ListGearAction.formatForDiscord(manyGear, "no filters");

		assertTrue(reply.length() > S3ListGearAction.MAX_DISCORD_MESSAGE_LENGTH, "too long for one message, so it's sent as a file");
		assertEquals(1 + 1 + 200, reply.split("\n").length, "heading, one sub heading and every gear");
		assertTrue(reply.endsWith("- Cap 199 (Zekko) 5★ | main RSU | subs -"), reply);
	}

	@Test
	void twitchListMarksEveryType() {
		var reply = S3ListGearAction.formatForTwitch(List.of(CAP, HAT, BOOTS), "no filters", 450);

		assertEquals("3 gear (no filters):"
				+ " [Head] Zekko Cap (Zekko) 5★ | main RSU | subs - || Zekko Hat (Zekko) 4★ | main RSU | subs -"
				+ " [Shoes] Zekko Boots (Zekko) 3★ | main RSU | subs -",
			reply);
	}

	@Test
	void twitchListCountsWhatDidNotFit() {
		var reply = S3ListGearAction.formatForTwitch(List.of(CAP, HAT, BOOTS), "no filters", 80);

		assertEquals("3 gear (no filters): [Head] Zekko Cap (Zekko) 5★ | main RSU | subs - || +2 more (full list on Discord)", reply);
	}

	private static Gear gear(String typename, String name, int stars) {
		var brand = new Brand();
		brand.setName("Zekko");

		var main = new GearPower();
		main.setName("Run Speed Up");

		var gear = new Gear();
		gear.set__typename(typename);
		gear.setName(name);
		gear.setBrand(brand);
		gear.setRarity(stars);
		gear.setPrimaryGearPower(main);
		gear.setAdditionalGearPowers(List.of());
		return gear;
	}
}
