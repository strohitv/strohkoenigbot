package tv.strohi.twitch.strohkoenigbot.chatbot.actions.util;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The ability short names of the bot's commands (!find, !preset, !gear): short name -> SplatNet 3 ability name.
 * Keep them in this one place so every command knows the same names.
 */
public final class AbilityShortNames {
	public static final Map<String, String> HEAD = Map.of(
		"cbk", "Comeback",
		"lde", "Last-Ditch Effort",
		"ten", "Tenacity",
		"og", "Opening Gambit");

	public static final Map<String, String> CLOTHES = Map.of(
		"nin", "Ninja Squid",
		"hau", "Haunt",
		"ti", "Thermal Ink",
		"rp", "Respawn Punisher",
		"ad", "Ability Doubler");

	public static final Map<String, String> SHOES = Map.of(
		"sj", "Stealth Jump",
		"os", "Object Shredder",
		"dr", "Drop Roller");

	/**
	 * abilities every gear type can have
	 */
	public static final Map<String, String> GENERIC = Map.ofEntries(
		Map.entry("ism", "Ink Saver (Main)"),
		Map.entry("iss", "Ink Saver (Sub)"),
		Map.entry("rec", "Ink Recovery Up"),
		Map.entry("rsu", "Run Speed Up"),
		Map.entry("ssu", "Swim Speed Up"),
		Map.entry("scu", "Special Charge Up"),
		Map.entry("sps", "Special Saver"),
		Map.entry("sppu", "Special Power Up"),
		Map.entry("qr", "Quick Respawn"),
		Map.entry("qsj", "Quick Super Jump"),
		Map.entry("supu", "Sub Power Up"),
		Map.entry("res", "Ink Resistance Up"),
		Map.entry("sru", "Sub Resistance Up"),
		Map.entry("ia", "Intensify Action"));

	public static final Map<String, String> ALL = Stream.of(HEAD, CLOTHES, SHOES, GENERIC)
		.flatMap(map -> map.entrySet().stream())
		.collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

	/**
	 * SplatNet 3 ability name -> short name
	 */
	public static final Map<String, String> BY_ABILITY = ALL.entrySet().stream()
		.collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));

	private AbilityShortNames() {
	}
}
