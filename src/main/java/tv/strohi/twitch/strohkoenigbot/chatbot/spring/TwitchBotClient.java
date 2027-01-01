package tv.strohi.twitch.strohkoenigbot.chatbot.spring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.philippheuer.credentialmanager.domain.OAuth2Credential;
import com.github.philippheuer.events4j.api.domain.IDisposable;
import com.github.twitch4j.TwitchClient;
import com.github.twitch4j.TwitchClientBuilder;
import com.github.twitch4j.chat.events.channel.ChannelMessageEvent;
import com.github.twitch4j.chat.events.channel.RaidEvent;
import com.github.twitch4j.common.events.user.PrivateMessageEvent;
import com.github.twitch4j.events.ChannelClipCreatedEvent;
import com.github.twitch4j.events.ChannelGoLiveEvent;
import com.github.twitch4j.events.ChannelGoOfflineEvent;
import com.github.twitch4j.eventsub.events.ChannelAdBreakBeginEvent;
import com.github.twitch4j.helix.domain.Clip;
import com.github.twitch4j.helix.domain.ClipList;
import com.github.twitch4j.helix.domain.CreateClipList;
import com.github.twitch4j.helix.domain.Game;
import com.github.twitch4j.helix.domain.User;
import com.github.twitch4j.pubsub.events.AdsScheduleUpdateEvent;
import com.github.twitch4j.pubsub.events.RewardRedeemedEvent;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import tv.strohi.twitch.strohkoenigbot.chatbot.model.*;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Target;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.TwitchEvent;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.TwitchLiveEvent;
import tv.strohi.twitch.strohkoenigbot.data.model.Account;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.model.TwitchAccess;
import tv.strohi.twitch.strohkoenigbot.data.model.TwitchGoingLiveAlert;
import tv.strohi.twitch.strohkoenigbot.data.model.splatoon2.splatoondata.Splatoon2Clip;
import tv.strohi.twitch.strohkoenigbot.data.repository.AccountRepository;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;
import tv.strohi.twitch.strohkoenigbot.data.repository.TwitchAccessRepository;
import tv.strohi.twitch.strohkoenigbot.data.repository.TwitchGoingLiveAlertRepository;
import tv.strohi.twitch.strohkoenigbot.obs.ObsController;
import tv.strohi.twitch.strohkoenigbot.splatoonapi.results.ResultsExporter;
import tv.strohi.twitch.strohkoenigbot.utils.Constants;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.ScheduledService;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.ScheduleRequest;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.model.TickSchedule;

import javax.annotation.PreDestroy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Component
@Log4j2
public class TwitchBotClient implements ScheduledService {
	// a going live alert gets deleted after its twitch channel could not be found this often in a row
	public static final int MAX_FAILED_GO_LIVE_LOOKUPS = 10;

	private final static String STREAM_START_CONFIG = "TwitchBotClient_streamStartEpochMilli";
	private final static String STREAM_CHANNEL_ID_CONFIG = "TwitchBotClient_streamChannelId";

	private final static String PREVIOUS_STREAM_START_CONFIG = "TwitchBotClient_previousStreamStartEpochMilli";
	private final static String PREVIOUS_STREAM_END_CONFIG = "TwitchBotClient_previousStreamEndEpochMilli";
	private final static String PREVIOUS_STREAM_PAUSE = "TwitchBotClient_pause";

	private final List<Consumer<ChannelGoLiveEvent>> goingLiveAlertConsumers = new ArrayList<>();

	private static Instant lastClipCreatedTime = Instant.now();

	@Getter
	private Instant wentLiveTime = null;

	private Instant nextWentLiveTimeUpdateAllowed = Instant.now();

	private void setWentLiveTime(Instant newWentLiveTime) {
		if (newWentLiveTime == null || Instant.now().isAfter(nextWentLiveTimeUpdateAllowed)) {
			wentLiveTime = newWentLiveTime;
			nextWentLiveTimeUpdateAllowed = Instant.now().plus(2, ChronoUnit.MINUTES);

			logQueuer.infoQueue(
				log,
				"wentLiveTime was set to `%s`%s, nextWentLiveTimeUpdateAllowed was set to `%s`",
				wentLiveTime,
				wentLiveTime != null ? String.format(" (epoch milli: `%d`)", wentLiveTime.toEpochMilli()) : "",
				nextWentLiveTimeUpdateAllowed);
		}
	}

	private final LogQueuer logQueuer;

	public void forceLive() {
		setWentLiveTime(Instant.now());
	}

	public void forceOffline() {
		setWentLiveTime(null);
	}

	private final Map<TwitchClient, TwitchClientSentAds> adNotifications = new HashMap<>();

	private final List<TwitchAccessInformation> twitchClients = new ArrayList<>();

	public TwitchClient getMessageClient() {
		return twitchClients.stream()
			.filter(tc -> tc.getAccess().getUseForMessages())
			.findFirst()
			.map(TwitchAccessInformation::getClient)
			.orElse(null);
	}

	public TwitchAccessInformation getMessageConnection() {
		return twitchClients.stream()
			.filter(tc -> tc.getAccess().getUseForMessages())
			.findFirst()
			.orElse(null);
	}

	public Optional<TwitchClient> getClient(String userId) {
		return twitchClients.stream()
			.filter(tc -> Objects.equals(tc.getAccess().getUserId(), userId))
			.findFirst()
			.map(TwitchAccessInformation::getClient);
	}

	private static ResultsExporter resultsExporter;

	private final Map<String, Queue<ChannelClipCreatedEvent>> createdClips = Map.of("strohkoenig", new LinkedList<>(), "stroh_ohne_i", new LinkedList<>());

	public Optional<ChannelClipCreatedEvent> pollCreatedClip(String channelName) {
		if (Constants.ALL_TWITCH_CHANNEL_NAMES.contains(channelName)) {
			var list = createdClips.get(channelName);

			return Optional.ofNullable(list.poll());
		}

		return Optional.empty();
	}

	private final Queue<TwitchClientGoLiveChannel> goLiveEventsToChange = new LinkedList<>();
	private final List<String> registeredGoLiveChannels = new ArrayList<>();

	@Setter
	private boolean fakeDebug = false;

	private String lastStateNonce = null;

	private final AccountRepository accountRepository;

