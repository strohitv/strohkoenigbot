package tv.strohi.twitch.strohkoenigbot.chatbot.actions.util;

import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Gear;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.GearPower;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Filters for the gear list command, parsed from "key:value" words:
 * - {@code type:head,shoes} or just {@code head}, {@code clothes}, {@code shoes}: comma = or
 * - {@code stars:5}, {@code stars:3+} (at least), {@code stars:2-} (at most)
 * - {@code brand:zekko,forge}: part of the brand name, spaces and dashes don't matter, comma = or
 * - {@code main:rsu,ssu}: main ability, comma = or
 * - {@code sub:ism}, {@code sub:2ssu}, {@code sub:empty}: every sub filter has to match, the number is the
 * minimum count of that sub ability, "empty" is a free slot
 * <p>
 * Abilities can be given as short names (the same as !find) or as full names without spaces.
 */
public final class GearListFilter {
	public static final String USAGE = "Usage: !listgear [head|clothes|shoes] [stars:5|3+|2-] [brand:zekko,forge] [main:rsu,ssu] [sub:ism] [sub:2ssu] [sub:empty]"
		+ " - abilities as short names (rsu, ssu, ism, iss, qr, qsj, scu, ss, spu, ...) or full names without spaces";

	static final String EMPTY_SLOT = "Unknown";

	private static final Map<String, String> TYPENAME_BY_TYPE = Map.ofEntries(
		Map.entry("head", "HeadGear"),
		Map.entry("headgear", "HeadGear"),
		Map.entry("hat", "HeadGear"),
		Map.entry("hats", "HeadGear"),
		Map.entry("clothes", "ClothingGear"),
		Map.entry("clothing", "ClothingGear"),
		Map.entry("clothinggear", "ClothingGear"),
		Map.entry("shirt", "ClothingGear"),
		Map.entry("shirts", "ClothingGear"),
		Map.entry("body", "ClothingGear"),
		Map.entry("shoes", "ShoesGear"),
		Map.entry("shoe", "ShoesGear"),
		Map.entry("shoesgear", "ShoesGear"),
		Map.entry("feet", "ShoesGear")
	);

	private static final Map<String, String> ABILITY_BY_SHORT_NAME = createShortNames();
	private static final Map<String, String> SHORT_NAME_BY_ABILITY = createReverseShortNames();

	private final Set<String> typenames = new LinkedHashSet<>();
	private Integer minStars = null;
	private Integer maxStars = null;
	private final List<String> brands = new ArrayList<>();
	private final Set<String> mainAbilities = new HashSet<>();
	private final Map<String, Integer> minSubAbilityCounts = new HashMap<>();
	private final List<String> description = new ArrayList<>();

	private GearListFilter() {
	}

	/**
	 * @param arguments everything after the command name
	 * @throws IllegalArgumentException with a message for the user if a filter can't be understood
	 */
	public static GearListFilter parse(String arguments) {
		var filter = new GearListFilter();

		for (var word : arguments.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
			if (word.isBlank()) {
				continue;
			}

			if (TYPENAME_BY_TYPE.containsKey(word)) {
				filter.parseTypes(word);
				continue;
			}

			var separator = word.indexOf(':');
			if (separator <= 0 || separator == word.length() - 1) {
				throw new IllegalArgumentException(String.format("I don't understand '%s'. %s", word, USAGE));
			}

			var key = word.substring(0, separator);
			var value = word.substring(separator + 1);

			switch (key) {
				case "type":
					filter.parseTypes(value);
					break;
				case "star":
				case "stars":
					filter.parseStars(value);
					break;
				case "brand":
					filter.parseBrands(value);
					break;
				case "main":
					filter.parseMainAbilities(value);
					break;
				case "sub":
					filter.parseSubAbility(value);
					break;
				default:
					throw new IllegalArgumentException(String.format("Unknown filter '%s'. %s", key, USAGE));
			}
		}

		return filter;
	}

	private void parseTypes(String value) {
		var types = Arrays.stream(value.split(","))
			.map(GearListFilter::normalize)
			.filter(type -> !type.isEmpty())
			.collect(Collectors.toList());

		if (types.isEmpty()) {
			throw new IllegalArgumentException("Use e.g. type:head,shoes - the types are head, clothes and shoes");
		}

		var newTypenames = new LinkedHashSet<String>();
		for (var type : types) {
			var typename = TYPENAME_BY_TYPE.get(type);
			if (typename == null) {
				throw new IllegalArgumentException(String.format("Unknown gear type '%s', the types are head, clothes and shoes", type));
			}

			newTypenames.add(typename);
		}

		typenames.addAll(newTypenames);
		description.add(newTypenames.stream().map(GearListFilter::typeName).collect(Collectors.joining(" or ")));
	}

