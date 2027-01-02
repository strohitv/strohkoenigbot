package tv.strohi.twitch.strohkoenigbot.chatbot.actions;

import org.junit.jupiter.api.Test;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.util.AbilityShortNames;

import static org.junit.jupiter.api.Assertions.assertTrue;

class S3FindBestGearActionTest {
	@Test
	void sendouAbilitiesAreTranslatedToTheBotsShortNames() {
		var action = new S3FindBestGearAction(null, null);

		action.sendouAbilities.forEach((sendouName, shortName) ->
			assertTrue(shortName.isEmpty() || AbilityShortNames.ALL.containsKey(shortName),
				String.format("sendou.ink '%s' becomes '%s', which !find doesn't know", sendouName, shortName)));
	}
}
