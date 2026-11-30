package ret.tawny.controlbans.services;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.geysermc.floodgate.api.FloodgateApi;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.util.TimeUtil;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single source of truth for enforcing voice mutes.
 *
 * <p>Commands (/voicemute, /tempvoicemute, /voiceunmute)
 * only create or remove punishments through {@link PunishmentService}. This
 * service is the only component that decides whether a microphone packet is
 * blocked.</p>
 */
public class VoiceChatService implements VoicechatPlugin, Listener {

    private final ControlBansPlugin plugin;

    private static final Long UNMUTED_SENTINEL = Long.MIN_VALUE;

    private final Map<UUID, Long> mutedPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastWarningTime = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> activeBossBars = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> pendingLookups = new ConcurrentHashMap<>();
    private final Map<UUID, Long> statusVersions = new ConcurrentHashMap<>();
    private volatile boolean shutdown;

    private static final long WARNING_COOLDOWN_MS = 1000;

    public VoiceChatService(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean initialize() {
        BukkitVoicechatService service = plugin.getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            plugin.getLogger().warning("Simple Voice Chat plugin not found! Voice moderation disabled.");
            return false;
        }
        shutdown = false;
        service.registerPlugin(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getLogger().info("Simple Voice Chat integration registered.");
        return true;
    }

    @Override
    public String getPluginId() {
        return "controlbans";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onServerStarted);
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophonePacket);
    }

    private void onServerStarted(VoicechatServerStartedEvent event) {
        for (UUID playerId : Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList()) {
            plugin.getSchedulerAdapter().runTaskForPlayer(playerId, (Player player) -> {
                if (player != null && player.isOnline()) updateStatus(playerId);
            });
        }
    }

    private void onMicrophonePacket(MicrophonePacketEvent event) {
        VoicechatConnection connection = event.getSenderConnection();
        if (connection == null || connection.getPlayer() == null) return;

        // The microphone packet is dispatched by Voice Chat's packet-processing
        // thread, not necessarily by the owning Folia player region. Use only
        // the immutable UUID here and resolve the Bukkit player later in its
        // own entity region.
        de.maxhenkel.voicechat.api.Player voicePlayer = connection.getPlayer();
        UUID uuid = voicePlayer.getUuid();
        if (uuid == null) return;

        Long expiry = mutedPlayers.get(uuid);

        if (expiry == null && !mutedPlayers.containsKey(uuid)) {
            if (pendingLookups.putIfAbsent(uuid, Boolean.TRUE) == null) {
                updateStatus(uuid).whenComplete((ignored, error) -> {
                    pendingLookups.remove(uuid);
                    if (error != null) {
                        plugin.getLogger().warning("[VoiceChat] UUID=" + uuid
                                + " updateStatus failed: " + error.getMessage());
                    }
                });
            }
            event.cancel();
            return;
        }

        if (UNMUTED_SENTINEL.equals(expiry)) {
            return;
        }

        if (expiry != -1L && !UNMUTED_SENTINEL.equals(expiry) && System.currentTimeMillis() > expiry) {
            mutedPlayers.remove(uuid, expiry);
            cleanupPlayer(uuid);
            return;
        }

        event.cancel();
        handleFeedback(uuid, expiry);
    }

    private void handleFeedback(UUID playerId, Long expiry) {
        long now = System.currentTimeMillis();
        if (now - lastWarningTime.getOrDefault(playerId, 0L) < WARNING_COOLDOWN_MS) {
            return;
        }
        lastWarningTime.put(playerId, now);

        plugin.getSchedulerAdapter().runTaskForPlayer(playerId, (Player player) -> {
            if (player == null || !player.isOnline()) return;
            if (expiry == -1L) {
                player.sendActionBar(plugin.getLocaleManager().getMessage("actionbar.voice-muted"));
            } else {
                showBossBar(player, expiry);
            }
        });
    }

    private void showBossBar(Player player, long expiryTime) {
        final UUID uuid = player.getUniqueId();
        long remainingMillis = expiryTime - System.currentTimeMillis();
        String timeString = TimeUtil.formatDuration(remainingMillis / 1000);

        final Component title = plugin.getLocaleManager().getMessage("bossbar.voice-mute.title",
                Placeholder.unparsed("time_remaining", timeString));

        BossBar.Color color;
        try {
            color = BossBar.Color.valueOf(plugin.getConfigManager()
                    .getString("bossbar.voice-mute.color", "RED").toUpperCase());
        } catch (Exception e) {
            color = BossBar.Color.RED;
        }

        BossBar.Overlay style;
        try {
            style = BossBar.Overlay.valueOf(plugin.getConfigManager()
                    .getString("bossbar.voice-mute.style", "PROGRESS").toUpperCase());
        } catch (Exception e) {
            style = BossBar.Overlay.PROGRESS;
        }

        final BossBar.Color finalColor = color;
        final BossBar.Overlay finalStyle = style;

        BossBar bar = activeBossBars.computeIfAbsent(uuid, k -> {
            BossBar b = BossBar.bossBar(title, 1.0f, finalColor, finalStyle);
            player.showBossBar(b);
            return b;
        });

        bar.name(title);

        plugin.getSchedulerAdapter().runTaskLater(() -> {
            plugin.getSchedulerAdapter().runTaskForPlayer(uuid, livePlayer -> {
                if (System.currentTimeMillis() - lastWarningTime.getOrDefault(uuid, 0L) >= 1500) {
                    BossBar existing = activeBossBars.remove(uuid);
                    if (existing != null && livePlayer.isOnline()) {
                        livePlayer.hideBossBar(existing);
                    }
                }
            });
        }, 40L);
    }

    private long currentStatusVersion(UUID uuid) {
        return statusVersions.getOrDefault(uuid, 0L);
    }

    private void setStatusAndAdvanceVersion(UUID uuid, long expiry) {
        statusVersions.compute(uuid, (ignored, current) -> {
            mutedPlayers.put(uuid, expiry);
            return (current == null ? 0L : current) + 1L;
        });
    }

    private void publishStatusIfCurrent(UUID uuid, long expiry, long version) {
        if (shutdown) return;
        statusVersions.compute(uuid, (ignored, current) -> {
            long currentVersion = current == null ? 0L : current;
            if (currentVersion == version && !shutdown) {
                mutedPlayers.put(uuid, expiry);
            }
            return currentVersion;
        });
    }

    public void mutePlayer(UUID uuid) {
        mutePlayer(uuid, -1L);
    }

    public void mutePlayer(UUID uuid, long expiry) {
        setStatusAndAdvanceVersion(uuid, expiry <= 0 ? -1L : expiry);
    }

    public void unmutePlayer(UUID uuid) {
        setStatusAndAdvanceVersion(uuid, UNMUTED_SENTINEL);
        cleanupPlayer(uuid);
    }

    public void cleanupPlayer(UUID uuid) {
        lastWarningTime.remove(uuid);
        BossBar bar = activeBossBars.remove(uuid);
        if (bar != null) {
            plugin.getSchedulerAdapter().runTaskForPlayer(uuid, player -> {
                if (player.isOnline()) player.hideBossBar(bar);
            });
        }
        pendingLookups.remove(uuid);
    }

    public CompletableFuture<Void> updateStatus(UUID uuid) {
        if (shutdown) return CompletableFuture.completedFuture(null);
        long version = currentStatusVersion(uuid);
        if (plugin.getConfigManager().isGeyserEnabled()) {
            try {
                if (FloodgateApi.getInstance().isFloodgatePlayer(uuid)) {
                    publishStatusIfCurrent(uuid, UNMUTED_SENTINEL, version);
                    return CompletableFuture.completedFuture(null);
                }
            } catch (NoClassDefFoundError | Exception ignored) {}
        }

        return plugin.getPunishmentService().getActiveVoiceMute(uuid).thenAccept(opt -> {
            long expiry = UNMUTED_SENTINEL;
            if (opt.isPresent() && !opt.get().isExpired()) {
                Punishment p = opt.get();
                expiry = p.getExpiryTime() <= 0 ? -1L : p.getExpiryTime();
            }
            publishStatusIfCurrent(uuid, expiry, version);
        }).exceptionally(error -> {
            plugin.getLogger().warning("[VoiceChat] UUID=" + uuid
                    + " updateStatus failed: " + error.getMessage());
            return null;
        });
    }

    public void invalidate(UUID uuid) {
        statusVersions.compute(uuid, (ignored, current) -> {
            mutedPlayers.remove(uuid);
            return (current == null ? 0L : current) + 1L;
        });
    }

    public void shutdown() {
        shutdown = true;
        for (Map.Entry<UUID, BossBar> e : activeBossBars.entrySet()) {
            UUID playerUuid = e.getKey();
            BossBar bar = e.getValue();
            plugin.getSchedulerAdapter().runTaskForPlayer(playerUuid, player -> {
                if (player.isOnline()) player.hideBossBar(bar);
            });
        }
        activeBossBars.clear();
        mutedPlayers.clear();
        lastWarningTime.clear();
        pendingLookups.clear();
        statusVersions.clear();
        try {
            org.bukkit.event.HandlerList.unregisterAll(this);
        } catch (Exception ignored) {}
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        // Join always reloads persistent state, so retaining active entries
        // after disconnect only leaks historical players and risks stale data.
        invalidate(uuid);
        cleanupPlayer(uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        updateStatus(event.getPlayer().getUniqueId());
    }
}
