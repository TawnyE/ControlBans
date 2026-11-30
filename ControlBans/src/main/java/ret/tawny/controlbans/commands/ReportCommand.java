package ret.tawny.controlbans.commands;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.PlayerResolver.TargetSnapshot;

import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class ReportCommand extends CommandBase {

    public ReportCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("report");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.report")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(locale.getMessage("errors.player-only"));
            return true;
        }

        if (!plugin.getConfigManager().isReportEnabled()) {
            sender.sendMessage(locale.getMessage("report.disabled"));
            return true;
        }

        if (args.length < 1) {
            sender.sendMessage(locale.getMessage("report.usage"));
            return true;
        }

        String targetName = args[0];
        UUID reporterUuid = player.getUniqueId();
        String reporterName = player.getName();
        SenderSnapshot feedbackSender = snapshotSender(sender);

        if (reporterName != null && reporterName.equalsIgnoreCase(targetName)) {
            sender.sendMessage(locale.getMessage("report.self-report"));
            return true;
        }

        resolveTarget(targetName).whenComplete((target, throwable) -> {
            if (throwable != null || target == null) {
                sendToSender(feedbackSender, locale.getMessage("errors.player-not-found", playerPlaceholder(targetName)));
                return;
            }

            if (args.length == 1) {
                runForSender(feedbackSender, liveSender -> {
                    if (liveSender instanceof Player livePlayer) {
                        plugin.getReportGuiManager().openReportMenu(livePlayer, target);
                    }
                });
                return;
            }

            StringJoiner reasonJoiner = new StringJoiner(" ");
            for (int i = 1; i < args.length; i++) {
                reasonJoiner.add(args[i]);
            }
            String reason = reasonJoiner.toString();

            plugin.getReportService().submitReport(
                    reporterUuid,
                    reporterName,
                    targetName,
                    target.uuid(),
                    reason,
                    null
            ).whenComplete((submitted, error) -> {
                if (error != null) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "Failed to submit report", error);
                    sendToSender(feedbackSender, locale.getMessage("errors.database-error"));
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
        if (args.length == 1) {
            return getPlayerSuggestions(args[0]);
        }
        return List.of();
    }
}
