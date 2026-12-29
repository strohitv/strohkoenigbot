package tv.strohi.twitch.strohkoenigbot.utils.scheduling;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on the scheduled jobs. Tests switch it off with {@code strohkoenigbot.scheduling.enabled=false},
 * so starting the bot in a test doesn't run downloads or send messages.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "strohkoenigbot.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration {
}