	private final ApplicationEventPublisher eventPublisher;

	public static void setResultsExporter(ResultsExporter resultsExporter) {
		TwitchBotClient.resultsExporter = resultsExporter;
	}

	private final TwitchAccessRepository twitchAccessRepository;
	private final TwitchGoingLiveAlertRepository twitchGoingLiveAlertRepository;
	private final ConfigurationRepository configurationRepository;

	@Autowired
	public TwitchBotClient(TwitchGoingLiveAlertRepository twitchGoingLiveAlertRepository,
						   ConfigurationRepository configurationRepository,
						   TwitchAccessRepository twitchAccessRepository,
						   LogQueuer logQueuer,
						   AccountRepository accountRepository, ApplicationEventPublisher eventPublisher) {
		this.twitchGoingLiveAlertRepository = twitchGoingLiveAlertRepository;
		this.configurationRepository = configurationRepository;
		this.twitchAccessRepository = twitchAccessRepository;

		this.logQueuer = logQueuer;
		this.accountRepository = accountRepository;
		this.eventPublisher = eventPublisher;

		twitchAccessRepository.findByUseForMessages(true)
			.ifPresent(access -> {
				var refreshedAccessToken = refreshAccessToken(access);

				if (refreshedAccessToken != null) {
					access.setAccessToken(refreshedAccessToken.getAccessToken());
					access.setRefreshToken(refreshedAccessToken.getRefreshToken());
					access.setExpiresAt(Instant.now().plusSeconds(refreshedAccessToken.getExpiresIn()));
					twitchAccessRepository.save(access);

//					logSender.queueLogs(logger, String.format("refreshed access token for user **%s**. New token will be valid until <t:%d:D> <t:%d:T> (<t:%d:R>).",
//						access.getPreferredUsername(),
//						access.getExpiresAt().getEpochSecond(),
//						access.getExpiresAt().getEpochSecond(),
//						access.getExpiresAt().getEpochSecond()));
				}

				var newBotCredential = new OAuth2Credential("twitch", access.getAccessToken(), access.getRefreshToken(), access.getUserId(), access.getPreferredUsername(), Math.toIntExact(Duration.between(Instant.now(), access.getExpiresAt()).toSeconds()), access.getScopesList(), null);
				var twitchClient = initializeClient(newBotCredential, access);

				twitchClients.add(new TwitchAccessInformation(access, twitchClient, newBotCredential));

				final var liveChannelId = configurationRepository.findByConfigName(STREAM_CHANNEL_ID_CONFIG);
				final var liveChannelEpochMilli = configurationRepository.findByConfigName(STREAM_START_CONFIG);

				if (liveChannelId.isPresent() && liveChannelEpochMilli.isPresent()) {
					goLive(liveChannelId.get().getConfigValue(), Instant.ofEpochMilli(Long.parseLong(liveChannelEpochMilli.get().getConfigValue())));
				}
			});
	}

	public void addGoingLiveAlertConsumer(Consumer<ChannelGoLiveEvent> consumer) {
		if (!goingLiveAlertConsumers.contains(consumer)) {
			goingLiveAlertConsumers.add(consumer);
		}
	}

	IDisposable goLiveListener;
	IDisposable goOfflineListener;

	public TwitchClient initializeClient(OAuth2Credential botCredential, TwitchAccess access) {
		if (botCredential == null) return null;

		try {
			var clientId = configurationRepository.findByConfigName("twitchClientId")
				.map(Configuration::getConfigValue)
				.orElse(null);

			var clientSecret = configurationRepository.findByConfigName("twitchClientPassword")
				.map(Configuration::getConfigValue)
				.orElse(null);

			var client = TwitchClientBuilder.builder()
				.withTimeout(10000)

				.withClientId(clientId)
				.withClientSecret(clientSecret)
				.withRedirectUrl("http://localhost:8080/twitch-api")

				.withDefaultAuthToken(botCredential)
				.withChatAccount(botCredential)

				.withEnableChat(true)
				.withEnableHelix(true)
				.withEnablePubSub(true)
				.withEnableEventSocket(true)
//				.withEnableGraphQL(true) // apparently experimental
				.build();

			if (access.getUseForMessages()) {
				for (var channelName : Constants.ALL_TWITCH_CHANNEL_NAMES) {
					client.getChat().joinChannel(channelName);
					if (client.getChat().isChannelJoined(channelName)) {
						client.getChat().sendMessage(channelName, "Bot started. Hi! DinoDance");
					}

					goLiveEventsToChange.add(new TwitchClientGoLiveChannel(client, channelName, true));

					client.getClientHelper().enableStreamEventListener(channelName);
					client.getClientHelper().enableFollowEventListener(channelName);
					client.getClientHelper().enableClipEventListener(channelName);

					client.getPubSub().listenForChannelPointsRedemptionEvents(botCredential, access.getUserId());
					client.getEventManager().onEvent(
						RewardRedeemedEvent.class,
						event -> eventPublisher.publishEvent(new TwitchEvent(this, event)));
				}

				var allAlerts = twitchGoingLiveAlertRepository.findAll().stream().map(TwitchGoingLiveAlert::getTwitchChannelName).distinct().collect(Collectors.toList());
//				logSender.queueLogs(logger, String.format("number of twitch alerts to watch over: %d", allAlerts.size()));

				for (var alertChannelName : allAlerts) {
					goLiveEventsToChange.add(new TwitchClientGoLiveChannel(client, alertChannelName, true));
				}

				goLiveListener = client.getEventManager().onEvent(ChannelGoLiveEvent.class, event -> {
					log.info(String.format("alert fired for channel: %s", event.getChannel().getName()));
					for (var consumer : goingLiveAlertConsumers) {
						consumer.accept(event);
					}

					if (Constants.ALL_TWITCH_CHANNEL_NAMES.contains(event.getChannel().getName())) {
						logQueuer.infoQueue(log, String.format("going live for channel: %s", event.getChannel().getName()));
						goLive(event.getChannel().getId());
					}
				});

				goOfflineListener = client.getEventManager().onEvent(ChannelGoOfflineEvent.class, event -> {
					if (Constants.ALL_TWITCH_CHANNEL_NAMES.contains(event.getChannel().getName())) {
						logQueuer.infoQueue(log, String.format("going offline for channel: %s", event.getChannel().getName()));
						goOffline(event.getChannel().getId());
					}
				});

				client.getEventManager().onEvent(ChannelClipCreatedEvent.class, event -> {
					var channelName = event.getChannel().getName();
					if (Constants.ALL_TWITCH_CHANNEL_NAMES.contains(channelName)) {
						log.info("Adding clip for channel {}, url {}", event.getChannel().getName(), event.getClip().getUrl());
						createdClips.get(channelName).add(event);
					}
				});

				client.getEventManager().onEvent(
					RaidEvent.class,
					event -> eventPublisher.publishEvent(new TwitchEvent(this, event)));

				client.getEventManager().onEvent(
					ChannelMessageEvent.class,
					event -> eventPublisher.publishEvent(new TwitchEvent(this, event)));

				client.getEventManager().onEvent(
					PrivateMessageEvent.class,
					event -> eventPublisher.publishEvent(new TwitchEvent(this, event)));

				logQueuer.infoQueue(log, "fully connected twitch bot client for messages");
			} else {
				client.getEventManager().onEvent(ChannelAdBreakBeginEvent.class, this::reactToAdBreakBeginEvent);
				client.getEventManager().onEvent(AdsScheduleUpdateEvent.class, this::reactToAdScheduleEvent);

				logQueuer.infoQueue(log, "fully connected twitch bot client for live channel");
			}

//			logSender.queueLogs(logger, "fully connected twitch bot client");

			return client;
		} catch (Exception ex) {
			logQueuer.infoQueue(log, String.format("something in twitch bot client went wrong, message: `%s`. see logs for details", ex.getMessage()));
			log.error(ex);
		}

		return null;
	}

