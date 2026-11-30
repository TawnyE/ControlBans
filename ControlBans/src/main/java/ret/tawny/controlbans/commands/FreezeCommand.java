package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class FreezeCommand extends CommandBase {

    public FreezeCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("freeze");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.freeze")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("freeze.usage"));
            return true;
        }

        String targetName = args[0];
        SenderSnapshot feedbackSender = snapshotSender(sender);
        String staffName = sender.getName();
        plugin.getPunishmentService().getPlayerResolver().getPlayerUuid(targetName)
                .thenCompose(uuid -> scheduler.callSync(() -> uuid != null ? Bukkit.getPlayer(uuid) : null))
                .thenCompose(target -> {
                    if (target == null) {
                        sendToSender(feedbackSender, locale.getMessage("errors.player-not-found",
                                Placeholder.unparsed("player", targetName)));
                        return java.util.concurrent.CompletableFuture.completedFuture(null);
                    }

                    return scheduler.callSyncForPlayer(target, () -> {
                        boolean exempt = target.hasPermission("controlbans.exempt.freeze");
                        String resolvedName = target.getName();
                        if (exempt) return false;

                        plugin.getFreezeManager().toggleFreeze(target.getUniqueId());
                        boolean frozen = plugin.getFreezeManager().isFrozen(target.getUniqueId());
                        net.kyori.adventure.text.Component status = frozen
                                ? locale.getMessage("freeze.frozen")
                                : locale.getMessage("freeze.unfrozen");
                        sendToSender(feedbackSender, locale.getMessage("freeze.status",
                                Placeholder.unparsed("player", resolvedName),
                                Placeholder.component("status", status)));

                        String alertKey = frozen ? "freeze" : "unfreeze";
                        plugin.getNotificationService().sendStaffAlertForAction(alertKey, resolvedName, staffName);
                        return true;
                    }).thenCompose(allowed -> {
                        if (!allowed) {
                            sendToSender(feedbackSender, locale.getMessage("freeze.cannot-freeze"));
                        }
                        return java.util.concurrent.CompletableFuture.completedFuture(null);
                    });
                })
                .exceptionally(throwable -> {
                    plugin.getLogger().warning("Failed to toggle freeze for " + targetName + ": " + throwable.getMessage());
                    sendToSender(feedbackSender, locale.getMessage("errors.database-error"));
                    return null;
                });

        return true;
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        return Collections.emptyList();
    }
}