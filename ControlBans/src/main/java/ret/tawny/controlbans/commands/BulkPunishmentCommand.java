package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.listeners.ChatInputListener;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.model.ScheduledPunishment;
import ret.tawny.controlbans.util.PunishmentActions;
import ret.tawny.controlbans.util.TimeUtil;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class BulkPunishmentCommand extends CommandBase implements Listener {

    private final ChatInputListener chatInput;
    private final Map<UUID, BulkSession> sessions = new ConcurrentHashMap<>();

    private static final Set<String> VALID_ACTIONS = PunishmentActions.VALID_ACTIONS;

    public BulkPunishmentCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("bulkpunishment");
        this.chatInput = plugin.getChatInputListener();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(locale.getMessage("errors.command-from-console-error"));
            return true;
        }
        if (!sender.hasPermission("controlbans.bulkpunish")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }

        // Cancelling active session
        if (args.length == 1 && args[0].equalsIgnoreCase("cancel")) {
            BulkSession removed = sessions.remove(player.getUniqueId());
            if (removed != null) {
                player.sendMessage(locale.getMessage("bulkpunish.cancelled"));
            } else {
                player.sendMessage(locale.getMessage("bulkpunish.no-session"));
            }
            return true;
        }

        // Quick mode: /bulkpunish <action> [--schedule <time>] [--silent] <player1> <player2> ... / <reason>
        SenderSnapshot feedbackSender = snapshotSender(sender);
        UUID playerUuid = player.getUniqueId();
        if (args.length >= 2 && VALID_ACTIONS.contains(args[0].toLowerCase())) {
            handleQuick(player, playerUuid, feedbackSender, args);
            return true;
        }

        // Start guided wizard
        BulkSession session = new BulkSession(playerUuid, player.getName());
        sessions.put(playerUuid, session);
        promptAction(playerUuid, feedbackSender);
        return true;
    }

    private void handleQuick(Player player, UUID playerUuid, SenderSnapshot feedbackSender, String[] args) {
        String actionName = args[0].toLowerCase();
        ScheduledPunishment.ScheduledAction action;
        PunishmentType type;
        try {
            action = mapAction(actionName);
            type = mapActionToType(actionName);
        } catch (IllegalArgumentException e) {
            player.sendMessage(locale.getMessage("errors.invalid-arguments",
                    usagePlaceholder("/" + label + " <action> [--schedule <time>] [--silent] <players...> / <reason>")));
            return;
        }

        // Check permission for this action — map to the real node, not a string strip.
        if (!player.hasPermission(mapActionToPermission(actionName))) {
            player.sendMessage(locale.getMessage("errors.no-permission"));
            return;
        }

        List<String> targetNames = new ArrayList<>();
        boolean silent = false;
        long scheduleAt = -1;
        long explicitDuration = -1;
        StringJoiner reasonBuilder = new StringJoiner(" ");
        boolean foundSlash = false;
        int reasonStart = 0;

        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("/")) {
                foundSlash = true;
                reasonStart = i + 1;
                break;
            }
            if (args[i].equalsIgnoreCase("-s") || args[i].equalsIgnoreCase("--silent")) {
                silent = true;
                continue;
            }
            if (args[i].equalsIgnoreCase("--schedule") && i + 1 < args.length) {
                String timeRaw = args[i + 1];
                int consumed = 1;
                // An absolute date arrives as two tokens ("2030-01-01" "12:00").
                if (i + 2 < args.length
                        && TimeUtil.looksLikeDate(timeRaw)
                        && TimeUtil.looksLikeTime(args[i + 2])) {
                    timeRaw = timeRaw + " " + args[i + 2];
                    consumed = 2;
                }
                try {
                    scheduleAt = TimeUtil.parseScheduleTime(timeRaw);
                    i += consumed;
                } catch (IllegalArgumentException e) {
                    player.sendMessage(locale.getMessage("errors.invalid-duration"));
                    return;
                }
                continue;
            }
            if (args[i].equalsIgnoreCase("--duration") && i + 1 < args.length) {
                try {
                    explicitDuration = TimeUtil.parseDuration(args[i + 1]);
                    i++;
                } catch (IllegalArgumentException e) {
                    player.sendMessage(locale.getMessage("errors.invalid-duration"));
                    return;
                }
                continue;
            }
            targetNames.add(args[i]);
        }

        if (foundSlash) {
            for (int i = reasonStart; i < args.length; i++) {
                reasonBuilder.add(args[i]);
            }
        }

        String reason = reasonBuilder.length() > 0 ? reasonBuilder.toString() : null;

        if (targetNames.isEmpty()) {
            player.sendMessage(locale.getMessage("errors.invalid-arguments",
                    usagePlaceholder("/" + label + " " + actionName + " <players...> / [reason]")));
            return;
        }

        // Every target must be a player this server actually knows. Without
        // this check a missing "/" separator silently punished a phantom
        // player named after the reason text.
        boolean hasDuration = PunishmentActions.isTemporary(actionName);

        // Punishment duration and schedule delay are separate concepts.
        // --duration sets how long a temp punishment lasts; --schedule sets when it fires.
        // Legacy quick mode without --duration keeps 1d for backward compat, but staff
        // should prefer explicit --duration.
        long effectiveDuration = 0;
        if (hasDuration) {
            effectiveDuration = explicitDuration > 0 ? explicitDuration : 86400;
            if (explicitDuration <= 0 && scheduleAt <= 0) {
                player.sendMessage(locale.getMessage("bulkpunish.confirm-duration",
                        Placeholder.unparsed("duration", TimeUtil.formatDuration(effectiveDuration))));
            }
        }

        UUID staffUuid = player.getUniqueId();
        String staffName = player.getName();

        final long durationSeconds = effectiveDuration;
        final long executeAt = scheduleAt;
        final boolean isSilent = silent;
        final List<String> requestedTargets = targetNames;

        resolveValidTargets(requestedTargets).thenAccept(validTargets -> runForSender(feedbackSender, liveSender -> {
            if (validTargets.size() != requestedTargets.size()) {
                List<String> unknown = new ArrayList<>(requestedTargets);
                unknown.removeAll(validTargets);
                liveSender.sendMessage(locale.getMessage("bulkpunish.unknown-targets",
                        Placeholder.unparsed("targets", String.join(", ", unknown))));
                liveSender.sendMessage(locale.getMessage("bulkpunish.usage-hint"));
                return;
            }

            if (executeAt > 0) {
                liveSender.sendMessage(locale.getMessage("bulkpunish.scheduling-at",
                        Placeholder.unparsed("count", String.valueOf(validTargets.size())),
                        Placeholder.unparsed("time", TimeUtil.formatDate(executeAt))));
                scheduleBulk(playerUuid, feedbackSender, action, type, validTargets, durationSeconds, reason, staffUuid, staffName, isSilent, executeAt);
            } else {
                liveSender.sendMessage(locale.getMessage("bulkpunish.starting",
                        Placeholder.unparsed("count", String.valueOf(validTargets.size()))));
                executeBulk(playerUuid, feedbackSender, action, type, validTargets, durationSeconds, reason, staffUuid, staffName, isSilent);
            }
        }));
    }

    /**
     * Resolves every target and keeps only the ones the server knows about.
     */
    private CompletableFuture<List<String>> resolveValidTargets(List<String> targetNames) {
        var resolver = plugin.getPunishmentService().getPlayerResolver();
        List<CompletableFuture<Boolean>> checks = targetNames.stream()
                .map(resolver::isKnownPlayer)
                .toList();

        return CompletableFuture.allOf(checks.toArray(new CompletableFuture[0])).thenApply(v -> {
            List<String> valid = new ArrayList<>();
            for (int i = 0; i < targetNames.size(); i++) {
                Boolean known = checks.get(i).join();
                if (known != null && known) valid.add(targetNames.get(i));
            }
            return valid;
        });
    }

    private void executeBulk(UUID playerUuid, SenderSnapshot feedbackSender,
                             ScheduledPunishment.ScheduledAction action, PunishmentType type,
                             List<String> targets, long durationSeconds, String reason,
                             UUID staffUuid, String staffName, boolean silent) {
        List<CompletableFuture<?>> futures = new ArrayList<>();
        for (String target : targets) {
            CompletableFuture<?> f = switch (action) {
                case BAN -> punishmentService.banPlayer(target, reason, staffUuid, staffName, silent, false);
                case TEMPBAN -> punishmentService.tempBanPlayer(target, durationSeconds, reason, staffUuid, staffName, silent, false);
                case MUTE -> punishmentService.mutePlayer(target, reason, staffUuid, staffName, silent);
                case TEMPMUTE -> punishmentService.tempMutePlayer(target, durationSeconds, reason, staffUuid, staffName, silent);
                case KICK -> punishmentService.kickPlayer(target, reason, staffUuid, staffName, silent);
                case WARN -> punishmentService.warnPlayer(target, reason, staffUuid, staffName, silent);
                case VOICEMUTE -> punishmentService.voiceMutePlayer(target, reason, staffUuid, staffName, silent);
                case TEMPVOICEMUTE -> punishmentService.tempVoiceMutePlayer(target, durationSeconds, reason, staffUuid, staffName, silent);
                case IPBAN -> punishmentService.ipBanPlayer(target, -1, reason, staffUuid, staffName, silent).thenApply(v -> null);
                case TEMPIPBAN -> punishmentService.ipBanPlayer(target, durationSeconds, reason, staffUuid, staffName, silent).thenApply(v -> null);
                case IPMUTE -> punishmentService.ipMutePlayer(target, -1, reason, staffUuid, staffName, silent).thenApply(v -> null);
                case TEMPIPMUTE -> punishmentService.ipMutePlayer(target, durationSeconds, reason, staffUuid, staffName, silent).thenApply(v -> null);
            };
            if (f != null) futures.add(f);
        }

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .whenComplete((v, ex) -> runForSender(feedbackSender, liveSender -> {
                    int success = (int) futures.stream().filter(f -> {
                        try { f.get(); return true; } catch (Exception e) { return false; }
                    }).count();
                    int failed = targets.size() - success;
                    liveSender.sendMessage(locale.getMessage("bulkpunish.complete",
                            Placeholder.unparsed("success", String.valueOf(success)),
                            Placeholder.unparsed("failed", String.valueOf(failed))));
                }));
    }

    private void scheduleBulk(UUID playerUuid, SenderSnapshot feedbackSender,
                              ScheduledPunishment.ScheduledAction action, PunishmentType type,
                              List<String> targets, long durationSeconds, String reason,
                              UUID staffUuid, String staffName, boolean silent, long executeAt) {
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        var resolver = plugin.getPunishmentService().getPlayerResolver();
        for (String target : targets) {
            futures.add(resolver.getPlayerUuid(target).thenCompose(uuid ->
                    plugin.getScheduledService().scheduleForAction(
                            action, type, target, uuid != null ? uuid.toString() : null,
                            durationSeconds, reason, staffUuid, staffName, silent, executeAt)));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .whenComplete((v, ex) -> runForSender(feedbackSender, liveSender -> {
                    if (ex != null) {
                        plugin.getLogger().warning("Failed to schedule bulk punishment: " + ex.getMessage());
                        liveSender.sendMessage(locale.getMessage("bulkpunish.schedule-failed"));
                        return;
                    }
                    liveSender.sendMessage(locale.getMessage("bulkpunish.scheduled",
                            Placeholder.unparsed("count", String.valueOf(targets.size()))));
                }));
    }

    private void promptAction(UUID playerUuid, SenderSnapshot feedbackSender) {
        sendToSender(feedbackSender, locale.getMessage("bulkpunish.prompt-action"));
        chatInput.awaitInput(playerUuid, input -> {
            String actionName = input.toLowerCase();
            if (!VALID_ACTIONS.contains(actionName)) {
                sendToSender(feedbackSender, locale.getMessage("bulkpunish.invalid-action"));
                promptAction(playerUuid, feedbackSender);
                return;
            }
            runForSender(feedbackSender, liveSender -> {
                BulkSession session = sessions.get(playerUuid);
                if (session == null) return;
                if (!liveSender.hasPermission(mapActionToPermission(actionName))) {
                    liveSender.sendMessage(locale.getMessage("errors.no-permission"));
                    sessions.remove(playerUuid);
                    return;
                }
                session.actionName = actionName;
                session.action = mapAction(session.actionName);
                session.type = mapActionToType(session.actionName);
                promptTargets(playerUuid, feedbackSender);
            });
        });
    }

    private void promptTargets(UUID playerUuid, SenderSnapshot feedbackSender) {
        sendToSender(feedbackSender, locale.getMessage("bulkpunish.prompt-targets"));
        chatInput.awaitInput(playerUuid, input -> {
            BulkSession session = sessions.get(playerUuid);
            if (session == null) return;
            String[] names = input.split("\\s+");
            session.targetNames.addAll(Arrays.stream(names)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toList()));
            if (session.targetNames.isEmpty()) {
                sendToSender(feedbackSender, locale.getMessage("bulkpunish.invalid-targets"));
                promptTargets(playerUuid, feedbackSender);
                return;
            }
            // Reject names the server does not know before the wizard continues.
            resolveValidTargets(new ArrayList<>(session.targetNames)).thenAccept(valid -> runForSender(feedbackSender, liveSender -> {
                BulkSession current = sessions.get(playerUuid);
                if (current == null) return;
                if (valid.size() != current.targetNames.size()) {
                    List<String> unknown = new ArrayList<>(current.targetNames);
                    unknown.removeAll(valid);
                    liveSender.sendMessage(locale.getMessage("bulkpunish.unknown-targets",
                            Placeholder.unparsed("targets", String.join(", ", unknown))));
                    current.targetNames.clear();
                    current.targetNames.addAll(valid);
                    promptTargets(playerUuid, feedbackSender);
                    return;
                }
                boolean needsDuration = current.actionName.contains("temp");
                if (needsDuration) {
                    promptDuration(playerUuid, feedbackSender);
                } else {
                    promptReason(playerUuid, feedbackSender);
                }
            }));
        });
    }

    private void promptDuration(UUID playerUuid, SenderSnapshot feedbackSender) {
        sendToSender(feedbackSender, locale.getMessage("bulkpunish.prompt-duration"));
        chatInput.awaitInput(playerUuid, input -> {
            BulkSession session = sessions.get(playerUuid);
            if (session == null) return;
            try {
                session.durationSeconds = TimeUtil.parseDuration(input);
            } catch (IllegalArgumentException e) {
                sendToSender(feedbackSender, locale.getMessage("errors.invalid-duration"));
                promptDuration(playerUuid, feedbackSender);
                return;
            }
            promptReason(playerUuid, feedbackSender);
        });
    }

    private void promptReason(UUID playerUuid, SenderSnapshot feedbackSender) {
        sendToSender(feedbackSender, locale.getMessage("bulkpunish.prompt-reason"));
        chatInput.awaitInput(playerUuid, input -> {
            BulkSession session = sessions.get(playerUuid);
            if (session == null) return;
            session.reason = input.equalsIgnoreCase("none") ? null : input;
            promptSchedule(playerUuid, feedbackSender);
        });
    }

    private void promptSchedule(UUID playerUuid, SenderSnapshot feedbackSender) {
        sendToSender(feedbackSender, locale.getMessage("bulkpunish.prompt-schedule"));
        chatInput.awaitInput(playerUuid, input -> {
            BulkSession session = sessions.get(playerUuid);
            if (session == null) return;
            if (input.equalsIgnoreCase("now") || input.equalsIgnoreCase("skip")) {
                session.executeAt = -1;
            } else {
                try {
                    session.executeAt = TimeUtil.parseScheduleTime(input);
                } catch (IllegalArgumentException e) {
                    sendToSender(feedbackSender, locale.getMessage("errors.invalid-duration"));
                    promptSchedule(playerUuid, feedbackSender);
                    return;
                }
            }
            promptConfirm(playerUuid, feedbackSender);
        });
    }

    private void promptConfirm(UUID playerUuid, SenderSnapshot feedbackSender) {
        BulkSession session = sessions.get(playerUuid);
        if (session == null) return;

        runForSender(feedbackSender, liveSender -> {
            liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-header"));
            liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-action",
                    Placeholder.unparsed("action", session.actionName)));
            liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-targets",
                    Placeholder.unparsed("players", String.join(", ", session.targetNames))));
            if (session.durationSeconds > 0) {
                liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-duration",
                        Placeholder.unparsed("duration", TimeUtil.formatDuration(session.durationSeconds))));
            }
            if (session.reason != null) {
                liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-reason",
                        Placeholder.unparsed("reason", session.reason)));
            }
            if (session.executeAt > 0) {
                liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-schedule",
                        Placeholder.unparsed("time", TimeUtil.formatDate(session.executeAt))));
            } else {
                liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-immediate"));
            }
            liveSender.sendMessage(locale.getMessage("bulkpunish.confirm-prompt"));
        });

        chatInput.awaitInput(playerUuid, input -> {
            if (input.equalsIgnoreCase("yes") || input.equalsIgnoreCase("y") || input.equalsIgnoreCase("confirm")) {
                runForSender(feedbackSender, liveSender -> {
                    BulkSession current = sessions.get(playerUuid);
                    if (current == null) return;
                    if (!liveSender.hasPermission(mapActionToPermission(current.actionName))) {
                        liveSender.sendMessage(locale.getMessage("errors.no-permission"));
                        sessions.remove(playerUuid);
                        return;
                    }
                    sessions.remove(playerUuid);
                    if (current.executeAt > 0) {
                        scheduleBulk(playerUuid, feedbackSender, current.action, current.type, current.targetNames,
                                current.durationSeconds, current.reason, current.staffUuid, current.staffName, false, current.executeAt);
                    } else {
                        executeBulk(playerUuid, feedbackSender, current.action, current.type, current.targetNames,
                                current.durationSeconds, current.reason, current.staffUuid, current.staffName, false);
                    }
                });
            } else {
                sendToSender(feedbackSender, locale.getMessage("bulkpunish.cancelled"));
                sessions.remove(playerUuid);
            }
        });
    }

    private String mapActionToPermission(String name) {
        return PunishmentActions.mapActionToPermission(name);
    }

    private ScheduledPunishment.ScheduledAction mapAction(String name) {
        return PunishmentActions.mapAction(name);
    }

    private PunishmentType mapActionToType(String name) {
        return PunishmentActions.mapActionToType(name);
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            return Stream.concat(
                    VALID_ACTIONS.stream(),
                    Stream.of("cancel", "start")
            ).filter(s -> s.startsWith(prefix)).collect(Collectors.toList());
        }
        return List.of();
    }

    private static class BulkSession {
        final UUID staffUuid;
        final String staffName;

        BulkSession(UUID staffUuid, String staffName) {
            this.staffUuid = staffUuid;
            this.staffName = staffName;
        }

        String actionName;
        ScheduledPunishment.ScheduledAction action;
        PunishmentType type;
        final List<String> targetNames = new ArrayList<>();
        long durationSeconds;
        String reason;
        long executeAt = -1;
    }
}
