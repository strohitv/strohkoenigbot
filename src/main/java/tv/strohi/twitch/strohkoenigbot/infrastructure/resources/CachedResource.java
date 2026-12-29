package tv.strohi.twitch.strohkoenigbot.infrastructure.resources;

import org.apache.commons.io.FilenameUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.Optional;

/**
 * Result of {@link ResourcesDownloader#ensureCached}: where a remote resource can be read from.
 * <p>
 * Either a local copy exists below the base directory, or the download failed and only the remote
 * url is available. {@link #openStream()} and {@link #readImage()} pick the right source, so
 * callers don't need to check which case they got.
 */
public final class CachedResource {
	private final String remoteUrl;
	private final String relativePath;
	private final Path baseDirectory;

	private CachedResource(String remoteUrl, String relativePath, Path baseDirectory) {
		this.remoteUrl = Objects.requireNonNull(remoteUrl);
		this.relativePath = relativePath;
		this.baseDirectory = Objects.requireNonNull(baseDirectory);
	}

	static CachedResource local(String remoteUrl, String relativePath, Path baseDirectory) {
		return new CachedResource(remoteUrl, Objects.requireNonNull(relativePath), baseDirectory);
	}

	static CachedResource remoteOnly(String remoteUrl, Path baseDirectory) {
		return new CachedResource(remoteUrl, null, baseDirectory);
	}

	public String getRemoteUrl() {
		return remoteUrl;
	}

	/**
	 * @return true if a local copy exists, false if only the remote url can be used
	 */
	public boolean isLocal() {
		return relativePath != null;
	}

	/**
	 * @return path of the local copy relative to the base directory, using '/' and starting with '/'
	 * (e.g. {@code /resources/prod/v1/badge_img/abc.png}), or empty if there is no local copy
	 */
	public Optional<String> getRelativePath() {
		return Optional.ofNullable(relativePath);
	}

	/**
	 * @return absolute path of the local copy, or empty if there is no local copy
	 */
	public Optional<Path> getLocalPath() {
		return getRelativePath().map(path -> Paths.get(baseDirectory.toString(), path));
	}

	/**
	 * @return the relative path if there is a local copy, the remote url otherwise
	 */
	public String getPathOrUrl() {
		return isLocal() ? relativePath : remoteUrl;
	}

	/**
	 * @return the file name of the resource, e.g. {@code abc.png}
	 */
	public String getFileName() {
		return FilenameUtils.getName(getPathOrUrl());
	}

	/**
	 * Opens the local copy if there is one, otherwise the remote url. The caller has to close the stream.
	 */
	public InputStream openStream() throws IOException {
		var localPath = getLocalPath();
		if (localPath.isPresent()) {
			return new FileInputStream(localPath.get().toFile());
		}

		return new URL(remoteUrl).openStream();
	}

	/**
	 * Reads the resource as an image, from the local copy if there is one, otherwise from the remote url.
	 *
	 * @return the image, or null if the content is not an image format ImageIO can read
	 */
	public BufferedImage readImage() throws IOException {
		try (var stream = openStream()) {
			return ImageIO.read(stream);
		}
	}

	@Override
	public String toString() {
		return isLocal()
			? String.format("CachedResource(local '%s' of '%s')", relativePath, remoteUrl)
			: String.format("CachedResource(remote only '%s')", remoteUrl);
	}
}
