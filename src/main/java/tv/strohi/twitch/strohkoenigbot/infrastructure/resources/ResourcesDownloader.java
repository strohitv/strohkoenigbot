package tv.strohi.twitch.strohkoenigbot.infrastructure.resources;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.apache.commons.io.FilenameUtils;
import org.springframework.stereotype.Component;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.ExceptionQueuer;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Attachment;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Target;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;
import tv.strohi.twitch.strohkoenigbot.utils.DiscordChannelDecisionMaker;

import java.io.BufferedInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Keeps local copies of remote resources (mostly SplatNet images) below the working directory.
 * The local path mirrors the path of the url, e.g. {@code https://host/resources/a/b.png} is
 * stored as {@code <working dir>/resources/a/b.png}.
 */
@Component
@RequiredArgsConstructor
@Log4j2
public class ResourcesDownloader {
	private final LogQueuer logQueuer;
	private final ConfigurationRepository configurationRepository;
	private final ExceptionQueuer exceptionQueuer;

	/**
	 * Old string-based API, only kept for the Splatoon 2 code. Remove it together with that code.
	 *
	 * @return the relative path of the local copy, or the original url if the download failed
	 * @deprecated use {@link #ensureCached(String)}
	 */
	@Deprecated
	public String ensureExistsLocally(String resourceUrl) {
		return ensureCached(resourceUrl).getPathOrUrl();
	}

	/**
	 * Downloads the resource if there is no local copy yet. The local path mirrors the path of the url.
	 */
	public CachedResource ensureCached(String resourceUrl) {
		return ensureCached(resourceUrl, null);
	}

	/**
	 * Downloads the resource if there is no local copy yet.
	 *
	 * @param targetFolder if not null, the resource is stored in this folder (relative to the working
	 *                     directory) instead of the folder from the url path
	 */
	public CachedResource ensureCached(String resourceUrl, String targetFolder) {
		log.debug("downloading a resource '{}'", resourceUrl);

		var baseDirectory = getBaseDirectory();

		if (!isValidURL(resourceUrl)) {
			log.error("could not download resource '{}' because it is not a valid url", resourceUrl);
			return CachedResource.remoteOnly(resourceUrl, baseDirectory);
		}

		String urlPath;
		try {
			if (targetFolder != null) {
				var url = new URL(resourceUrl);
				urlPath = new URL(String.format("%s://%s/%s/%s", url.getProtocol(), url.getHost(), targetFolder, FilenameUtils.getName(url.getPath()))).getPath();
			} else {
				urlPath = new URL(resourceUrl).getPath();
			}
		} catch (MalformedURLException e) {
			// can't happen, the url was validated above
			log.error("could not build the local path for resource '{}'", resourceUrl, e);
			return CachedResource.remoteOnly(resourceUrl, baseDirectory);
		}

		log.debug("new url '{}'", urlPath);

		var path = Paths.get(baseDirectory.toString(), urlPath).toString();
		var relativePath = path.substring(baseDirectory.toString().length()).replace('\\', '/');
		log.debug("path '{}'", path);

		var file = Paths.get(path).toFile();
		if (file.exists()) {
			log.debug("resource already existed, returning '{}'", relativePath);
			return CachedResource.local(resourceUrl, relativePath, baseDirectory);
		}

		if (!file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
			log.error("could not create directory to store the resources, returning original URL");
			return CachedResource.remoteOnly(resourceUrl, baseDirectory);
		}

		try (
			var in = new BufferedInputStream(new URL(resourceUrl).openStream());
			var fileOutputStream = new FileOutputStream(file.getPath())
		) {
			var dataBuffer = new byte[1024];
			int bytesRead;
			while ((bytesRead = in.read(dataBuffer, 0, 1024)) != -1) {
				fileOutputStream.write(dataBuffer, 0, bytesRead);
			}
		} catch (IOException e) {
			deletePartialDownload(file.toPath());
			logExceptionIfDebug("Could not download an image because of an Exception", e);
			return CachedResource.remoteOnly(resourceUrl, baseDirectory);
		}

		logQueuer.infoQueue(
			log,
			List.of(Target.channel(DiscordChannelDecisionMaker.getDebugImageChannelName())),
			// absolute path: the relative one starts with '/' and would point at the filesystem root
			List.of(Attachment.fromFile(path)),
			"# I downloaded an image");

		log.info("image download successful, path: '{}'", path);

		return CachedResource.local(resourceUrl, relativePath, baseDirectory);
	}

	// package-private so tests can use a temporary directory
	Path getBaseDirectory() {
		return Paths.get(System.getProperty("user.dir"));
	}

	/**
	 * A partly written file would otherwise count as cached from now on and never be downloaded again.
	 */
	private void deletePartialDownload(Path file) {
		try {
			Files.deleteIfExists(file);
		} catch (IOException e) {
			log.error("could not delete partly downloaded resource '{}'", file, e);
		}
	}

	private void logExceptionIfDebug(String message, Exception ex) {
		var shouldLogConfig = configurationRepository.findByConfigName("ResourcesDownloader_logDebugSwitch")
			.orElseGet(() -> configurationRepository.save(Configuration.builder()
				.configName("ResourcesDownloader_logDebugSwitch")
				.configValue("false")
				.build()));

		if ("true".equalsIgnoreCase(shouldLogConfig.getConfigValue())) {
			exceptionQueuer.queueExceptionAsAttachment(log, message, ex);
		} else {
			log.error(message, ex);
		}
	}

	private static boolean isValidURL(String urlString) {
		try {
			var url = new URL(urlString);
			url.toURI();
			return true;
		} catch (Exception e) {
			return false;
		}
	}
}
