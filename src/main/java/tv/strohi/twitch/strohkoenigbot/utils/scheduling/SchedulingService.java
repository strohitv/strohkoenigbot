package tv.strohi.twitch.strohkoenigbot.utils.scheduling;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.DiscordBot;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.ExceptionLogger;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogSender;
import tv.strohi.twitch.strohkoenigbot.utils.ComputerNameEvaluator;
import tv.strohi.twitch.strohkoenigbot.utils.DiscordChannelDecisionMaker;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.CronSchedule;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.Schedule;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.TickSchedule;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
@RequiredArgsConstructor
@Log4j2
public class SchedulingService {
	private final LogSender logSender;
	private final ExceptionLogger exceptionLogger;

	private final ArrayList<String> lastRanJobs = new ArrayList<>();

	private final static int MAX_ERRORS_SINGLE = 3;
	private final static int MAX_ERRORS_REPEATED = 3; //5; //

	private final ConfigurationRepository configurationRepository;
	private final DiscordBot discordBot;
	private final TransactionalScheduleRunner transactionalRunner;

	private final List<Schedule> schedules = new ArrayList<>();
	private final List<Schedule> singleRunSchedules = new ArrayList<>();

	@Autowired
	public void setScheduledServices(List<ScheduledService> services) {
		services.forEach(service ->
		{
			service.createSingleRunRequests().forEach(request -> {
				if (request.getSchedule().startsWith("tick: ")) {
					registerOnce(request.getName(), request.isPrioritized(), request.isIgnoreFails(), Integer.parseInt(request.getSchedule().replace("tick:", "").trim()), request.getRunnable(), request.getErrorCleanUpRunnable());
				} else {
					registerOnce(request.getName(), request.isPrioritized(), request.isIgnoreFails(), request.getSchedule().replace("cron:", "").trim(), request.getRunnable(), request.getErrorCleanUpRunnable());
				}
			});

			service.createScheduleRequests().forEach(request ->
				register(request.getName(), request.isPrioritized(), request.isIgnoreFails(), request.getSchedule(), request.getRunnable(), request.getErrorCleanUpRunnable()));
		});
	}

	public List<String> getLastRanJobs() {
		return new ArrayList<>(lastRanJobs);
	}

	@Scheduled(fixedDelay = 5000)
	private void runNonPrioritized() {
		run(false);
	}

	@Scheduled(fixedDelay = 5000)
	private void runPrioritized() {
		run(true);
	}

	private void run(boolean prioritized) {
		var now = LocalDateTime.now();

		var computerName = ComputerNameEvaluator.getComputerName();
		var debug = DiscordChannelDecisionMaker.isLocalDebug();

		var executor = Executors.newSingleThreadExecutor();

		for (int i = 0; i < singleRunSchedules.size(); i++) {
			var schedule = singleRunSchedules.get(i);

			if (schedule.isPrioritized() != prioritized) {
				continue;
			}

			if (!schedule.isFailed(MAX_ERRORS_SINGLE) && schedule.shouldRun(now)) {
				log.info("running single run job `{}`...", schedule.getName());
				lastRanJobs.add(String.format("single run job `%s`", schedule.getName()));
				if (lastRanJobs.size() > 100) {
					lastRanJobs.remove(0);
				}

				try {
					executor
						.submit(getScheduleAsCallable(schedule))
						.get(11, TimeUnit.MINUTES);

					singleRunSchedules.remove(i);
					i--;
				} catch (Exception ex) {
					schedule.increaseErrorCount();

					if (ex instanceof TimeoutException) {
						logSender.info(
							log,
							"## Timeout\nSingle Runnable '**%s**' (%s, debug: `%s`) ran into timeout!!\n### Schedule\n```\n%s\n```",
							schedule.getName(),
							computerName,
							debug,
							schedule);
					} else if (!schedule.isIgnoreFails() && schedule.isFailed(MAX_ERRORS_SINGLE)) {
						exceptionLogger.logExceptionAsAttachment(log,
							String.format("Single Runnable failed **%d** times and got removed from Scheduler (%s, debug: `%s`)!! Schedule:\n```\n%s\n```", MAX_ERRORS_SINGLE, computerName, debug, schedule),
							ex);
						singleRunSchedules.remove(i);
						i--;
					}
				}

				log.info("finished job...");
			}
		}

		for (int i = 0; i < schedules.size(); i++) {
			var schedule = schedules.get(i);

			if (schedule.isPrioritized() != prioritized) {
				continue;
			}

			if (!schedule.isFailed(MAX_ERRORS_REPEATED) && schedule.shouldRun(now)) {
				log.debug("running repeated job `{}`...", schedule.getName());
				lastRanJobs.add(String.format("repeated job `%s`", schedule.getName()));
				if (lastRanJobs.size() > 100) {
					lastRanJobs.remove(0);
				}

				try {
					executor
						.submit(getScheduleAsCallable(schedule))
						.get(11, TimeUnit.MINUTES);
				} catch (Exception ex) {
					schedule.increaseErrorCount();

					if (ex instanceof TimeoutException) {
						logSender.error(
							log,
							"## Timeout\nRunnable '**%s**' (%s, debug: `%s`) ran into timeout!!\n### Schedule\n```\n%s\n```",
							schedule.getName(),
							computerName,
							debug,
							schedule);
					} else {
						exceptionLogger.logExceptionAsAttachment(log,
							String.format("Runnable '**%s**' ran into an unexpected Exception!!\n### Schedule\n```\n%s\n```", schedule.getName(), schedule),
							ex);
					}


					if (schedule.getErrorCleanUpRunnable() != null) {
						logSender.info(
							log,
							"Running error cleanup runnable for schedule '**%s**' (%s, debug: `%s`)!\n### Schedule\n```\n%s\n```",
							schedule.getName(),
							computerName,
							debug,
							schedule);

						transactionalRunner.run(schedule.getErrorCleanUpRunnable());

						logSender.info(
							log,
							"Done running error cleanup runnable for schedule '**%s**' (%s, debug: `%s`)!\n### Schedule\n```\n%s\n```",
							schedule.getName(),
							computerName,
							debug,
							schedule);
					}
				}

				if (!schedule.isIgnoreFails() && schedule.isFailed(MAX_ERRORS_REPEATED)) {
					logSender.error(
						log,
						"Repeated Runnable '**%s**' (%s, debug: `%s`) failed **%d** times and got removed from Scheduler!! Schedule:\n```\n%s\n```",
						schedule.getName(),
						computerName,
						debug,
						MAX_ERRORS_REPEATED,
						schedule);

					var exceptions = schedule.getErrors();
					Exception exception = exceptions.get(exceptions.size() - 1);

					discordBot.getAdminIds().forEach(id -> discordBot.sendPrivateMessage(id, String.format("**Message of last exception**: '%s'", exception.getMessage())));

					var stringWriter = new StringWriter();
					var printWriter = new PrintWriter(stringWriter);
					exception.printStackTrace(printWriter);

					var stacktrace = stringWriter.toString();
					if (stacktrace.length() > 1900) {
						stacktrace = stacktrace.substring(0, 1900);
					}

					final var finalStacktrace = stacktrace;
					discordBot.getAdminIds().forEach(id -> discordBot.sendPrivateMessage(id, String.format("**Stacktrace of last exception**:\n'%s'", finalStacktrace)));

					schedules.remove(i);
					i--;
				}
			}
		}

		executor.shutdown();
	}

