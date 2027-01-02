package tv.strohi.twitch.strohkoenigbot.splatoon3saver;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.*;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.lang.time.StopWatch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Component;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.ExceptionLogger;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.data.model.Account;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.repository.AccountRepository;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;
import tv.strohi.twitch.strohkoenigbot.rest.model.S3Tokens;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.S3CookieHandler;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.utils.S3RequestSender;
import tv.strohi.twitch.strohkoenigbot.splatoonapi.utils.RequestSender;
import tv.strohi.twitch.strohkoenigbot.utils.ComputerNameEvaluator;
import tv.strohi.twitch.strohkoenigbot.utils.DiscordChannelDecisionMaker;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static tv.strohi.twitch.strohkoenigbot.splatoon3saver.s3api.auth.S3Authenticator.SPLATOON3_WEBVIEWVERSION_CONFIG_NAME;

@Component
@RequiredArgsConstructor
public class S3ApiQuerySender {
	private final Logger logger = LogManager.getLogger(this.getClass().getSimpleName());
	private final S3RequestSender s3RequestSender;
	private final S3RequestKeyUtil requestKeyUtil;
	private final AccountRepository accountRepository;
	private final ConfigurationRepository configurationRepository;

	private final LogQueuer logQueuer;
	private final ExceptionLogger exceptionLogger;

	// only the first 401 and the first working request afterwards go to Discord, see S3TokenRejectionTracker
	private final S3TokenRejectionTracker tokenRejectionTracker = new S3TokenRejectionTracker(Duration.ofMinutes(5));

	public String queryS3Api(Account account, S3RequestKey key) {
		return queryS3Api(account, key, null, null);
	}

	public String queryS3Api(Account account, S3RequestKey key, String additionalHeader, String additionalContent) {
		var actionHash = requestKeyUtil.load(key);
		logger.info("Sending request for hash '{}', additional header  '{}' and additional content '{}'", actionHash, additionalHeader, additionalContent);

		var variables = new HashMap<>(key.getAdditionalVars());
		if (additionalHeader != null) {
			variables.put(additionalHeader, additionalContent);
		}

		return doRequest(account, actionHash, variables);
	}

	public String queryS3ApiPaged(Account account, S3RequestKey key, String id, int page, int first, String cursor) {
		var actionHash = requestKeyUtil.load(key);

		logger.info("Sending request for hash '{}', id  '{}', page '{}', first '{}' and cursor '{}'", actionHash, id, page, first, cursor);

		var variables = new HashMap<>(key.getAdditionalVars());
		variables.put("cursor", cursor);
		variables.put("first", first);
		variables.put("page", page);
		variables.put("id", id);

		return doRequest(account, actionHash, variables);
	}

	private String doRequest(Account account, String actionHash, Map<String, Object> variables) {
		var result = doRequest(account.getGTokenSplatoon3(), account.getBulletTokenSplatoon3(), actionHash, variables);

		if (result == null && DiscordChannelDecisionMaker.isLocalDebug()) {
			var botTokenLoadUrl = configurationRepository.findByConfigName("S3ApiQuerySender_loadTokensFromProdUrl")
				.orElse(null);

			var user = configurationRepository.findAllByConfigName("uploadS3sConfigUser").stream().findFirst();
			var pass = configurationRepository.findAllByConfigName("uploadS3sConfigPassword").stream().findFirst();

			if (botTokenLoadUrl != null && user.isPresent() && pass.isPresent()) {
				HttpClient client = null;

				try {
					var authorization = String.format("Basic %s", Base64.encodeBase64String(String.format("%s:%s", user.get().getConfigValue(), pass.get().getConfigValue()).getBytes(StandardCharsets.UTF_8)));

					var request = HttpRequest.newBuilder()
						.GET()
						.uri(URI.create(botTokenLoadUrl.getConfigValue()))
						.setHeader("Authorization", authorization)
						.build();

					client = HttpClient.newBuilder()
						.connectTimeout(Duration.ofSeconds(10))
						.build();

					var response = client.send(request, HttpResponse.BodyHandlers.ofString());

					if (response.statusCode() == 200) {
						var resultStr = response.body();
						var tokens = new ObjectMapper().readValue(resultStr, S3Tokens.class);

						result = doRequest(tokens.getGToken(), tokens.getBulletToken(), actionHash, variables);

						if (result != null) {
							account.setGTokenSplatoon3(tokens.getGToken());
							account.setBulletTokenSplatoon3(tokens.getBulletToken());
							accountRepository.save(account);

							logQueuer.infoQueue(logger, "Bot instance = %s debug = %s loaded new tokens from Prod", ComputerNameEvaluator.getComputerName(), DiscordChannelDecisionMaker.isLocalDebug());
						}
					} else {
						logger.error("Could not load Tokens from Prod, response code {}", response.statusCode());
					}
				} catch (Exception ex) {
					exceptionLogger.logExceptionAsAttachment(logger, "Error during S3 Token loading from Prod", ex);
				} finally {
					if (client != null) {
						try {
							((AutoCloseable) client).close();
						} catch (Exception e) {
							exceptionLogger.logExceptionAsAttachment(logger, "WTF weird exception", e);
						}
					}
				}
			}
		}

		return result;
	}

