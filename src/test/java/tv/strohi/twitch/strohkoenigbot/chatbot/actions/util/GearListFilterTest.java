package tv.strohi.twitch.strohkoenigbot.chatbot.actions.util;

import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Brand;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Gear;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.GearPower;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class GearListFilterTest {
	private static final Gear ZEKKO_RSU = gear("HeadGear", "Zekko Cap", "Zekko", 5, "Run Speed Up", "Swim Speed Up", "Swim Speed Up", "Ink Saver (Main)");
	private static final Gear FORGE_SSU = gear("ClothingGear", "Forge Shirt", "Forge", 3, "Swim Speed Up", "Quick Respawn", null, null);
	private static final Gear ANNAKI_ISM = gear("ShoesGear", "Annaki Shoes", "Annaki", 1, "Ink Saver (Main)", "Run Speed Up", null, null);
	private static final Gear TENTATEK_LDE = gear("HeadGear", "Tentatek Hat", "Tentatek", 0, "Last-Ditch Effort", "Ink Saver (Main)", "Ink Saver (Main)", "Special Charge Up");

	private static final List<Gear> ALL = List.of(ZEKKO_RSU, FORGE_SSU, ANNAKI_ISM, TENTATEK_LDE);

	@Test
	void withoutFiltersEverythingMatches() {
		var filter = GearListFilter.parse("");

		assertEquals(ALL, matching(filter));
		assertEquals("", filter.describe());
	}

	@Test
	void filtersByGearType() {
		assertEquals(List.of(ZEKKO_RSU, TENTATEK_LDE), matching(GearListFilter.parse("type:head")));
		assertEquals(List.of(FORGE_SSU, ANNAKI_ISM), matching(GearListFilter.parse("type:shirt,shoes")));
		assertEquals(List.of(ANNAKI_ISM), matching(GearListFilter.parse("Shoes")), "the type also works without 'type:'");
		assertEquals(List.of(ZEKKO_RSU), matching(GearListFilter.parse("hat stars:5")));
		assertEquals("head or shoes, at least 3 stars", GearListFilter.parse("type:hat,head,feet stars:3+").describe());
	}

	@Test
	void filtersByStars() {
		assertEquals(List.of(ZEKKO_RSU), matching(GearListFilter.parse("stars:5")));
		assertEquals(List.of(ZEKKO_RSU, FORGE_SSU), matching(GearListFilter.parse("stars:3+")));
		assertEquals(List.of(ANNAKI_ISM, TENTATEK_LDE), matching(GearListFilter.parse("star:1-")));
		assertEquals(List.of(FORGE_SSU), matching(GearListFilter.parse("stars:2+ stars:4-")));
	}

	@Test
	void filtersByPartOfTheBrandName() {
		assertEquals(List.of(ZEKKO_RSU, FORGE_SSU), matching(GearListFilter.parse("brand:zek,FORGE")));
		assertEquals(List.of(TENTATEK_LDE), matching(GearListFilter.parse("brand:tenta-tek")));
	}

	@Test
	void filtersByMainAbilityWithShortOrFullNames() {
		assertEquals(List.of(ZEKKO_RSU, FORGE_SSU), matching(GearListFilter.parse("main:rsu,ssu")));
		assertEquals(List.of(TENTATEK_LDE), matching(GearListFilter.parse("main:lastditcheffort")));
		assertEquals(List.of(ANNAKI_ISM), matching(GearListFilter.parse("main:inksavermain")));
	}

	@Test
	void usesTheShortNamesOfTheRestOfTheBot() {
		var gear = gear("HeadGear", "Cap", "Zekko", 3, "Special Saver", "Special Power Up", "Ink Recovery Up", "Sub Power Up");

		assertEquals("Cap (Zekko) 3★ | main SPS | subs SPPU, REC, SUPU", GearListFilter.format(gear));
		assertTrue(GearListFilter.parse("main:sps sub:sppu sub:rec sub:supu").matches(gear));

		for (var otherName : List.of("main:ss", "sub:spu", "sub:iru", "sub:bru", "main:t", "main:cb", "main:ns", "main:h")) {
			assertThrows(IllegalArgumentException.class, () -> GearListFilter.parse(otherName), otherName);
		}
	}

	@Test
	void everySubFilterHasToMatchWithItsCount() {
		assertEquals(List.of(ZEKKO_RSU), matching(GearListFilter.parse("sub:2ssu")));
		assertEquals(List.of(ZEKKO_RSU), matching(GearListFilter.parse("sub:ssu sub:ism")));
		assertEquals(List.of(TENTATEK_LDE), matching(GearListFilter.parse("sub:ism sub:ism")), "repeated sub filters add up");
		assertEquals(List.of(), matching(GearListFilter.parse("sub:3ssu")));
	}

	@Test
	void freeSlotsCanBeSearched() {
		assertEquals(List.of(FORGE_SSU, ANNAKI_ISM), matching(GearListFilter.parse("sub:empty")));
		assertEquals(List.of(FORGE_SSU, ANNAKI_ISM), matching(GearListFilter.parse("sub:2free")));
	}

	@Test
	void combinesAllFilters() {
		var filter = GearListFilter.parse("stars:3+ brand:zekko,forge main:rsu sub:2ssu");

		assertEquals(List.of(ZEKKO_RSU), matching(filter));
		assertEquals("at least 3 stars, brand zekko or forge, main RSU, 2x sub SSU", filter.describe());
	}

	@Test
	void describesEveryBrandFilterOnce() {
		assertEquals("brand zekko, brand forge", GearListFilter.parse("brand:zekko brand:forge").describe());
	}

	@Test
	void rejectsInvalidInputWithAMessage() {
		for (var input : List.of("stars:6", "stars:many", "main:superjump", "sub:4ssu", "color:red", "zekko", "brand:", "brand:,-", "type:pants", "type:,")) {
			var exception = assertThrows(IllegalArgumentException.class, () -> GearListFilter.parse(input), input);
			assertNotNull(exception.getMessage(), input);
		}
	}

	@Test
	void formatsAndOrdersTheGear() {
		assertEquals("Forge Shirt (Forge) 3★ | main SSU | subs QR, free, free", GearListFilter.format(FORGE_SSU));

		var ordered = Stream.of(TENTATEK_LDE, FORGE_SSU, ANNAKI_ISM, ZEKKO_RSU)
			.sorted(GearListFilter.order())
			.collect(Collectors.toList());

		assertEquals(List.of(ZEKKO_RSU, FORGE_SSU, ANNAKI_ISM, TENTATEK_LDE), ordered, "most stars first");
	}

	private static List<Gear> matching(GearListFilter filter) {
		return ALL.stream().filter(filter::matches).collect(Collectors.toList());
	}

	/**
	 * null sub abilities are free slots, like SplatNet sends them
	 */
	private static Gear gear(String typename, String name, String brandName, int stars, String main, String... subs) {
		var brand = new Brand();
		brand.setName(brandName);

		var gear = new Gear();
		gear.set__typename(typename);
		gear.setName(name);
		gear.setBrand(brand);
		gear.setRarity(stars);
		gear.setPrimaryGearPower(power(main));
		gear.setAdditionalGearPowers(Arrays.stream(subs).map(GearListFilterTest::power).collect(Collectors.toList()));
		return gear;
	}

	private static GearPower power(String name) {
		var power = new GearPower();
		if (name == null) {
			power.setName("Unknown");
			power.setIsEmptySlot(true);
		} else {
			power.setName(name);
			power.setIsEmptySlot(false);
		}

		return power;
	}
}