	public void goOffline(String channelId) {
		logQueuer.infoQueue(log, "TwitchBotClient.goOffline() was called");

		triggerUnpause();

		configurationRepository.save(
			configurationRepository.findByConfigName(PREVIOUS_STREAM_END_CONFIG)
				.orElseGet(() -> configurationRepository.save(
					Configuration.builder()
						.configName(PREVIOUS_STREAM_END_CONFIG)
						.configValue(String.format("%d", Instant.now().toEpochMilli()))
						.build()
				))
				.toBuilder()
				.configValue(String.format("%d", Instant.now().toEpochMilli()))
				.build());

		setWentLiveTime(null);

		configurationRepository.deleteAll(configurationRepository.findAllByConfigName(STREAM_CHANNEL_ID_CONFIG));
		configurationRepository.deleteAll(configurationRepository.findAllByConfigName(STREAM_START_CONFIG));

		ObsController.setIsLive(false);

		if (resultsExporter != null) {
			Account account = accountRepository.findByTwitchUserId(channelId).orElse(null);
			resultsExporter.stop(account);
		}

		eventPublisher.publishEvent(new TwitchEvent(this, new TwitchLiveEvent(false)));

		logQueuer.infoQueue(log, "Went offline");
	}

	public void goLive(String channelId) {
		goLive(channelId, Instant.now());
	}

	public void goLive(String channelId, Instant startTime) {
		logQueuer.infoQueue(log, "TwitchBotClient.goLive() was called with channelId = %s and startTime = `%s`%s",
			channelId,
			startTime,
			startTime != null ? String.format(" (epoch milli: `%d`)", startTime.toEpochMilli()) : "");

		// After a bot restart, the running stream is restored through this method with its saved start time.
		// Its pauses must survive that, only a new stream starts without pauses.
		final var restoresRunningStream = configurationRepository.findByConfigName(STREAM_START_CONFIG)
			.map(Configuration::getConfigValue)
			.filter(savedStart -> isSameStreamStart(savedStart, startTime))
			.isPresent();

		setWentLiveTime(startTime);

		configurationRepository.deleteAll(configurationRepository.findAllByConfigName(PREVIOUS_STREAM_END_CONFIG));

		configurationRepository.save(
			configurationRepository.findByConfigName(STREAM_CHANNEL_ID_CONFIG)
				.orElseGet(() -> configurationRepository.save(
					Configuration.builder()
						.configName(STREAM_CHANNEL_ID_CONFIG)
						.configValue(channelId)
						.build()
				))
				.toBuilder()
				.configValue(channelId)
				.build());

		configurationRepository.save(
			configurationRepository.findByConfigName(STREAM_START_CONFIG)
				.orElseGet(() -> configurationRepository.save(
					Configuration.builder()
						.configName(STREAM_START_CONFIG)
						.configValue(String.format("%d", wentLiveTime.toEpochMilli()))
						.build()
				))
				.toBuilder()
				.configValue(String.format("%d", wentLiveTime.toEpochMilli()))
				.build());

		configurationRepository.save(
			configurationRepository.findByConfigName(PREVIOUS_STREAM_START_CONFIG)
				.orElseGet(() -> configurationRepository.save(
					Configuration.builder()
						.configName(PREVIOUS_STREAM_START_CONFIG)
						.configValue(String.format("%d", wentLiveTime.toEpochMilli()))
						.build()
				))
				.toBuilder()
				.configValue(String.format("%d", wentLiveTime.toEpochMilli()))
				.build());

		if (!restoresRunningStream) {
			configurationRepository.deleteAll(configurationRepository.findAllByConfigName(PREVIOUS_STREAM_PAUSE));
		}

		ObsController.setIsLive(true);

		if (resultsExporter != null) {
			Account account = accountRepository.findByTwitchUserId(channelId).orElse(null);
			resultsExporter.start(account);
		}

		try {
			eventPublisher.publishEvent(new TwitchEvent(this, new TwitchLiveEvent(false)));
		} catch (Exception ignored) {
		}
	}

	public Instant getPreviousStreamStartTime() {
		return Instant.ofEpochMilli(
			Long.parseLong(
				configurationRepository.findByConfigName(PREVIOUS_STREAM_START_CONFIG)
					.orElseGet(() -> configurationRepository.save(
						Configuration.builder()
							.configName(PREVIOUS_STREAM_START_CONFIG)
							.configValue(String.format("%d", Instant.now().toEpochMilli()))
							.build()
					))
					.getConfigValue()));
	}

