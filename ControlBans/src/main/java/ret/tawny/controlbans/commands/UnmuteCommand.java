package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.List;

public class UnmuteCommand extends CommandBase {

    public UnmuteCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("unmute");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.unmute")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        boolean silent = detectSilentFlag(args);
        String[] cleanArgs = stripSilentFlag(args);
        if (cleanArgs.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [-s] <player>")));
            return true;
        }
        String targetName = cleanArgs[0];

        SenderSnapshot feedbackSender = snapshotSender(sender);
        punishmentService.unmutePlayer(targetName, getSenderUuid(sender), sender.getName(), silent)
                .whenComplete((success, throwable) -> {
                    if (throwable != null) {
                        handlePunishmentError(throwable, feedbackSender, targetName);
                    } else if (Boolean.TRUE.equals(success)) {
                        sendToSender(feedbackSender, locale.getMessage("success.unmute", playerPlaceholder(targetName)));
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("errors.player-not-muted", playerPlaceholder(targetName)));
                    }
                });
        return true;
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("-s")) {
            return getPlayerSuggestions(args[1]);
        }
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        return List.of();
    }
}