	private @NotNull Callable<Boolean> getScheduleAsCallable(Schedule schedule) {
		return () -> {
			transactionalRunner.run(schedule.getRunnable());
			return true;
		};
	}

	private void registerOnce(String name, boolean prioritized, boolean ignoreFails, int ticks, Runnable runnable, Runnable errorCleanUpRunnable) {
		singleRunSchedules.add(new TickSchedule(name, prioritized, ignoreFails, ticks, runnable, errorCleanUpRunnable));
	}

	private void registerOnce(String name, boolean prioritized, boolean ignoreFails, String cron, Runnable runnable, Runnable errorCleanUpRunnable) {
		singleRunSchedules.add(new CronSchedule(name, prioritized, ignoreFails, cron, runnable, errorCleanUpRunnable));
	}

	private void register(String configName, boolean prioritized, boolean ignoreFails, String defaultValue, Runnable runnable, Runnable errorCleanUpRunnable) {
		var config = configurationRepository.findAllByConfigName(configName).stream().findFirst().orElse(null);

		if (config == null) {
			config = configurationRepository.save(new Configuration(0, configName, defaultValue));
			logSender.info(log,
				String.format("Added new Schedule: id = `%d`, name = `%s`, value = `%s` (%s, debug: `%s`)", config.getId(), configName, defaultValue, ComputerNameEvaluator.getComputerName(), DiscordChannelDecisionMaker.isLocalDebug()));
		}

		schedules.add(createFromSettings(configName, prioritized, ignoreFails, config.getConfigValue(), runnable, errorCleanUpRunnable));
	}

	private static Schedule createFromSettings(String name, boolean prioritized, boolean ignoreFails, String setting, Runnable runnable, Runnable errorCleanUpRunnable) {
		if (setting.toLowerCase().startsWith("cron: ")) {
			return create(name, prioritized, ignoreFails, setting.substring("cron: ".length()), runnable, errorCleanUpRunnable);
		} else if (setting.toLowerCase().startsWith("tick: ")) {
			try {
				return create(name, prioritized, ignoreFails, Integer.parseInt(setting.substring("tick: ".length())), runnable, errorCleanUpRunnable);
			} catch (NumberFormatException ignored) {
			}
		}

		return create(name, prioritized, ignoreFails, 720, runnable, errorCleanUpRunnable);
	}

	private static Schedule create(String name, boolean prioritized, boolean ignoreFails, String cron, Runnable runnable, Runnable errorCleanUpRunnable) {
		return new CronSchedule(name, prioritized, ignoreFails, cron, runnable, errorCleanUpRunnable);
	}

	private static Schedule create(String name, boolean prioritized, boolean ignoreFails, int tickEvery, Runnable runnable, Runnable errorCleanUpRunnable) {
		return new TickSchedule(name, prioritized, ignoreFails, tickEvery, runnable, errorCleanUpRunnable);
	}
}
