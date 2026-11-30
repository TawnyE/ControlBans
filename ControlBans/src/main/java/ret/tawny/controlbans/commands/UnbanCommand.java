package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.IpUtil;

import java.util.List;
import java.util.regex.Pattern;

public class UnbanCommand extends CommandBase {

    private static final Pattern PUNISHMENT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9]{8}$");

    public UnbanCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("unban");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.unban")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        boolean silent = detectSilentFlag(args);
        String[] cleanArgs = stripSilentFlag(args);
        if (cleanArgs.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [-s] <player|ip|#id>")));
            return true;
        }

        String target = cleanArgs[0];
        SenderSnapshot feedbackSender = snapshotSender(sender);

        // 1. If target is an IP or CIDR, unban the IP directly
        if (IpUtil.isIpOrCidr(target)) {
            punishmentService.unbanIp(target, getSenderUuid(sender), sender.getName(), silent)
                    .whenComplete((success, throwable) -> {
                        if (throwable != null) {
                            handlePunishmentError(throwable, feedbackSender, target);
                        } else if (Boolean.TRUE.equals(success)) {
                            sendToSender(feedbackSender, locale.getMessage("success.unban_ip", ipPlaceholder(target)));
                        } else {
                            sendToSender(feedbackSender, locale.getMessage("errors.ip-not-banned", ipPlaceholder(target)));
                        }
                    });
            return true;
        }

        // 2. If target starts with '#' or is an explicit 8-char punishment ID
        if (target.startsWith("#")) {
            String id = target.substring(1);
            punishmentService.unbanById(id, getSenderUuid(sender), sender.getName(), silent)
                    .whenComplete((success, throwable) -> {
                        if (throwable != null) {
                            handlePunishmentError(throwable, feedbackSender, id);
                        } else if (Boolean.TRUE.equals(success)) {
                            sendToSender(feedbackSender, locale.getMessage("success.unban", playerPlaceholder("#" + id)));
                        } else {
                            sendToSender(feedbackSender, locale.getMessage("errors.player-not-banned", playerPlaceholder("#" + id)));
                        }
                    });
            return true;
        }

        // 3. Target is a player name (or potentially an ID without '#')
        punishmentService.unbanPlayer(target, getSenderUuid(sender), sender.getName(), silent)
                .whenComplete((success, throwable) -> {
                    if (throwable != null) {
                        if (target.length() == 8 && PUNISHMENT_ID_PATTERN.matcher(target).matches()) {
                            punishmentService.unbanById(target, getSenderUuid(sender), sender.getName(), silent)
                                    .whenComplete((idSuccess, idThrowable) -> {
                                        if (Boolean.TRUE.equals(idSuccess)) {
                                            sendToSender(feedbackSender, locale.getMessage("success.unban", playerPlaceholder("#" + target.toUpperCase())));
                                        } else {
                                            handlePunishmentError(throwable, feedbackSender, target);
                                        }
                                    });
                            return;
                        }
                        handlePunishmentError(throwable, feedbackSender, target);
                    } else if (Boolean.TRUE.equals(success)) {
                        sendToSender(feedbackSender, locale.getMessage("success.unban", playerPlaceholder(target)));
                    } else {
                        sendToSender(feedbackSender, locale.getMessage("errors.player-not-banned", playerPlaceholder(target)));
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