	private String doRequest(String gToken, String bulletToken, String actionHash, Map<String, Object> variables) {
		var requestObject = new S3RequestBody(variables, new Extensions(new PersistedQuery(actionHash)));

		var body = "";
		try {
			body = new ObjectMapper().writeValueAsString(requestObject);
		} catch (JsonProcessingException e) {
			throw new RuntimeException(e);
		}

		return doRequest(gToken, bulletToken, body);
	}

	private String doRequest(String gToken, String bulletToken, String body) {
		String result;

		if (tokenRejectionTracker.isPaused(bulletToken, Instant.now())) {
			logger.warn("Skipping SplatNet 3 request: its tokens were rejected with 401 less than {} minutes ago", tokenRejectionTracker.getPause().toMinutes());
			return null;
		}

		String webViewVersion = configurationRepository.findAllByConfigName(SPLATOON3_WEBVIEWVERSION_CONFIG_NAME).stream()
			.findFirst()
			.map(Configuration::getConfigValue)
			.orElse("");

		String address = "https://api.lp1.av5ja.srv.nintendo.net/api/graphql";

		URI uri = URI.create(address);

		HttpRequest request = HttpRequest.newBuilder()
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.uri(uri)
			.setHeader("Authorization", String.format("Bearer %s", bulletToken))
			.setHeader("Accept-Language", "en-US")
			.setHeader("Accept-Encoding", "gzip,deflate,br")
//			.setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/94.0.4606.61 Mobile Safari/537.36")
			.setHeader("User-Agent", RequestSender.getDefaultUserAgent())
			.setHeader("X-Web-View-Ver", webViewVersion)
			.setHeader("Content-Type", "application/json")
			.setHeader("Accept", "*/*")
			.setHeader("Origin", "https://api.lp1.av5ja.srv.nintendo.net")
			.setHeader("X-Requested-With", "com.nintendo.znca")
			.setHeader("Referer", "https://api.lp1.av5ja.srv.nintendo.net/?lang=en-US&na_country=US&na_lang=en-US")
//				.setHeader("Accept-Encoding", "gzip, deflate")
			.build();

		var client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(120))
			.version(HttpClient.Version.HTTP_2)
			.cookieHandler(new S3CookieHandler(gToken, false))
			.build();

		var stopWatch = new StopWatch();
		stopWatch.start();

		var unauthorized = new AtomicBoolean(false);
		result = s3RequestSender.sendRequestAndParseGzippedJson(client, request, () -> unauthorized.set(true));

		stopWatch.stop();
		logger.info("Request to NSA took {} ms. Body: {}", stopWatch.getTime(), body);

		if (result != null) {
			if (tokenRejectionTracker.onAccepted(bulletToken)) {
				logQueuer.infoQueue(logger, "## SplatNet 3 requests work again");
			}
		} else if (unauthorized.get()) {
			if (tokenRejectionTracker.onRejected(bulletToken, Instant.now())) {
				logQueuer.infoQueue(logger,
					"## SplatNet 3 tokens don't work anymore\nSplatNet answered with 401 (unauthorized), new tokens are needed. Until then, requests with these tokens are only tried again every %d minutes and further failures only go to the log. You'll get a message once requests work again.",
					tokenRejectionTracker.getPause().toMinutes());
			} else {
				logger.warn("SplatNet 3 rejected the tokens again (401)");
			}
		} else {
			logQueuer.infoQueue(logger, "S3ApiQuerySender could not fulfill request.");
		}

		return result;
	}

	@Getter
	@Setter
	@NoArgsConstructor
	@AllArgsConstructor
	public static class S3RequestBody {
		public Map<String, Object> variables;
		public Extensions extensions;
	}

	@Getter
	@Setter
	@NoArgsConstructor
	@AllArgsConstructor
	public static class Extensions {
		public PersistedQuery persistedQuery;
	}

	@Getter
	@Setter
	@NoArgsConstructor
	@AllArgsConstructor
	public static class PersistedQuery {
		public String sha256Hash;
		public final Integer version = 1;
	}
}