	public Instant getPreviousStreamEndTime() {
		return configurationRepository.findByConfigName(PREVIOUS_STREAM_END_CONFIG)
			.map(c -> Instant.ofEpochMilli(Long.parseLong(c.getConfigValue())))
			.orElse(null);
	}

	/**
	 * @return true if the saved stream start (epoch milli) is the given start time, i.e. the running
	 * stream is restored (e.g. after a bot restart) instead of a new one starting
	 */
	static boolean isSameStreamStart(String savedStartEpochMilli, Instant startTime) {
		if (savedStartEpochMilli == null || startTime == null) {
			return false;
		}

		try {
			return Long.parseLong(savedStartEpochMilli.trim()) == startTime.toEpochMilli();
		} catch (NumberFormatException e) {
			return false;
		}
	}

	// Pauses are stored as "<start epoch milli>" while open and "<start>;<end>" once closed. The open one is
	// searched directly: the database doesn't return the entries in a fixed order, so "the last entry"
	// wasn't always the newest pause. synchronized, so two quick pause requests can't open two pauses.
	private List<Configuration> findOpenPauses() {
		return configurationRepository.findAllByConfigName(PREVIOUS_STREAM_PAUSE).stream()
			.filter(pause -> !pause.getConfigValue().contains(";"))
			.sorted(Comparator.comparing(pause -> Long.parseLong(pause.getConfigValue().trim())))
			.collect(Collectors.toList());
	}

	public synchronized void triggerPause() {
		if (findOpenPauses().isEmpty()) {
			final var pauseStart = Instant.now();

			logQueuer.infoQueue(log, "triggered pause at `%s` (epoch milli: `%d`)", pauseStart, pauseStart.toEpochMilli());
			configurationRepository.save(Configuration.builder()
				.configName(PREVIOUS_STREAM_PAUSE)
				.configValue(String.format("%d", pauseStart.toEpochMilli()))
				.build());
		}
	}

	public synchronized void triggerUnpause() {
		final var openPauses = findOpenPauses();

		if (!openPauses.isEmpty()) {
			final var pauseEnd = Instant.now();

			logQueuer.infoQueue(log, "triggered pause end at `%s` (epoch milli: `%d`)", pauseEnd, pauseEnd.toEpochMilli());

			// normally there's exactly one. If several were left open, the earliest one ends now and the others
			// end right where they started: overlapping pauses would be subtracted twice from the stream time.
			final var closedPauses = new ArrayList<Configuration>();
			for (int i = 0; i < openPauses.size(); i++) {
				final var pause = openPauses.get(i);
				final var end = i == 0 ? String.format("%d", pauseEnd.toEpochMilli()) : pause.getConfigValue().trim();

				closedPauses.add(pause.toBuilder()
					.configValue(String.format("%s;%s", pause.getConfigValue().trim(), end))
					.build());
			}

			configurationRepository.saveAll(closedPauses);
		}
	}

	public List<Instant[]> getPauses() {
		return configurationRepository.findAllByConfigName(PREVIOUS_STREAM_PAUSE).stream()
			.map(c -> {
				var split = c.getConfigValue().split(";");

				return new Instant[]{
					Instant.ofEpochMilli(Long.parseLong(split[0])),
					split.length == 2 ? Instant.ofEpochMilli(Long.parseLong(split[1])) : null
				};
			})
			.collect(Collectors.toList());
	}

