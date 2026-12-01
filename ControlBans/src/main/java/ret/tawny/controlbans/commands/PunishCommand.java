package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.EscalationService;
import ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot;

import java.util.List;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;

public class PunishCommand extends CommandBase {

    public PunishCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("punish");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        Player player = sender instanceof Player pl ? pl : null;
        // The preset shortcut (/punish <player> <presetId> [notes...]) also works
        // from console/RCON. Opening the interactive UI needs a player.
        if (player == null && args.length < 2) {
            sender.sendMessage(locale.getMessage("errors.player-only"));
            return true;
        }

        if (!sender.hasPermission("controlbans.punish")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }

        if (args.length < 1) {
            if (player != null) plugin.getMainMenuGuiManager().openMainMenu(player);
            else sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player> <presetId> [notes]")));
            return true;
        }

        String targetName = args[0];

        // Optional shortcut: /punish <player> <offenceId|presetId> [notes...]
        // applies the offence directly with the tier that fits the player's
        // own history.
        if (args.length >= 2) {
            String id = args[1];
            Optional<ret.tawny.controlbans.model.Offence> offenceOpt =
                    plugin.getEscalationService().getCatalogue().byId(id);
            Optional<EscalationService.Preset> presetOpt =
                    offenceOpt.isPresent() ? Optional.empty() : plugin.getEscalationService().byId(id);

            if (offenceOpt.isPresent() || presetOpt.isPresent()) {
                String notes = null;
                if (args.length >= 3) {
                    StringJoiner sj = new StringJoiner(" ");
                    for (int i = 2; i < args.length; i++) {
                        sj.add(args[i]);
                    }
                    String joined = sj.toString().trim();
                    if (!joined.isEmpty()) notes = joined;
                }
                final String finalNotes = notes;
                final SenderSnapshot feedbackSender = snapshotSender(sender);
                if (offenceOpt.isPresent()) {
                    ret.tawny.controlbans.model.Offence offence = offenceOpt.get();
                    plugin.getEscalationService().applyOffence(sender, targetName, offence, -1, finalNotes, false)
                            .whenComplete((result, throwable) -> {
                                if (throwable != null) {
                                    Throwable cause = throwable.getCause() != null ? throwable.getCause() : throwable;
                                    handlePunishmentError(cause, feedbackSender, targetName);
                                    return;
                                }
                                if (!result.succeeded()) {
                                    String error = result.error() != null ? result.error() : "nothing could be applied";
                                    sendToSender(feedbackSender, locale.getMessage("escalation.error",
                                            net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("error", error)));
                                    return;
                                }
                                sendToSender(feedbackSender, locale.getMessage("escalation.applied",
                                        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("player", targetName),
                                        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("preset", offence.plainName()),
                                        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("count", String.valueOf(result.applied()))));
                            });
                    return true;
                }
                EscalationService.Preset preset = presetOpt.get();
                plugin.getEscalationService().applyPreset(sender, targetName, preset, EscalationService.Category.BOTH, finalNotes, false)
                        .whenComplete((unused, throwable) -> {
                            if (throwable != null) {
                                Throwable cause = throwable.getCause() != null ? throwable.getCause() : throwable;
                                handlePunishmentError(cause, feedbackSender, targetName);
                            }
                        });
                return true;
            }

            // The id matched neither an offence nor a preset — say so instead
            // of silently opening the UI.
            sender.sendMessage(locale.getMessage("errors.invalid-offence", idPlaceholder(id)));
            return true;
        }

        if (player == null) {
            // Console without a preset id — no UI to open.
            sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player> <presetId> [notes]")));
            return true;
        }

        SenderSnapshot feedbackSender = snapshotSender(sender);
        resolveTarget(targetName).whenComplete((target, throwable) -> {
            if (throwable != null || target == null) {
                sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetName)));
                return;
            }
            runForSender(feedbackSender, liveSender -> {
                if (liveSender instanceof Player livePlayer) {
                    plugin.getPunishUiManager().open(livePlayer, target);
                }
            });
        });
        return true;
    }

    private CompletableFuture<TargetSnapshot> resolveTarget(String name) {
        return plugin.getPunishmentService().getPlayerResolver().getTargetSnapshot(name);
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) return getPlayerSuggestions(args[0]);
        if (args.length == 2) {
            String query = args[1].toLowerCase();
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            plugin.getEscalationService().getCatalogue().offences().stream()
                    .map(ret.tawny.controlbans.model.Offence::id)
                    .forEach(ids::add);
            plugin.getEscalationService().getPresets().stream()
                    .map(EscalationService.Preset::id)
                    .forEach(ids::add);
            return ids.stream()
                    .filter(id -> id.startsWith(query))
                    .collect(java.util.stream.Collectors.toList());
        }
        return List.of();
    }
}
