package tv.strohi.twitch.strohkoenigbot.infrastructure.resources;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.ExceptionQueuer;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.messaging.LogQueuer;
import tv.strohi.twitch.strohkoenigbot.data.model.Configuration;
import tv.strohi.twitch.strohkoenigbot.data.repository.ConfigurationRepository;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResourcesDownloaderTest {
	@TempDir
	Path tempDir;

	private Path cacheDir;
	private LogQueuer logQueuer;
	private ResourcesDownloader downloader;

	@BeforeEach
	void setUp() throws IOException {
		cacheDir = Files.createDirectories(tempDir.resolve("cache"));

		logQueuer = mock(LogQueuer.class);
		var configurationRepository = mock(ConfigurationRepository.class);
		when(configurationRepository.findByConfigName("ResourcesDownloader_logDebugSwitch"))
			.thenReturn(Optional.of(Configuration.builder().configName("ResourcesDownloader_logDebugSwitch").configValue("false").build()));

		downloader = new ResourcesDownloader(logQueuer, configurationRepository, mock(ExceptionQueuer.class)) {
			@Override
			Path getBaseDirectory() {
				return cacheDir;
			}
		};
	}

	@Test
	void downloadsResourceIntoFolderMirroringTheUrlPath() throws IOException {
		var source = writePng(tempDir.resolve("remote/resources/badge_img/badge.png"));
		var url = source.toUri().toString();

		var resource = downloader.ensureCached(url);

		assertTrue(resource.isLocal());
		var expectedRelativePath = source.toUri().getPath();
		assertEquals(Optional.of(expectedRelativePath), resource.getRelativePath());
		assertEquals(expectedRelativePath, resource.getPathOrUrl());
		assertEquals("badge.png", resource.getFileName());

		var localPath = resource.getLocalPath().orElseThrow();
		assertTrue(localPath.startsWith(cacheDir));
		assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(localPath));

		// the debug channel post must find the downloaded file (it used to throw a RuntimeException here)
		verify(logQueuer).infoQueue(any(), anyList(), anyList(), eq("# I downloaded an image"));
	}

	@Test
	void usesLocalCopyWithoutDownloadingAgain() throws IOException {
		var source = writePng(tempDir.resolve("remote/img/stage.png"));
		var url = source.toUri().toString();
		downloader.ensureCached(url);
		Files.delete(source);

		var resource = downloader.ensureCached(url);

		assertTrue(resource.isLocal());
		assertNotNull(resource.readImage());
		verify(logQueuer, times(1)).infoQueue(any(), anyList(), anyList(), anyString());
	}

	@Test
	void storesResourceInTargetFolderWhenGiven() throws IOException {
		var source = writePng(tempDir.resolve("remote/some/deep/path/emote.png"));

		var resource = downloader.ensureCached(source.toUri().toString(), "resources/prod/v1/emote_img");

		assertEquals(Optional.of("/resources/prod/v1/emote_img/emote.png"), resource.getRelativePath());
		assertTrue(Files.exists(cacheDir.resolve("resources/prod/v1/emote_img/emote.png")));
	}

	@Test
	void fallsBackToRemoteUrlWhenDownloadFails() {
		var missingUrl = tempDir.resolve("remote/does-not-exist.png").toUri().toString();

		var resource = downloader.ensureCached(missingUrl);

		assertFalse(resource.isLocal());
		assertEquals(Optional.empty(), resource.getLocalPath());
		assertEquals(missingUrl, resource.getPathOrUrl());
		assertEquals("does-not-exist.png", resource.getFileName());
		assertFalse(Files.exists(cacheDir.resolve(tempDir.resolve("remote/does-not-exist.png").toUri().getPath().substring(1))),
			"a failed download must not leave a file behind");
		verifyNoInteractions(logQueuer);
	}

	@Test
	void readsImageFromRemoteUrlWhenThereIsNoLocalCopy() throws IOException {
		var source = writePng(tempDir.resolve("remote/plate.png"));

		var resource = CachedResource.remoteOnly(source.toUri().toString(), cacheDir);

		var image = resource.readImage();
		assertNotNull(image);
		assertEquals(4, image.getWidth());
	}

	@Test
	void returnsInvalidUrlUnchanged() {
		var resource = downloader.ensureCached("not a url");

		assertFalse(resource.isLocal());
		assertEquals("not a url", resource.getPathOrUrl());
	}

	@Test
	@SuppressWarnings("deprecation")
	void legacyApiReturnsRelativePathOrOriginalUrl() throws IOException {
		var source = writePng(tempDir.resolve("remote/weapon.png"));
		var missingUrl = tempDir.resolve("remote/missing.png").toUri().toString();

		assertEquals(source.toUri().getPath(), downloader.ensureExistsLocally(source.toUri().toString()));
		assertEquals(missingUrl, downloader.ensureExistsLocally(missingUrl));
	}

	private static Path writePng(Path path) throws IOException {
		Files.createDirectories(path.getParent());
		ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
		return path;
	}
}
