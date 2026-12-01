package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.PunishmentType;

import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletionException;

public class VoiceMuteCommand extends CommandBase {

    public VoiceMuteCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("voicemute");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.voicemute")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [-s] <player> [reason]")));
            return true;
        }

        boolean silent = detectSilentFlag(args);
        String[] cleanArgs = stripSilentFlag(args);
        int targetIndex = 0;
        if (cleanArgs.length <= targetIndex) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [-s] <player> [reason]")));
            return true;
        }

        MultiTargetResult parsed = parseMultiTargets(cleanArgs, targetIndex, false);
        List<String> targets = parsed.targets();
        StringJoiner reasonJoiner = new StringJoiner(" ");
        for (int i = parsed.reasonStart(); i < cleanArgs.length; i++) {
            reasonJoiner.add(cleanArgs[i]);
        }
        String reason = reasonJoiner.toString().isEmpty() ? null : reasonJoiner.toString();

        if (targets.isEmpty()) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " [-s] <player> [reason]")));
            return true;
        }

        if (!rankAllowsPermanent(sender, PunishmentType.VOICEMUTE)) {
            sender.sendMessage(locale.getMessage("errors.rank-limit"));
            return true;
        }

        UUID staffUuid = getSenderUuid(sender);
        String staffName = sender.getName();
        SenderSnapshot feedbackSender = snapshotSender(sender);

        for (String target : targets) {
            punishmentService.voiceMutePlayer(target, reason, staffUuid, staffName, silent)
                    .whenComplete((unused, throwable) -> {
                        if (throwable != null) {
                            handlePunishmentError(throwable, feedbackSender, target);
                        } else {
                            sendToSender(feedbackSender, locale.getMessage("success.voicemute", playerPlaceholder(target)));
                        }
                    });
        }
        return true;
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        int argIndex = args.length - 1;
        return getPlayerSuggestions(args[argIndex]);
    }
}