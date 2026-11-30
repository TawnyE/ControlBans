package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.services.ScheduledService;
import ret.tawny.controlbans.util.PunishmentActions;
import ret.tawny.controlbans.util.TimeUtil;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ScheduledPunishmentCommand extends CommandBase {

    private static final long DEFAULT_TEMP_DURATION_SECONDS = 86400L;

    private final ScheduledService scheduledService;

    public ScheduledPunishmentCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("scheduledpunishment");
        this.scheduledService = plugin.getScheduledService();
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.scheduled")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder(usage())));
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> handleList(sender);
            case "create" -> handleCreate(sender, args);
            case "cancel" -> {
                if (args.length < 2) {
                    sender.sendMessage(locale.getMessage("errors.invalid-arguments",
                            usagePlaceholder("/" + label + " cancel <id>")));
                    return true;
                }
                handleCancel(sender, args[1]);
            }
            case "clear" -> handleClear(sender);
            case "check" -> {
                if (args.length < 2) {
                    sender.sendMessage(locale.getMessage("errors.invalid-arguments",
                            usagePlaceholder("/" + label + " check <id>")));
                    return true;
                }
                handleCheck(sender, args[1]);
            }
            default -> sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder(usage())));
        }
        return true;
    }

    private String usage() {
        return "/" + label + " <create|list|cancel|clear|check> [args]";
    }

    /**
     * /scheduledpunishment create <action> <player> <when> [--duration <time>] [--silent] / [reason]
     */
    private void handleCreate(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage(locale.getMessage("errors.invalid-arguments",
                    usagePlaceholder("/" + label + " create <action> <player> <when> [--duration <time>] [--silent] / [reason]")));
            return;
        }

        String actionName = args[1].toLowerCase(Locale.ROOT);
        if (!PunishmentActions.VALID_ACTIONS.contains(actionName)) {
            sender.sendMessage(locale.getMessage("scheduled.invalid-action",
                    Placeholder.unparsed("action", args[1])));
            return;
        }

        ScheduledPunishment.ScheduledAction action = PunishmentActions.mapAction(actionName);
        PunishmentType type = PunishmentActions.mapActionToType(actionName);

        if (!sender.hasPermission(PunishmentActions.mapActionToPermission(actionName))) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return;
        }

        String targetName = args[2];
        String whenRaw = args[3];
        int optionStart = 4;

        // An absolute date arrives as two tokens ("2030-01-01" "12:00"). Join
        // them so staff do not have to quote the value.
        if (optionStart < args.length
                && TimeUtil.looksLikeDate(whenRaw)
                && TimeUtil.looksLikeTime(args[optionStart])) {
            whenRaw = whenRaw + " " + args[optionStart];
            optionStart++;
        }

        boolean silent = false;
        long duration = 0;
        StringJoiner reasonBuilder = new StringJoiner(" ");
        boolean foundSlash = false;
        int reasonStart = -1;

        for (int i = optionStart; i < args.length; i++) {
            if (args[i].equals("/")) {
                foundSlash = true;
                reasonStart = i + 1;
                break;
            }
            if (args[i].equalsIgnoreCase("-s") || args[i].equalsIgnoreCase("--silent")) {
                silent = true;
                continue;
            }
            if (args[i].equalsIgnoreCase("--duration") && i + 1 < args.length) {
                try {
                    duration = TimeUtil.parseDuration(args[i + 1]);
                    i++;
                } catch (IllegalArgumentException e) {
                    sender.sendMessage(locale.getMessage("errors.invalid-duration"));
                    return;
                }
                continue;
            }
            sender.sendMessage(locale.getMessage("scheduled.unknown-option",
                    Placeholder.unparsed("option", args[i])));
            return;
        }

        if (foundSlash) {
            for (int i = reasonStart; i < args.length; i++) {
                reasonBuilder.add(args[i]);
            }
        }
        String reason = reasonBuilder.length() > 0 ? reasonBuilder.toString() : null;

        long executeAt;
        try {
            executeAt = TimeUtil.parseScheduleTime(whenRaw);
        } catch (IllegalArgumentException e) {
            sender.sendMessage(locale.getMessage("scheduled.invalid-time",
                    Placeholder.unparsed("input", whenRaw)));
            return;
        }

        if (PunishmentActions.isTemporary(actionName) && duration <= 0) {
            duration = DEFAULT_TEMP_DURATION_SECONDS;
        }

        UUID staffUuid = sender instanceof Player player ? player.getUniqueId() : null;
        String staffName = sender.getName();

        final long durationSeconds = duration;
        final boolean isSilent = silent;
        final long executeAtMillis = executeAt;
        final String target = targetName;

        SenderSnapshot feedbackSender = snapshotSender(sender);
        plugin.getPunishmentService().getPlayerResolver().isKnownPlayer(target)
                .thenCompose(known -> {
                    if (!known) {
                        return CompletableFuture.failedFuture(new UnknownTargetException(target));
                    }
                    return plugin.getPunishmentService().getPlayerResolver().getPlayerUuid(target)
                            .thenCompose(uuid -> scheduledService.scheduleForAction(
                                    action, type, target,
                                    uuid != null ? uuid.toString() : null,
                                    durationSeconds, reason, staffUuid, staffName, isSilent, executeAtMillis));
                })
                .whenComplete((v, ex) -> {
                    if (ex != null) {
                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                        if (cause instanceof UnknownTargetException unknown) {
                            sendToSender(feedbackSender, locale.getMessage("scheduled.unknown-player",
                                    Placeholder.unparsed("player", unknown.getMessage())));
                        } else {
                            plugin.getLogger().log(Level.WARNING, "Failed to schedule punishment for " + targetName, cause);
                            sendToSender(feedbackSender, locale.getMessage("scheduled.create-failed"));
                        }
                        return;
                    }
                    sendToSender(feedbackSender, locale.getMessage("scheduled.created",
                            Placeholder.unparsed("target", targetName),
                            Placeholder.unparsed("type", actionName),
                            Placeholder.unparsed("time", TimeUtil.formatDate(executeAt))));
                });
    }

    private void handleList(CommandSender sender) {
        List<ScheduledPunishment> list = scheduledService.getPendingPunishments();
        if (list.isEmpty()) {
            sender.sendMessage(locale.getMessage("scheduled.list-empty"));
            return;
        }
        sender.sendMessage(locale.getMessage("scheduled.list-header",
                Placeholder.unparsed("count", String.valueOf(list.size()))));
        for (ScheduledPunishment sp : list) {
            sender.sendMessage(locale.getMessage("scheduled.list-entry",
                    Placeholder.unparsed("id", sp.scheduleId()),
                    Placeholder.unparsed("type", sp.action().name()),
                    Placeholder.unparsed("target", sp.targetName()),
                    Placeholder.unparsed("time", TimeUtil.formatDate(sp.executeAt()))));
        }
    }

    private void handleCancel(CommandSender sender, String id) {
        SenderSnapshot feedbackSender = snapshotSender(sender);
        scheduledService.cancelScheduled(id.toUpperCase(Locale.ROOT)).thenAccept(opt -> {
            if (opt.isPresent()) {
                sendToSender(feedbackSender, locale.getMessage("scheduled.cancelled",
                        Placeholder.unparsed("id", id.toUpperCase(Locale.ROOT))));
            } else {
                sendToSender(feedbackSender, locale.getMessage("scheduled.not-found",
                        Placeholder.unparsed("id", id.toUpperCase(Locale.ROOT))));
            }
        });
    }

    private void handleClear(CommandSender sender) {
        SenderSnapshot feedbackSender = snapshotSender(sender);
        scheduledService.clearAllScheduled().whenComplete((count, ex) -> {
            if (ex != null) {
                plugin.getLogger().log(Level.WARNING, "Failed to clear scheduled punishments", ex);
                sendToSender(feedbackSender, locale.getMessage("scheduled.clear-failed"));
            } else if (count == 0) {
                sendToSender(feedbackSender, locale.getMessage("scheduled.list-empty"));
            } else {
                sendToSender(feedbackSender, locale.getMessage("scheduled.cleared",
                        Placeholder.unparsed("count", String.valueOf(count))));
            }
        });
    }

    private void handleCheck(CommandSender sender, String id) {
        Optional<ScheduledPunishment> opt = scheduledService.getById(id.toUpperCase(Locale.ROOT));
        if (opt.isEmpty()) {
            sender.sendMessage(locale.getMessage("scheduled.not-found",
                    Placeholder.unparsed("id", id.toUpperCase(Locale.ROOT))));
            return;
        }
        ScheduledPunishment sp = opt.get();
        sender.sendMessage(locale.getMessage("scheduled.check-header",
                Placeholder.unparsed("id", sp.scheduleId())));
        sender.sendMessage(locale.getMessage("scheduled.check-type",
                Placeholder.unparsed("type", sp.action().name())));
        sender.sendMessage(locale.getMessage("scheduled.check-target",
                Placeholder.unparsed("target", sp.targetName())));
        if (sp.reason() != null) {
            sender.sendMessage(locale.getMessage("scheduled.check-reason",
                    Placeholder.unparsed("reason", sp.reason())));
        }
        sender.sendMessage(locale.getMessage("scheduled.check-time",
                Placeholder.unparsed("time", TimeUtil.formatDate(sp.executeAt()))));
        sender.sendMessage(locale.getMessage("scheduled.check-staff",
                Placeholder.unparsed("staff", sp.staffName() != null ? sp.staffName() : "Console")));
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return Stream.of("create", "list", "cancel", "clear", "check")
                    .filter(s -> s.startsWith(prefix))
                    .collect(Collectors.toList());
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return PunishmentActions.VALID_ACTIONS.stream()
                    .filter(s -> s.startsWith(prefix))
                    .collect(Collectors.toList());
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("create")) {
            return getPlayerSuggestions(args[2]);
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("cancel") || args[0].equalsIgnoreCase("check"))) {
            return scheduledService.getPendingPunishments().stream()
                    .map(ScheduledPunishment::scheduleId)
                    .filter(id -> id.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        return List.of();
    }

    /** Marker for a target the server does not know. */
    private static final class UnknownTargetException extends RuntimeException {
        UnknownTargetException(String name) {
            super(name);
        }
    }
}
