package tv.strohi.twitch.strohkoenigbot;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.DiscordBot;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.TwitchBotClient;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.S3Downloader;
import tv.strohi.twitch.strohkoenigbot.splatoon3saver.database.repo.vs.Splatoon3VsResultRepository;
import tv.strohi.twitch.strohkoenigbot.utils.scheduling.SchedulingService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Starts the whole bot on an empty in-memory database:
 * - every Liquibase changeset has to run on a fresh database
 * - Hibernate validates all entities against the resulting schema (ddl-auto=validate)
 * - all beans have to be created and wired
 * <p>
 * Scheduled jobs are switched off, and with an empty database there are no Discord tokens or Twitch
 * accounts, so nothing connects anywhere.
 */
@SpringBootTest(properties = {
	"spring.datasource.url=jdbc:derby:memory:startupTest;create=true",
	"spring.liquibase.url=jdbc:derby:memory:startupTest;create=true",
	"strohkoenigbot.scheduling.enabled=false",
	"derby.stream.error.field=java.lang.System.err"
})
class StrohkoenigbotStartupTest {
	@Autowired
	private ApplicationContext context;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	void startsOnAnEmptyDatabase() {
		assertNotNull(context.getBean(S3Downloader.class));
		assertNotNull(context.getBean(DiscordBot.class));
		assertNotNull(context.getBean(TwitchBotClient.class));
		assertNotNull(context.getBean(SchedulingService.class));
	}

	@Test
	void ranAllMigrations() {
		// MARK_RAN is fine: a precondition decided the changeset isn't needed (e.g. "drop column if it exists")
		var notExecuted = jdbcTemplate.queryForList(
			"SELECT ID || ' (' || EXECTYPE || ')' FROM DBO.DATABASECHANGELOG WHERE EXECTYPE NOT IN ('EXECUTED', 'MARK_RAN')", String.class);
		var executed = jdbcTemplate.queryForObject(
			"SELECT COUNT(*) FROM DBO.DATABASECHANGELOG WHERE EXECTYPE = 'EXECUTED'", Long.class);

		assertEquals(List.of(), notExecuted);
		assertTrue(executed > 0);
	}

	@Test
	void runsTheReplayQueueQuery() {
		// JPQL with "IS NULL" on a CLOB column: has to work on Derby, not only parse
		assertEquals(List.of(), context.getBean(Splatoon3VsResultRepository.class).findQueuedReplayCodes());
	}

	@Test
	void doesNotRunScheduledJobs() {
		assertTrue(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).isEmpty(),
			"scheduling must be off in tests, otherwise jobs would download games and send messages");
	}
}
