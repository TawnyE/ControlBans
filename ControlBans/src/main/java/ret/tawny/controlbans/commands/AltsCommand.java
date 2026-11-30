package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.commands.gui.AltsGuiManager;
import ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AltsCommand extends CommandBase {
    private final AltsGuiManager guiManager;

    public AltsCommand(ControlBansPlugin plugin, AltsGuiManager guiManager) {
        super(plugin);
        setCommand("alts");
        this.guiManager = guiManager;
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!(sender instanceof Player viewer)) {
            // Console/RCON: plain text list instead of the GUI.
            if (!sender.hasPermission("controlbans.alts")) {
                sender.sendMessage(locale.getMessage("errors.no-permission"));
                return true;
            }
            if (args.length < 1) {
                sender.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player>")));
                return true;
            }
            runConsoleAlts(sender, args[0]);
            return true;
        }
        if (!viewer.hasPermission("controlbans.alts")) {
            viewer.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            viewer.sendMessage(locale.getMessage("errors.invalid-arguments", usagePlaceholder("/" + label + " <player>")));
            return true;
        }

        String targetName = args[0];
        SenderSnapshot feedbackSender = snapshotSender(sender);
        resolveTarget(targetName).whenComplete((target, throwable) -> {
            if (throwable != null || target == null) {
                sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetName)));
                return;
            }
            runForSender(feedbackSender, liveSender -> {
                if (liveSender instanceof Player liveViewer) {
                    guiManager.openAltsGui(liveViewer, target, targetName, 1);
                }
            });
        });
        return true;
    }

    private void runConsoleAlts(CommandSender sender, String targetName) {
        SenderSnapshot feedbackSender = snapshotSender(sender);
        plugin.getPunishmentService().getPlayerResolver().getPlayerUuid(targetName).thenCompose(uuid -> {
            if (uuid == null) {
                sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetName)));
                return CompletableFuture.completedFuture(null);
            }
            return plugin.getAltService().findAltAccounts(uuid).thenAccept(alts -> {
                if (alts.isEmpty()) {
                    sendToSender(feedbackSender, locale.getMessage("alts.no-alts", playerPlaceholder(targetName)));
                    return;
                }
                List<CompletableFuture<String>> labelFutures = alts.stream().map(altUuid ->
                        plugin.getStorage().getLastKnownName(altUuid).thenCompose(name ->
                                plugin.getPunishmentService().getActiveBan(altUuid).thenApply(ban ->
                                        (name != null ? name : altUuid.toString()) + (ban.isPresent() && !ban.get().isExpired() ? " [BANNED]" : ""))
                        )).toList();
                CompletableFuture.allOf(labelFutures.toArray(new CompletableFuture[0])).thenAccept(v -> {
                    String joined = String.join(", ", labelFutures.stream().map(CompletableFuture::join).toList());
                    sendToSender(feedbackSender, locale.getMessage("alts.console-list",
                            playerPlaceholder(targetName),
                            Placeholder.unparsed("count", String.valueOf(alts.size())),
                            Placeholder.unparsed("alts", joined)));
                });
            });
        }).exceptionally(throwable -> {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Failed to run /alts for " + targetName, throwable);
            sendToSender(feedbackSender, locale.getMessage("errors.database-error"));
            return null;
        });
    }

    private CompletableFuture<TargetSnapshot> resolveTarget(String name) {
        return plugin.getPunishmentService().getPlayerResolver().getTargetSnapshot(name);
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        return List.of();
    }
}