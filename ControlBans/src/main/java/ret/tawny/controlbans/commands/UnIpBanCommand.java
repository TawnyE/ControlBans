package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.IpUtil;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

public class UnIpBanCommand extends CommandBase {

    private static final Pattern PUNISHMENT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9]{8}$");

    public UnIpBanCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("unipban");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.unipban")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player|ip|#id>")));
            return true;
        }

        String target = args[0];
        SenderSnapshot feedbackSender = snapshotSender(sender);

        // 1. Explicit ID with '#'
        if (target.startsWith("#")) {
            String id = target.substring(1);
            punishmentService.unbanIpById(id, getSenderUuid(sender), sender.getName())
                    .whenComplete((success, throwable) -> {
                        if (throwable != null) {
                            handlePunishmentError(throwable, feedbackSender, id);
                        } else if (Boolean.TRUE.equals(success)) {
                            sendToSender(feedbackSender, locale.getMessage("success.unban_ip", ipPlaceholder("#" + id)));
                        } else {
                            sendToSender(feedbackSender, locale.getMessage("errors.ip-not-banned", ipPlaceholder("#" + id)));
                        }
                    });
            return true;
        }

        // 2. IP / CIDR or Player name
        punishmentService.unbanIpByPlayer(target, getSenderUuid(sender), sender.getName())
                .whenComplete((success, throwable) -> {
                    if (throwable != null) {
                        Throwable root = throwable;
                        while ((root instanceof CompletionException || root instanceof ExecutionException) && root.getCause() != null) {
                            root = root.getCause();
                        }
                        // If player was not found, check if it was an 8-char ID without '#'
                        if (root instanceof IllegalArgumentException && "Player not found".equalsIgnoreCase(root.getMessage())
                                && target.length() == 8 && PUNISHMENT_ID_PATTERN.matcher(target).matches()) {
                            punishmentService.unbanIpById(target.toUpperCase(), getSenderUuid(sender), sender.getName())
                                    .whenComplete((idSuccess, idThrowable) -> {
                                        if (Boolean.TRUE.equals(idSuccess)) {
                                            sendToSender(feedbackSender, locale.getMessage("success.unban_ip", ipPlaceholder("#" + target.toUpperCase())));
                                        } else {
                                            sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(target)));
                                        }
                                    });
                            return;
                        }
                        if (root instanceof IllegalArgumentException && "Player not found".equalsIgnoreCase(root.getMessage())) {
                            sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(target)));
                        } else if (root.getMessage() != null && root.getMessage().contains("no-ip-on-record")) {
                            sendToSender(feedbackSender, locale.getMessage("errors.no-ip-on-record", playerAndTargetPlaceholders(target)));
                        } else {
                            handlePunishmentError(root, feedbackSender, target);
                        }
                    } else if (Boolean.TRUE.equals(success)) {
                        sendToSender(feedbackSender, locale.getMessage("success.unban_ip", ipPlaceholder(target)));
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("errors.ip-not-banned", ipPlaceholder(target)));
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
