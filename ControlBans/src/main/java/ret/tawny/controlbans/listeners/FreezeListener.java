package ret.tawny.controlbans.listeners;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.services.FreezeManager;
import ret.tawny.controlbans.util.ChatUtil;

import java.util.UUID;

public class FreezeListener implements Listener {

    private final ControlBansPlugin plugin;
    private final FreezeManager freezeManager;

    public FreezeListener(ControlBansPlugin plugin, FreezeManager freezeManager) {
        this.plugin = plugin;
        this.freezeManager = freezeManager;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(PlayerMoveEvent event) {
        if (!freezeManager.isFrozen(event.getPlayer().getUniqueId()))
            return;

        if (event.getTo() == null) return;
        if (event.getFrom().getX() != event.getTo().getX() ||
                event.getFrom().getY() != event.getTo().getY() ||
                event.getFrom().getZ() != event.getTo().getZ()) {

            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        if (freezeManager.isFrozen(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(plugin.getLocaleManager().getMessage("freeze.cannot-interact"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        if (!freezeManager.isFrozen(event.getPlayer().getUniqueId())) return;

        // Allowlist: frozen players may still run the commands the server owner
        // explicitly permits (e.g. /msg staff, /r).
        String command = extractCommand(event.getMessage());
        if (command != null && plugin.getConfigManager().getFreezeAllowedCommands().contains(command)) {
            return;
        }

        event.setCancelled(true);
        event.getPlayer().sendMessage(plugin.getLocaleManager().getMessage("freeze.cannot-interact"));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(io.papermc.paper.event.player.AsyncChatEvent event) {
        if (!plugin.getConfigManager().isFreezeBlockChat()) return;
        UUID playerUuid = event.getPlayer().getUniqueId();
        if (!freezeManager.isFrozen(playerUuid)) return;

        event.setCancelled(true);
        event.viewers().clear();
        plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, player ->
                player.sendMessage(plugin.getLocaleManager().getMessage("freeze.cannot-chat")));
    }

    /** Extracts the lower-cased command name from a raw command line. */
    private String extractCommand(String rawMessage) {
        if (rawMessage == null) return null;
        String message = rawMessage.trim().toLowerCase(java.util.Locale.ROOT);
        if (message.startsWith("/")) message = message.substring(1);
        int space = message.indexOf(' ');
        if (space >= 0) message = message.substring(0, space);
        int colon = message.indexOf(':');
        if (colon >= 0) message = message.substring(colon + 1);
        return message.isEmpty() ? null : message;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onVehicleEnter(org.bukkit.event.vehicle.VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onVehicleExit(org.bukkit.event.vehicle.VehicleExitEvent event) {
        if (event.getExited() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamageTaken(org.bukkit.event.entity.EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPickup(org.bukkit.event.entity.EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        if (freezeManager.isFrozen(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(plugin.getLocaleManager().getMessage("freeze.cannot-interact"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockBreak(BlockBreakEvent event) {
        if (freezeManager.isFrozen(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (freezeManager.isFrozen(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (freezeManager.isFrozen(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && freezeManager.isFrozen(player.getUniqueId())) {
            event.setCancelled(true);
            player.sendMessage(plugin.getLocaleManager().getMessage("freeze.cannot-attack"));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // Capture identity up-front; never touch the Player object again after quit.
        final UUID playerUuid = event.getPlayer().getUniqueId();
        final String playerName = event.getPlayer().getName();
        if (!freezeManager.isFrozen(playerUuid)) return;

        // A server shutdown also disconnects every player — that is not a
        // voluntary log-out and must never trigger the auto-ban.
        //
        // The guard is explicit and does NOT rely on Paper's ordering (Paper
        // disables the plugins before it disconnects the players, so the quit
        // listener would simply be unregistered by then). The plugin sets its
        // own "shutting down" flag as the very first thing it does in
        // onDisable(), and Bukkit.isStopping() covers the window before that.
        if (plugin.isShuttingDown() || !plugin.isEnabled() || Bukkit.isStopping()) {
            plugin.getLogger().info("Frozen player " + playerName + " disconnected while the server is stopping — keeping the freeze.");
            return;
        }

        plugin.getLogger().warning("Frozen player " + playerName + " logged out! Auto-banning...");

        String reason = plugin.getLocaleManager().getRawMessage("freeze.logout-ban-reason");
        plugin.getPunishmentService().banPlayer(
                playerName,
                reason,
                null,
                "Console (Freeze Auto-Ban)",
                true,
                false
        ).thenRun(() -> {
            freezeManager.setFrozen(playerUuid, false);
        }).exceptionally(ex -> {
            // A frozen player banned by someone else in the same moment is
            // not a failure — the ban already happened, so just clear the
            // freeze instead of warning about it.
            Throwable cause = ex;
            while ((cause instanceof java.util.concurrent.CompletionException
                    || cause instanceof java.util.concurrent.ExecutionException) && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof IllegalStateException
                    && cause.getMessage() != null && cause.getMessage().contains("is already banned")) {
                freezeManager.setFrozen(playerUuid, false);
                plugin.getLogger().fine("Frozen player " + playerName + " was already banned on logout — freeze cleared.");
                return null;
            }
            // Keep the freeze when the ban could not be persisted. Clearing it
            // here would let a database outage become a logout-based escape.
            plugin.getLogger().warning("Failed to auto-ban frozen player " + playerName + " (" + playerUuid + "): " + ex.getMessage());
            return null;
        });
    }
}