	private static String typeName(String typename) {
		switch (typename) {
			case "HeadGear":
				return "head";
			case "ClothingGear":
				return "clothes";
			default:
				return "shoes";
		}
	}

	private void parseStars(String value) {
		try {
			if (value.endsWith("+")) {
				minStars = checkStars(Integer.parseInt(value.substring(0, value.length() - 1)));
				description.add(String.format("at least %d stars", minStars));
			} else if (value.endsWith("-")) {
				maxStars = checkStars(Integer.parseInt(value.substring(0, value.length() - 1)));
				description.add(String.format("at most %d stars", maxStars));
			} else {
				minStars = checkStars(Integer.parseInt(value));
				maxStars = minStars;
				description.add(String.format("%d stars", minStars));
			}
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException(String.format("'%s' is no number of stars, use e.g. stars:5, stars:3+ or stars:2-", value));
		}
	}

	private static int checkStars(int stars) {
		if (stars < 0 || stars > 5) {
			throw new IllegalArgumentException(String.format("Gear has 0 to 5 stars, not %d", stars));
		}

		return stars;
	}

	private void parseBrands(String value) {
		var newBrands = Arrays.stream(value.split(","))
			.map(GearListFilter::normalize)
			.filter(brand -> !brand.isEmpty())
			.collect(Collectors.toList());

		if (newBrands.isEmpty()) {
			throw new IllegalArgumentException(String.format("'%s' contains no brand name, use e.g. brand:zekko,forge", value));
		}

		brands.addAll(newBrands);
		description.add(String.format("brand %s", String.join(" or ", newBrands)));
	}

	private void parseMainAbilities(String value) {
		var abilities = Arrays.stream(value.split(","))
			.filter(ability -> !ability.isBlank())
			.map(GearListFilter::toAbilityName)
			.collect(Collectors.toList());

		mainAbilities.addAll(abilities);
		description.add(String.format("main %s", abilities.stream().map(GearListFilter::shortName).collect(Collectors.joining(" or "))));
	}

	private void parseSubAbility(String value) {
		var digits = 0;
		while (digits < value.length() && Character.isDigit(value.charAt(digits))) {
			digits++;
		}

		var count = digits > 0 ? Integer.parseInt(value.substring(0, digits)) : 1;
		if (count < 1 || count > 3) {
			throw new IllegalArgumentException(String.format("Gear has 1 to 3 sub slots, '%s' asks for %d", value, count));
		}

		var ability = toAbilityName(value.substring(digits));
		minSubAbilityCounts.merge(ability, count, Integer::sum);
		description.add(String.format("%dx sub %s", count, shortName(ability)));
	}

