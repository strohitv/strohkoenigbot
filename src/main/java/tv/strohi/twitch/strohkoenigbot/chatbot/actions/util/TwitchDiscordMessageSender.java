package tv.strohi.twitch.strohkoenigbot.chatbot.actions.util;

import discord4j.common.util.Snowflake;
import discord4j.core.object.entity.channel.TextChannel;
import lombok.RequiredArgsConstructor;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.ActionArgs;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.ArgumentKey;
import tv.strohi.twitch.strohkoenigbot.chatbot.actions.supertype.TriggerReason;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.DiscordBot;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.TwitchMessageSender;
import tv.strohi.twitch.strohkoenigbot.chatbot.spring.model.Attachment;

import java.util.List;

@RequiredArgsConstructor
public class TwitchDiscordMessageSender {
	private final TwitchMessageSender messageSender;
	private final DiscordBot discordBot;

	private final ActionArgs args;

	public void send(String format, Object... args) {
		var message = String.format(format, args);
		send(message);
	}

	public void send(String message) {
		send(message, List.of());
	}

	/**
	 * @param attachments files for Discord, Twitch can't send files so they're left out there
	 */
	public void send(String message, List<Attachment> attachments) {
		switch (args.getReason()) {
			case ChatMessage:
				messageSender.reply(
					(String) args.getArguments().get(ArgumentKey.ChannelName),
					message,
					(String) args.getArguments().get(ArgumentKey.MessageNonce),
					(String) args.getArguments().get(ArgumentKey.ReplyMessageId)
				);
				break;
			case ChannelPointReward:
				messageSender.send("strohkoenig", message);
				break;
			case PrivateMessage:
				messageSender.replyPrivate(args.getUserId(), message);
				break;
			case DiscordPrivateMessage:
				discordBot.sendPrivateMessage(Long.parseLong(args.getUserId()), message, attachments);
				break;
			case DiscordMessage:
				discordBot.reply(message,
					(TextChannel) args.getArguments().get(ArgumentKey.ChannelObject),
					(Snowflake) args.getArguments().get(ArgumentKey.MessageNonce),
					attachments);
				break;
			default:
				break;
		}
	}

	public boolean isDiscordMessage() {
		return TriggerReason.Discord.contains(args.getReason());
	}
}
