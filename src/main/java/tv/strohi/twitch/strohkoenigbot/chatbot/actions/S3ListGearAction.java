package tv.strohi.twitch.strohkoenigbot.chatbot.actions;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.ActionArgs;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.ArgumentKey;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.ChatAction;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.TriggerReason;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.util.GearListFilter;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Attachment;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.S3NewGearChecker;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.model.BuildFilter;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.BuildFilterRepository;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.model.inner.Gear;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * {@code !gear [filters]}: lists the owned gear, filtered by type, stars, brand and abilities, see {@link GearListFilter}.
 * The saved !find presets used to be "!gear", they're {@link S3FindBestGearPresetsAction} "!preset" now.
 * Discord only: a gear list is far too long for Twitch chat.
 */
@Component
@RequiredArgsConstructor
@Log4j2
public class S3ListGearAction extends ChatAction {
	public static final String COMMAND_NAME = "!gear";

	// longer lists are sent as a file
	static final int MAX_DISCORD_MESSAGE_LENGTH = 2000;

	private final S3NewGearChecker gearChecker;
	private final BuildFilterRepository buildFilterRepository;

	private Instant lastRefresh = Instant.EPOCH;

	@Override
	public EnumSet<TriggerReason> getCauses() {
		return EnumSet.of(TriggerReason.DiscordMessage, TriggerReason.DiscordPrivateMessage);
	}

	@Override
	protected void execute(ActionArgs args) {
		var message = (String) args.getArguments().getOrDefault(ArgumentKey.Message, null);
		if (message == null) {
			return;
		}

		message = message.trim();
		if (!message.toLowerCase().equals(COMMAND_NAME) && !message.toLowerCase().startsWith(COMMAND_NAME + " ")) {
			return;
		}

		var arguments = message.substring(COMMAND_NAME.length()).trim();
		if (arguments.equalsIgnoreCase("help")) {
			args.getReplySender().send(GearListFilter.USAGE);
			return;
		}

		GearListFilter filter;
		try {
			filter = GearListFilter.parse(arguments);
		} catch (IllegalArgumentException e) {
			args.getReplySender().send(findPresetName(arguments)
				.map(preset -> String.format("'%s' is a preset, presets are run with %s %s now.", preset, S3FindBestGearPresetsAction.COMMAND_NAME, arguments))
				.orElse(e.getMessage()));
			return;
		}

		refreshOwnedGearIfOld();

		var allGear = gearChecker.getAllOwnedGear();
		if (allGear.isEmpty()) {
			args.getReplySender().send("ERROR: I could not find gear via SplatNet!");
			return;
		}

		var matchingGear = allGear.stream()
			.filter(filter::matches)
			.sorted(GearListFilter.order())
			.collect(Collectors.toList());

		var filterText = filter.describe().isEmpty() ? "no filters" : filter.describe();
		if (matchingGear.isEmpty()) {
			args.getReplySender().send(String.format("No gear found (%s).", filterText));
			return;
		}

		var list = formatForDiscord(matchingGear, filterText);
		if (list.length() <= MAX_DISCORD_MESSAGE_LENGTH) {
			args.getReplySender().send(list);
		} else {
			args.getReplySender().send(
				String.format("## %d gear found (%s)\nThe list is too long for one message, so it's in the file.", matchingGear.size(), filterText),
				List.of(Attachment.builder().name("gear-list.md").content(list.getBytes(StandardCharsets.UTF_8)).build()));
		}
	}

	/**
	 * The complete list as Markdown: one "### Head/Clothes/Shoes" heading per type with at least one gear, one line per gear.
	 */
	static String formatForDiscord(List<Gear> sortedGear, String filterText) {
		var builder = new StringBuilder(String.format("## %d gear found (%s)", sortedGear.size(), filterText));

		for (var group : groupByType(sortedGear).entrySet()) {
			builder.append("\n### ").append(group.getKey());
			group.getValue().forEach(gear -> builder.append("\n- ").append(GearListFilter.format(gear)));
		}

		return builder.toString();
	}

	/**
	 * @return the gear per type in the order of {@link GearListFilter#TYPE_HEADINGS}, without empty types, keeping the order inside a type
	 */
	private static Map<String, List<Gear>> groupByType(List<Gear> sortedGear) {
		var byType = sortedGear.stream().collect(Collectors.groupingBy(GearListFilter::typeHeading));

		var result = new LinkedHashMap<String, List<Gear>>();
		GearListFilter.TYPE_HEADINGS.stream()
			.filter(byType::containsKey)
			.forEach(heading -> result.put(heading, byType.get(heading)));
		return result;
	}

	/**
	 * Presets were run with "!gear [all] [grind] name" before they moved to !preset
	 */
	private Optional<String> findPresetName(String arguments) {
		var name = arguments.toLowerCase().trim();
		if (name.startsWith("all ")) {
			name = name.substring("all ".length()).trim();
		}
		if (name.startsWith("grind ")) {
			name = name.substring("grind ".length()).trim();
		}

		return buildFilterRepository.findByName(name).map(BuildFilter::getName);
	}

	/**
	 * Same as !find: the owned gear is loaded from SplatNet again if it's older than 30 minutes.
	 */
	private synchronized void refreshOwnedGearIfOld() {
		if (lastRefresh.isBefore(Instant.now().minus(30, ChronoUnit.MINUTES))) {
			gearChecker.checkForNewGearInSplatNetShop(true);
			lastRefresh = Instant.now();
		}
	}
}
