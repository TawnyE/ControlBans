package ret.tawny.controlbans.commands;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class StaffCommand extends CommandBase {

    /** Immutable staff state captured in the staff member's own region. */
    private record StaffEntry(String name, String rank) {
    }

    public StaffCommand(ControlBansPlugin plugin) {
        super(plugin);
        setCommand("staff");
    }

    @Override
    public boolean execute(CommandSender sender, String[] args) {
        if (!sender.hasPermission("controlbans.staff")) {
            sender.sendMessage(locale.getMessage("errors.no-permission"));
            return true;
        }

        // Only an immutable sender identity crosses the asynchronous capture
        // boundary. Player feedback is dispatched back into the sender's
        // entity region by runForSender.
        SenderSnapshot feedbackSender = snapshotSender(sender);

        scheduler.callSync(() -> Bukkit.getOnlinePlayers().stream()
                        .map(Player::getUniqueId)
                        .toList())
                .thenCompose(this::captureStaffEntries)
                .whenComplete((entries, throwable) -> {
                    if (throwable != null) {
                        plugin.getLogger().warning("Failed to capture online staff: " + throwable.getMessage());
                        runForSender(feedbackSender, liveSender ->
                                liveSender.sendMessage(Component.text(
                                        "Unable to load the online staff list.", NamedTextColor.RED)));
                        return;
                    }

                    runForSender(feedbackSender, liveSender -> sendStaffList(liveSender, entries));
                });
        return true;
    }

    private CompletableFuture<List<StaffEntry>> captureStaffEntries(List<UUID> playerIds) {
        List<CompletableFuture<StaffEntry>> captures = new ArrayList<>();
        for (UUID playerId : playerIds) {
            captures.add(captureStaffEntry(playerId));
        }

        CompletableFuture<?>[] all = captures.toArray(new CompletableFuture<?>[0]);
        return CompletableFuture.allOf(all).thenApply(ignored -> captures.stream()
                .map(CompletableFuture::join)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(entry -> entry.name().toLowerCase(Locale.ROOT)))
                .toList());
    }

    private CompletableFuture<StaffEntry> captureStaffEntry(UUID playerId) {
        return scheduler.callSyncForPlayer(playerId, (Player player) -> captureStaffEntry(player))
                // A player may disconnect between the global UUID snapshot and
                // the owner-region capture. Such a player is simply omitted.
                .exceptionally(error -> null);
    }

    private StaffEntry captureStaffEntry(Player player) {
        if (player == null) {
            return null;
        }

        boolean admin = player.hasPermission("controlbans.admin");
        boolean moderator = player.hasPermission("controlbans.ban");
        boolean helper = player.hasPermission("controlbans.warn");
        if (!admin && !moderator && !helper) {
            return null;
        }

        String rank = admin ? "Admin" : moderator ? "Moderator" : helper ? "Helper" : "Staff";
        return new StaffEntry(player.getName(), rank);
    }

    private void sendStaffList(CommandSender sender, List<StaffEntry> entries) {
        List<Component> lines = new ArrayList<>();
        lines.add(locale.getMessage("staff.header"));

        if (entries.isEmpty()) {
            lines.add(locale.getMessage("staff.empty"));
        } else {
            for (StaffEntry entry : entries) {
                lines.add(locale.getMessage("staff.entry",
                        Placeholder.unparsed("player", entry.name()),
                        Placeholder.unparsed("rank", entry.rank())));
            }
        }

        lines.forEach(sender::sendMessage);
    }

    @Override
    public List<String> onTab(CommandSender sender, String[] args) {
        return List.of();
    }
}