	private static String toAbilityName(String input) {
		var normalized = normalize(input);
		if (normalized.equals("empty") || normalized.equals("unknown") || normalized.equals("free")) {
			return EMPTY_SLOT;
		}

		var byShortName = ABILITY_BY_SHORT_NAME.get(normalized);
		if (byShortName != null) {
			return byShortName;
		}

		return ABILITY_BY_SHORT_NAME.values().stream()
			.filter(ability -> normalize(ability).equals(normalized))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException(String.format("Unknown ability '%s'. %s", input, USAGE)));
	}

	public boolean matches(Gear gear) {
		if (!typenames.isEmpty() && !typenames.contains(gear.get__typename())) {
			return false;
		}

		var stars = Optional.ofNullable(gear.getRarity()).orElse(0);
		if (minStars != null && stars < minStars) {
			return false;
		}

		if (maxStars != null && stars > maxStars) {
			return false;
		}

		if (!brands.isEmpty()) {
			var brand = gear.getBrand() != null ? normalize(gear.getBrand().getName()) : "";
			if (brands.stream().noneMatch(brand::contains)) {
				return false;
			}
		}

		if (!mainAbilities.isEmpty() && !mainAbilities.contains(mainAbilityOf(gear))) {
			return false;
		}

		if (!minSubAbilityCounts.isEmpty()) {
			var subs = subAbilitiesOf(gear);
			for (var required : minSubAbilityCounts.entrySet()) {
				var count = subs.stream().filter(required.getKey()::equals).count();
				if (count < required.getValue()) {
					return false;
				}
			}
		}

		return true;
	}

	/**
	 * @return the filters in words, e.g. "at least 3 stars, main rsu", empty without filters
	 */
	public String describe() {
		return String.join(", ", description);
	}

	/**
	 * e.g. "Annaki Beret (Annaki) 5★ | main RSU | subs SSU, SSU, free"
	 */
	public static String format(Gear gear) {
		var brand = gear.getBrand() != null ? gear.getBrand().getName() : "?";
		var subs = subAbilitiesOf(gear).stream()
			.map(GearListFilter::shortName)
			.collect(Collectors.joining(", "));

		return String.format("%s (%s) %d★ | main %s | subs %s",
			gear.getName(),
			brand,
			Optional.ofNullable(gear.getRarity()).orElse(0),
			shortName(mainAbilityOf(gear)),
			subs.isEmpty() ? "-" : subs);
	}

	/**
	 * The headings of the gear list, in this order. "Other" is for gear SplatNet sends without a known type.
	 */
	public static final List<String> TYPE_HEADINGS = List.of("Head", "Clothes", "Shoes", "Other");

	/**
	 * @return one of {@link #TYPE_HEADINGS}
	 */
	public static String typeHeading(Gear gear) {
		var typename = gear.get__typename();
		if ("HeadGear".equals(typename)) {
			return "Head";
		} else if ("ClothingGear".equals(typename)) {
			return "Clothes";
		} else if ("ShoesGear".equals(typename)) {
			return "Shoes";
		}

		return "Other";
	}

	public static Comparator<Gear> order() {
		return Comparator.comparing((Gear gear) -> Optional.ofNullable(gear.getRarity()).orElse(0)).reversed()
			.thenComparing(gear -> gear.getBrand() != null ? gear.getBrand().getName() : "")
			.thenComparing(gear -> Optional.ofNullable(gear.getName()).orElse(""));
	}

	private static String mainAbilityOf(Gear gear) {
		return Optional.ofNullable(gear.getPrimaryGearPower()).map(GearPower::getName).orElse(EMPTY_SLOT);
	}

	private static List<String> subAbilitiesOf(Gear gear) {
		return Optional.ofNullable(gear.getAdditionalGearPowers()).orElse(List.of()).stream()
			.map(power -> Boolean.TRUE.equals(power.getIsEmptySlot()) || power.getName() == null ? EMPTY_SLOT : power.getName())
			.collect(Collectors.toList());
	}

	private static String shortName(String ability) {
		if (EMPTY_SLOT.equals(ability)) {
			return "free";
		}

		return SHORT_NAME_BY_ABILITY.getOrDefault(ability, ability);
	}

	private static String normalize(String text) {
		return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
	}

	private static Map<String, String> createShortNames() {
		var names = new LinkedHashMap<String, String>();
		// the first short name of an ability is the one shown in the list
		names.put("ism", "Ink Saver (Main)");
		names.put("iss", "Ink Saver (Sub)");
		names.put("iru", "Ink Recovery Up");
		names.put("rec", "Ink Recovery Up");
		names.put("rsu", "Run Speed Up");
		names.put("ssu", "Swim Speed Up");
		names.put("scu", "Special Charge Up");
		names.put("ss", "Special Saver");
		names.put("sps", "Special Saver");
		names.put("spu", "Special Power Up");
		names.put("sppu", "Special Power Up");
		names.put("qr", "Quick Respawn");
		names.put("qsj", "Quick Super Jump");
		names.put("bru", "Sub Power Up");
		names.put("supu", "Sub Power Up");
		names.put("res", "Ink Resistance Up");
		names.put("sru", "Sub Resistance Up");
		names.put("ia", "Intensify Action");
		// head
		names.put("og", "Opening Gambit");
		names.put("lde", "Last-Ditch Effort");
		names.put("ten", "Tenacity");
		names.put("t", "Tenacity");
		names.put("cb", "Comeback");
		names.put("cbk", "Comeback");
		// clothing
		names.put("ns", "Ninja Squid");
		names.put("nin", "Ninja Squid");
		names.put("hau", "Haunt");
		names.put("h", "Haunt");
		names.put("ti", "Thermal Ink");
		names.put("rp", "Respawn Punisher");
		names.put("ad", "Ability Doubler");
		// shoes
		names.put("sj", "Stealth Jump");
		names.put("os", "Object Shredder");
		names.put("dr", "Drop Roller");
		return Collections.unmodifiableMap(names);
	}

	private static Map<String, String> createReverseShortNames() {
		var reverse = new HashMap<String, String>();
		ABILITY_BY_SHORT_NAME.forEach((shortName, ability) -> reverse.putIfAbsent(ability, shortName.toUpperCase(Locale.ROOT)));
		return Map.copyOf(reverse);
	}
}
