package tv.strohi.twitch.strohkoenigbot.utils;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.apache.logging.log4j.Level;
import org.springframework.stereotype.Component;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.DiscordBot;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.data.model.Account;
import tv.strohi.twitch.strohkoenigbot.data.repository.AccountRepository;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.ScheduledService;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.CronSchedule;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.ScheduleRequest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Log4j2
public class UserCounter implements ScheduledService {
	private final AccountRepository accountRepository;
	private final DiscordBot discordBot;
	private final LogQueuer logQueuer;

	@Override
	public List<ScheduleRequest> createScheduleRequests() {
		return List.of(ScheduleRequest.builder()
			.name("UserCounter_schedule")
			.schedule(CronSchedule.getScheduleString("10 5 0 * * *"))
			.runnable(this::sendUserNumbers)
			.build());
	}

	@Override
	public List<ScheduleRequest> createSingleRunRequests() {
		return List.of();
	}

	//	@Scheduled(cron = "10 5 0 * * *")
	public void sendUserNumbers() {
		var allUsers = accountRepository.findAll().stream()
			.sorted(Comparator.comparingLong(Account::getId))
			.collect(Collectors.toList());

		var mainAccountId = allUsers.stream()
			.filter(a -> a.getIsMainAccount() != null && a.getIsMainAccount())
			.map(Account::getDiscordId)
			.findFirst()
			.orElse(null);

		if (mainAccountId == null) {
			return;
		}

		// The main account is always on the bot's servers. If it is missing, the member list is
		// incomplete or broken, and removing "missing" accounts would wipe valid users.
		var memberNames = discordBot.loadAllMemberNames()
			.filter(names -> names.containsKey(mainAccountId));

		if (memberNames.isEmpty()) {
			logQueuer.queue(log, Level.WARN, "UserCounter could not load the Discord member list, no accounts were removed.");
			discordBot.sendPrivateMessage(mainAccountId, String.format(
				"This bot currently has **%d** users\n\nCould not load the Discord member list, so no user names are shown and no accounts were removed.",
				allUsers.size()));
			return;
		}

		var names = memberNames.get();
		var listedUsers = new ArrayList<String>();

		for (var account : allUsers) {
			if (account.getDiscordId() == null) {
				listedUsers.add(String.format("\n- id: **%d** - no Discord account linked", account.getId()));
			} else if (names.containsKey(account.getDiscordId())) {
				listedUsers.add(String.format("\n- id: **%d** - name: **%s**", account.getId(), names.get(account.getDiscordId())));
			} else {
				logQueuer.infoQueue(log, "Discord account with id `%d` does not exist anymore and will be removed from the database!", account.getId());
				accountRepository.delete(account);
			}
		}

		var builder = new StringBuilder("This bot currently has **").append(listedUsers.size()).append("** users\n\nList of all users:");
		listedUsers.forEach(builder::append);

		discordBot.sendPrivateMessage(mainAccountId, builder.toString());
	}
}