	public String getAuthCodeGrantFlowUrl(String redirectUri) {
		var scopes = List.of(
			"openid",
			"analytics:read:extensions",
			"analytics:read:games",
			"bits:read",
			"channel_editor",
			"channel:manage:ads",
			"channel:read:ads",
			"channel:manage:broadcast",
			"channel:read:charity",
			"channel:edit:commercial",
			"channel:read:editors",
			"channel:manage:extensions",
			"channel:read:goals",
			"channel:read:guest_star",
			"channel:manage:guest_star",
			"channel:read:hype_train",
			"channel:manage:moderators",
			"channel:read:polls",
			"channel:manage:polls",
			"channel:read:predictions",
			"channel:manage:predictions",
			"channel:manage:raids",
			"channel:read:redemptions",
			"channel:manage:redemptions",
			"channel:manage:schedule",
			"channel:read:stream_key",
			"channel:read:subscriptions",
			"channel:manage:videos",
			"channel:read:vips",
			"channel:manage:vips",
			"clips:edit",
			"moderation:read",
			"moderator:manage:announcements",
			"moderator:manage:automod",
			"moderator:read:automod_settings",
			"moderator:manage:automod_settings",
			"moderator:manage:banned_users",
			"moderator:read:blocked_terms",
			"moderator:manage:blocked_terms",
			"moderator:manage:chat_messages",
			"moderator:read:chat_settings",
			"moderator:manage:chat_settings",
			"moderator:read:chatters",
			"moderator:read:followers",
			"moderator:read:guest_star",
			"moderator:manage:guest_star",
			"moderator:read:shield_mode",
			"moderator:manage:shield_mode",
			"moderator:read:shoutouts",
			"moderator:manage:shoutouts",
			"moderator:read:unban_requests",
			"moderator:manage:unban_requests",
			"user:edit",
			"user:edit:follows",
			"user:read:blocked_users",
			"user:manage:blocked_users",
			"user:read:broadcast",
			"user:manage:chat_color",
			"user:read:email",
			"user:read:emotes",
			"user:read:follows",
			"user:read:moderated_channels",
			"user:read:subscriptions",
			"user:manage:whispers",
			"channel:bot",
			"channel:moderate",
			"chat:edit",
			"chat:read",
			"user:bot",
			"user:read:chat",
			"user:write:chat",
			"whispers:read",
			"whispers:edit");

		var scopeString = scopes.stream()
			.map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8))
			.reduce((a, b) -> String.format("%s+%s", a, b))
			.orElse("");

		lastStateNonce = UUID.randomUUID().toString();

		if (redirectUri == null || redirectUri.isBlank()) {
			redirectUri = "http://localhost:8080/twitch-api";
		}

		var claimsRequestParam = "";
		try {
			claimsRequestParam = String.format("&claims=%s", new ObjectMapper().writeValueAsString(new TwitchClaims(new TwitchClaims.TwitchClaimsIdToken())));
		} catch (JsonProcessingException e) {
			log.error("could not parse TwitchClaims wtf", e);
		}

		return String.format("https://id.twitch.tv/oauth2/authorize" +
			"?response_type=code" +
			"%s" +
			"&client_id=xriad8eh1sxcxhoheewxe8l7ppzg50" +
			"&redirect_uri=%s" +
			"&scope=%s" +
			"&state=%s" +
			"&nonce=%s", claimsRequestParam, redirectUri, scopeString, lastStateNonce, lastStateNonce);
	}

	public void joinChannel(String channelName) {
		twitchClients.stream()
			.filter(c -> c.getAccess().getUseForMessages())
			.findFirst()
			.ifPresent(connection -> {
				var client = connection.getClient();

				if (!client.getChat().isChannelJoined(channelName)) {
					client.getChat().joinChannel(channelName);
					client.getChat().sendMessage(channelName, "I'm here now, hi! DinoDance");

					client.getHelix().getUsers(null, null, Collections.singletonList(channelName)).execute().getUsers().stream()
						.findFirst()
						.ifPresent(user -> client.getPubSub().listenForChannelPointsRedemptionEvents(connection.getToken(), user.getId()));
				}
			});
	}

	public void leaveChannel(String channelName) {
		twitchClients.stream()
			.filter(c -> c.getAccess().getUseForMessages())
			.findFirst()
			.ifPresent(connection -> {
				var client = connection.getClient();
				if (client.getChat().isChannelJoined(channelName)) {
					client.getChat().sendMessage(channelName, "I'm leaving now, bye! DinoDance");
					client.getChat().leaveChannel(channelName);
				}
			});
	}

	public void enableGoingLiveEvent(String channelName) {
		twitchClients.stream()
			.filter(c -> c.getAccess().getUseForMessages())
			.findFirst()
			.ifPresent(connection -> {
				var client = connection.getClient();
				goLiveEventsToChange.add(new TwitchClientGoLiveChannel(client, channelName, true));
			});
	}

	public void disableGoingLiveEvent(String channelName) {
		twitchClients.stream()
			.filter(c -> c.getAccess().getUseForMessages())
			.findFirst()
			.ifPresent(connection -> {
				var client = connection.getClient();
				goLiveEventsToChange.add(new TwitchClientGoLiveChannel(client, channelName, false));
			});
	}

	public boolean isChannelJoined(String channelName) {
		return twitchClients.stream()
			.filter(c -> c.getAccess().getUseForMessages())
			.findFirst()
			.map(connection -> {
				var client = connection.getClient();
				return client.getChat().isChannelJoined(channelName);
			})
			.orElse(false);
	}

	public boolean isLive(String channelId) {
		if (fakeDebug) {
			Account account = accountRepository.findByTwitchUserId(channelId).stream().findFirst().orElse(null);

			if (account != null && account.getIsMainAccount() != null && account.getIsMainAccount()) {
				return true;
			}
		}

		return isLiveIgnoreDebug(channelId);
	}

	public boolean isLiveIgnoreDebug(String channelId) {
		var client = getMessageClient();

		return channelId != null
			&& !channelId.isBlank()
			&&
			(client != null && !client.getHelix().getStreams(null, null, null, null, null, null, Collections.singletonList(channelId), null)
				.execute()
				.getStreams().isEmpty());
	}

	public Splatoon2Clip createClip(String message, String channelId, boolean isGoodPlay) {
		if (!isLiveIgnoreDebug(channelId)) {
			log.warn("Can't create clip -> stream not running");
			return null;
		}

		if (channelId == null || channelId.isBlank()) {
			log.warn("Can't create clip -> channel not found");
			return null;
		}

		if (Instant.now().isBefore(lastClipCreatedTime.plus(20, ChronoUnit.SECONDS))) {
			log.warn("Can't create clip -> a clip has already been created in the last 20 seconds");
			log.warn("Current time: {} - last created Clip: {}", Instant.now(), lastClipCreatedTime);
			return null;
		}

		lastClipCreatedTime = Instant.now();
		log.info("Creating clip at time: {}", lastClipCreatedTime);

		Splatoon2Clip clip = null;

		try {
			var connection = getMessageConnection();
			if (connection == null) {
				log.warn("Can't create clip -> there is no twitch client!!");
				return null;
			}

			CreateClipList newClip = connection.getClient().getHelix().createClip(connection.getToken().getAccessToken(), channelId, false).execute();

			List<String> ids = new ArrayList<>();
			newClip.getData().forEach(c -> ids.add(c.getId()));

			log.info("Created clip ids: {}", ids);

			if (!ids.isEmpty()) {
				String id = ids.get(0);

				ClipList list;
				int attempt = 1;

				while ((list = connection.getClient().getHelix().getClips(null, null, null, List.of(id), null, null, null, null, null, null)
					.execute()).getData().isEmpty()) {
					try {
						if (attempt > 1) {
							log.info("attempt number: {}", attempt);
						}
						attempt++;
						Thread.sleep(1000);
					} catch (Exception ignored) {
					}
				}

				if (!list.getData().isEmpty()) {
					Clip loadedClip = list.getData().get(0);

					clip = new Splatoon2Clip();
					clip.setStartTime(loadedClip.getCreatedAtInstant().getEpochSecond() - 30);
					clip.setEndTime(loadedClip.getCreatedAtInstant().getEpochSecond());
					clip.setDescription(message);
					clip.setIsGoodPlay(isGoodPlay);
					clip.setClipUrl(loadedClip.getUrl());

					log.info("Created clip: {}", clip);
				} else {
					log.warn("Couldn't load the clip with id: {}", ids.get(0));
				}
			} else {
				log.warn("Didn't receive any clip ids!!");
			}
		} catch (Exception ex) {
			// for example: Stream is not live
			log.error("clip creation failed due to an exception");
			log.error(ex);
		}

		return clip;
	}

	public Optional<String> getGameName(String gameId) {
		var client = getMessageClient();
		if (client == null) {
			return Optional.empty();
		}

		return client.getHelix().getGames(null, List.of(gameId), null, null).execute().getGames().stream()
			.map(Game::getName)
			.findFirst();
	}

	@PreDestroy
	public void stop() {
		if (resultsExporter != null) {
			resultsExporter.stop();
		}

		if (goLiveListener != null) {
			if (!goLiveListener.isDisposed()) {
				goLiveListener.dispose();
			}

			goLiveListener = null;
		}

		if (goOfflineListener != null) {
			if (!goOfflineListener.isDisposed()) {
				goOfflineListener.dispose();
			}

			goOfflineListener = null;
		}

		while (!twitchClients.isEmpty()) {
			var client = twitchClients.remove(0);
			if (client != null) {
				disconnectClient(client.getClient());
			}
		}
	}

	private void disconnectClient(TwitchClient twitchClient) {
		for (var channelName : Constants.ALL_TWITCH_CHANNEL_NAMES) {
			if (twitchClient.getChat().isChannelJoined(channelName)) {
				twitchClient.getChat().sendMessage(channelName, "Stopping Bot. Bye! DinoDance");
				twitchClient.getChat().leaveChannel(channelName);
			}
		}

		twitchClient.getEventManager().getActiveSubscriptions().forEach(IDisposable::dispose);
		twitchClient.getEventManager().close();
		twitchClient.close();
	}

	public boolean connectAccount(String state, String code) {
		if (!Objects.equals(lastStateNonce, state)) {
			return false;
		}

		var clientId = configurationRepository.findByConfigName("twitchClientId")
			.map(Configuration::getConfigValue)
			.orElse(null);

		var clientSecret = configurationRepository.findByConfigName("twitchClientPassword")
			.map(Configuration::getConfigValue)
			.orElse(null);

		if (clientId == null || clientSecret == null) {
			return false;
		}

		var body = String.format("client_id=%s" +
			"&client_secret=%s" +
			"&code=%s" +
			"&grant_type=authorization_code" +
			"&redirect_uri=http://localhost:8080/twitch-api", clientId, clientSecret, code);

		var token = postOauthToken(body);

		if (token != null) {
			HttpHeaders headers = new HttpHeaders();
			headers.setContentType(MediaType.APPLICATION_JSON);
			headers.setBearerAuth(token.getAccessToken());
			var idToken = getUserInfo(headers);

			if (idToken != null) {
				var twitchAccess = twitchAccessRepository.findByUserId(idToken.getSub())
					.orElse(new TwitchAccess())
					.toBuilder()
					.accessToken(token.getAccessToken())
					.idToken(token.getIdToken())
					.refreshToken(token.getRefreshToken())
					.userId(idToken.getSub())
					.preferredUsername(idToken.getPreferredUsername())
					.email(idToken.getEmail())
					.emailVerified(idToken.getEmailVerified())
					.picture(idToken.getPicture())
					.updatedAt(idToken.getUpdatedAtAsDate())
					.expiresAt(Instant.now().plusSeconds(token.getExpiresIn()))
					.build();

				twitchAccess.setScopes(token.getScope());
				twitchAccess.setUseForMessages(Optional.ofNullable(twitchAccess.getUseForMessages()).orElse(false) || twitchAccessRepository.findAll().isEmpty());

				twitchAccess = twitchAccessRepository.save(twitchAccess);

				var oldTwitchAccessInformation = twitchClients.stream().filter(tc -> Objects.equals(tc.getAccess().getUserId(), idToken.getSub())).findFirst();
				oldTwitchAccessInformation.ifPresent(info -> {
					disconnectClient(info.getClient());
					twitchClients.remove(info);
				});

				var newBotCredential = new OAuth2Credential("twitch", token.getAccessToken(), token.getRefreshToken(), idToken.getSub(), idToken.getPreferredUsername(), token.getExpiresIn(), token.getScope(), null);
				var twitchClient = initializeClient(newBotCredential, twitchAccess);

				twitchClients.add(new TwitchAccessInformation(twitchAccess, twitchClient, newBotCredential));
			}


			return true;
		}

		return false;
	}

	private TwitchIdTokenResponse getUserInfo(HttpHeaders headers) {
		RestTemplate restTemplate = new RestTemplate();

		var entity = new HttpEntity<>(headers);

		var response = restTemplate.exchange(
			"https://id.twitch.tv/oauth2/userinfo",
			HttpMethod.GET,
			entity,
			new ParameterizedTypeReference<TwitchIdTokenResponse>() {
			});

		if (response.getStatusCode().is2xxSuccessful()) {
			return response.getBody();
		} else {
			return null;
		}
	}

	private TwitchAccessTokenResponse postOauthToken(String body) {
		RestTemplate restTemplate = new RestTemplate();

		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

		var entity = new HttpEntity<>(body, headers);

		var response = restTemplate.exchange(
			"https://id.twitch.tv/oauth2/token",
			HttpMethod.POST,
			entity,
			new ParameterizedTypeReference<TwitchAccessTokenResponse>() {
			});

		if (response.getStatusCode().is2xxSuccessful()) {
			return response.getBody();
		} else {
			return null;
		}
	}

	private TwitchAccessTokenResponse refreshAccessToken(TwitchAccess access) {
		var clientId = configurationRepository.findByConfigName("twitchClientId")
			.map(Configuration::getConfigValue)
			.orElse(null);

		var clientSecret = configurationRepository.findByConfigName("twitchClientPassword")
			.map(Configuration::getConfigValue)
			.orElse(null);

		if (clientId == null || clientSecret == null) {
			return null;
		}

		var body = String.format("client_id=%s" +
			"&client_secret=%s" +
			"&grant_type=refresh_token" +
			"&refresh_token=%s", clientId, clientSecret, access.getRefreshToken());

		RestTemplate restTemplate = new RestTemplate();

		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

		var entity = new HttpEntity<>(body, headers);

		var response = restTemplate.exchange(
			"https://id.twitch.tv/oauth2/token",
			HttpMethod.POST,
			entity,
			new ParameterizedTypeReference<TwitchAccessTokenResponse>() {
			});

		if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
			return response.getBody();
		} else {
			return null;
		}
	}

	private void initializeOneClient() {
		twitchAccessRepository.findAll().stream()
			.filter(access -> twitchClients.stream().noneMatch(client -> client.getAccess().getId() == access.getId()))
			.findFirst()
			.ifPresent(access -> {
				var refreshedAccessToken = refreshAccessToken(access);

				if (refreshedAccessToken != null) {
					access.setAccessToken(refreshedAccessToken.getAccessToken());
					access.setRefreshToken(refreshedAccessToken.getRefreshToken());
					access.setExpiresAt(Instant.now().plusSeconds(refreshedAccessToken.getExpiresIn()));
					twitchAccessRepository.save(access);

//					logSender.queueLogs(logger, String.format("refreshed access token for user **%s**. New token will be valid until <t:%d:D> <t:%d:T> (<t:%d:R>).",
//						access.getPreferredUsername(),
//						access.getExpiresAt().getEpochSecond(),
//						access.getExpiresAt().getEpochSecond(),
//						access.getExpiresAt().getEpochSecond()));
				}

				var newBotCredential = new OAuth2Credential("twitch", access.getAccessToken(), access.getRefreshToken(), access.getUserId(), access.getPreferredUsername(), Math.toIntExact(Duration.between(Instant.now(), access.getExpiresAt()).toSeconds()), access.getScopesList(), null);
				var twitchClient = initializeClient(newBotCredential, access);

				twitchClients.add(new TwitchAccessInformation(access, twitchClient, newBotCredential));
			});
	}

	private void refreshAccessTokens() {
		twitchClients.stream()
			.filter(tc -> tc.getAccess().getExpiresAt() == null || tc.getAccess().getExpiresAt().isBefore(Instant.now().plus(15, ChronoUnit.MINUTES)))
			.forEach(tc -> {
				log.info(String.format("refreshing access token for user **%s**...", tc.getAccess().getPreferredUsername()));

				var refreshedAccessToken = refreshAccessToken(tc.getAccess());

				if (refreshedAccessToken != null) {
					tc.getAccess().setAccessToken(refreshedAccessToken.getAccessToken());
					tc.getAccess().setRefreshToken(refreshedAccessToken.getRefreshToken());
					tc.getAccess().setExpiresAt(Instant.now().plusSeconds(refreshedAccessToken.getExpiresIn()));
					twitchAccessRepository.save(tc.getAccess());

					tc.getToken().setAccessToken(refreshedAccessToken.getAccessToken());
					tc.getToken().setRefreshToken(refreshedAccessToken.getRefreshToken());
					tc.getToken().setExpiresIn(refreshedAccessToken.getExpiresIn() - 10);

//					logSender.queueLogs(logger, String.format("refreshed access token for user **%s**. New token will be valid until <t:%d:D> <t:%d:T> (<t:%d:R>).",
//						tc.getAccess().getPreferredUsername(),
//						tc.getAccess().getExpiresAt().getEpochSecond(),
//						tc.getAccess().getExpiresAt().getEpochSecond(),
//						tc.getAccess().getExpiresAt().getEpochSecond()));
				}
			});
	}

	private void addOneGoLiveEvent() {
		var firstEntry = goLiveEventsToChange.poll();

		if (firstEntry != null) {
			if (firstEntry.isEnable()) {
				if (!registeredGoLiveChannels.contains(firstEntry.getChannelName())) {
					log.info(String.format("enabling twitch stream event listener for: %s", firstEntry.getChannelName()));
					enableGoLiveEventOrCountFailure(firstEntry);
				}
			} else {
				if (registeredGoLiveChannels.contains(firstEntry.getChannelName())) {
					logQueuer.infoQueue(log, String.format("disabling twitch stream event listener for: %s", firstEntry.getChannelName()));
					firstEntry.getClient().getClientHelper().disableStreamEventListener(firstEntry.getChannelName());
					registeredGoLiveChannels.remove(firstEntry.getChannelName());
				}
			}
		}
	}

	/**
	 * Looks the channel up first (like ClientHelper.enableStreamEventListener(String) does), so a channel
	 * that doesn't exist can be told apart from one that is already registered or a Twitch API problem.
	 */
	private void enableGoLiveEventOrCountFailure(TwitchClientGoLiveChannel entry) {
		var channelName = entry.getChannelName();

		List<User> users;
		try {
			users = entry.getClient().getHelix().getUsers(null, null, List.of(channelName)).execute().getUsers();
		} catch (Exception ex) {
			// not the channel's fault, so it doesn't count as a failed lookup: try again later
			log.warn("Could not look up twitch channel '{}' for the stream event listener, trying again later", channelName, ex);
			goLiveEventsToChange.add(entry);
			return;
		}

		if (users.size() == 1) {
			var user = users.get(0);
			// false only means the channel was registered already
			entry.getClient().getClientHelper().enableStreamEventListener(user.getId(), user.getLogin());
			registeredGoLiveChannels.add(channelName);
			resetFailedGoLiveLookups(channelName);
		} else {
			countFailedGoLiveLookup(channelName);
		}
	}

	private void resetFailedGoLiveLookups(String channelName) {
		var alertsToReset = twitchGoingLiveAlertRepository.findByTwitchChannelName(channelName).stream()
			.filter(alert -> alert.getFailedLookupCount() > 0)
			.collect(Collectors.toList());

		alertsToReset.forEach(alert -> alert.setFailedLookupCount(0));
		twitchGoingLiveAlertRepository.saveAll(alertsToReset);
	}

	private void countFailedGoLiveLookup(String channelName) {
		var alerts = twitchGoingLiveAlertRepository.findByTwitchChannelName(channelName);

		if (alerts.isEmpty()) {
			log.error("Twitch channel '{}' could not be found, could not add it to the stream event listener!", channelName);
			return;
		}

		var failedLookups = alerts.stream().mapToInt(TwitchGoingLiveAlert::getFailedLookupCount).max().orElse(0) + 1;

		if (failedLookups < MAX_FAILED_GO_LIVE_LOOKUPS) {
			alerts.forEach(alert -> alert.setFailedLookupCount(failedLookups));
			twitchGoingLiveAlertRepository.saveAll(alerts);

			log.warn("Twitch channel '{}' could not be found for its going live alerts, failed {} of {} times", channelName, failedLookups, MAX_FAILED_GO_LIVE_LOOKUPS);
			return;
		}

		twitchGoingLiveAlertRepository.deleteAll(alerts);

		var deletedAlerts = alerts.stream()
			.map(alert -> String.format("- guild id `%d`, channel id `%d` (<#%d>), message: `%s`",
				alert.getGuildId(), alert.getChannelId(), alert.getChannelId(), alert.getNotificationMessage()))
			.collect(Collectors.joining("\n"));

		logQueuer.infoQueue(log, List.of(Target.adminTarget()), List.of(),
			"%s",
			String.format("## Deleted going live alerts of twitch channel `%s`\nThe channel could not be found %d times in a row, it was probably renamed or deleted. Deleted alerts:\n%s",
				channelName, failedLookups, deletedAlerts));
	}

	private void reactToAdScheduleEvent(AdsScheduleUpdateEvent event) {
		var channelName = twitchClients.stream()
			.filter(c -> Objects.equals(event.getChannelId(), c.getAccess().getUserId())).findFirst()
			.map(c -> c.getAccess().getPreferredUsername());

		if (channelName.isPresent() && Constants.ALL_TWITCH_CHANNEL_NAMES.contains(channelName.get())) {
			event.getData().getAdSchedule().stream().reduce((a, b) -> a.getRunAtTime().isBefore(b.getRunAtTime()) ? a : b)
				.ifPresent(ad -> {
					if (ad.getRunAtTime().isBefore(Instant.now())) {
						// Ads running, send !ads
						getMessageClient().getChat().sendMessage(channelName.get(), String.format("!ads @%s", channelName.get()));
					} else {
						// Ads soon, notify streamer via chat
						getMessageClient().getChat().sendMessage(channelName.get(), String.format("@%s AN AD BREAK WILL START SOON! Ads will start in %.2f minutes and will run for %.2f minutes.", channelName.get(), Duration.between(Instant.now(), ad.getRunAtTime()).toSeconds() / 60.0, ad.getDurationSeconds() / 60.0));
					}
				});
		}
	}

	private void reactToAdBreakBeginEvent(ChannelAdBreakBeginEvent event) {
		if (Constants.ALL_TWITCH_CHANNEL_NAMES.contains(event.getBroadcasterUserName())) {
			if (event.getStartedAt().isBefore(Instant.now())) {
				// Ads running, send !ads
				getMessageClient().getChat().sendMessage(event.getBroadcasterUserName(), String.format("!ads @%s", event.getBroadcasterUserName()));
			} else {
				// Ads soon, notify streamer via chat
				getMessageClient().getChat().sendMessage(event.getBroadcasterUserName(), String.format("@%s AN AD BREAK WILL START SOON! Ads will start in %.2f minutes and will run for %.2f minutes.", event.getBroadcasterUserName(), Duration.between(Instant.now(), event.getStartedAt()).toSeconds() / 60.0, event.getLengthSeconds() / 60.0));
			}

			logQueuer.infoQueue(log, "ad active notification sent via twitch event");
		}
	}

	private void sendAdNotifications() {
		twitchClients.stream()
			.filter(tc -> isLive(tc.getAccess().getUserId()))
			.forEach(tc -> {
				var result = tc.getClient().getHelix().getAdSchedule(null, tc.getAccess().getUserId()).execute();

				if (result != null) {
					var nextAdAt = result.get().getNextAdAt();
					var lastAdAt = result.get().getLastAdAt();
					var adLengthSeconds = result.get().getLengthSeconds();

					if (adLengthSeconds == null) {
						adLengthSeconds = 180;
					}

					if (nextAdAt != null && lastAdAt != null) {
						var notificationInfo = adNotifications.getOrDefault(tc.getClient(), new TwitchClientSentAds(tc.getAccess().getUserId(), null, null));

						var isAdActive = lastAdAt.isBefore(Instant.now())
							&& lastAdAt.plusSeconds(result.get().getLengthSeconds()).isAfter(Instant.now());

						if (isAdActive
							&& (notificationInfo.getLastAdIsActiveWarningSentAt() == null || notificationInfo.getLastAdIsActiveWarningSentAt().isBefore(lastAdAt))) {
							// Ads running, send !ads
							getMessageClient().getChat().sendMessage(tc.getAccess().getPreferredUsername(), String.format("!ads @%s", tc.getAccess().getPreferredUsername()));
							logQueuer.infoQueue(log, "ad active notification sent via scheduled service");
							adNotifications.put(tc.getClient(), notificationInfo.toBuilder().lastAdIsActiveWarningSentAt(Instant.now()).build());
						} else if (nextAdAt.isBefore(Instant.now().plus(5, ChronoUnit.MINUTES))
							&& nextAdAt.isAfter(Instant.now().minus(1, ChronoUnit.MINUTES))
							&& (notificationInfo.getLastAdComesUpWarningSentAt() == null || notificationInfo.getLastAdComesUpWarningSentAt().isBefore(nextAdAt.minus(5, ChronoUnit.MINUTES)))) {
							// Ads soon, notify streamer via chat
							getMessageClient().getChat().sendMessage(tc.getAccess().getPreferredUsername(), String.format("@%s AN AD BREAK WILL START SOON! Ads will start in %.2f minutes and will run for %.2f minutes.", tc.getAccess().getPreferredUsername(), Duration.between(Instant.now(), nextAdAt).toSeconds() / 60.0, adLengthSeconds / 60.0));
							logQueuer.infoQueue(log, "ad active notification sent via scheduled service");
							adNotifications.put(tc.getClient(), notificationInfo.toBuilder().lastAdComesUpWarningSentAt(Instant.now()).build());
						}
					}
				}
			});
	}

	@Override
	public List<ScheduleRequest> createScheduleRequests() {
		return List.of(ScheduleRequest.builder()
				.name("TwitchBotClient_initializeOneClient")
				.schedule(TickSchedule.getScheduleString(TickSchedule.everyMinutes(1)))
				.runnable(this::initializeOneClient)
				.build(),
			ScheduleRequest.builder()
				.name("TwitchBotClient_addOneGoLiveEventListener")
				.schedule(TickSchedule.getScheduleString(1))
				.runnable(this::addOneGoLiveEvent)
				.build(),
			ScheduleRequest.builder()
				.name("TwitchBotClient_refreshAccessTokens")
				.schedule(TickSchedule.getScheduleString(TickSchedule.everyMinutes(10)))
				.runnable(this::refreshAccessTokens)
				.build(),
			ScheduleRequest.builder()
				.name("TwitchBotClient_sendAdNotifications")
				.schedule(TickSchedule.getScheduleString(3))
				.runnable(this::sendAdNotifications)
				.build());
	}

	@Override
	public List<ScheduleRequest> createSingleRunRequests() {
		return List.of();
	}
}
