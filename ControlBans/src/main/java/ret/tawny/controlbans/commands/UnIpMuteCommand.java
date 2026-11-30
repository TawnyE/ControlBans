package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

public class UnIpMuteCommand extends CommandBase {

    public UnIpMuteCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("unipmute");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.unipmute")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player|ip>")));
            return true;
        }

        String targetIp = args[0];

        SenderSnapshot feedbackSender = snapshotSender(sender);
        punishmentService.unmuteIpByPlayer(targetIp, getSenderUuid(sender), sender.getName())
                .whenComplete((success, throwable) -> {
                    if (throwable != null) {
                        Throwable root = throwable;
                        while ((root instanceof CompletionException || root instanceof ExecutionException) && root.getCause() != null) {
                            root = root.getCause();
                        }
                        if (root instanceof IllegalArgumentException && "Player not found".equalsIgnoreCase(root.getMessage())) {
                            sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetIp)));
                        } else if (root.getMessage() != null && root.getMessage().contains("no-ip-on-record")) {
                            sendToSender(feedbackSender, locale.getMessage("errors.no-ip-on-record", playerAndTargetPlaceholders(targetIp)));
                        } else {
                            handlePunishmentError(root, feedbackSender, targetIp);
                        }
                    } else if (Boolean.TRUE.equals(success)) {
                        sendToSender(feedbackSender, locale.getMessage("success.unmute_ip", ipPlaceholder(targetIp)));
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("errors.ip-not-muted", ipPlaceholder(targetIp)));
                    }
                });
        return true;
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        return List.of();
    }
}
