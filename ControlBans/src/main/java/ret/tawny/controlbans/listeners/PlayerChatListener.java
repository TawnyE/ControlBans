package ret.tawny.controlbans.listeners;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.services.PunishmentService;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class PlayerChatListener implements Listener {

    private final ControlBansPlugin plugin;
    private final PunishmentService punishmentService;

    private record MuteState(boolean muted, boolean shadow, long expiry) {
        private static MuteState notMuted() {
            // Negative lookups are deliberately short-lived. Besides bounding
            // stale cross-server state, this is a final safety net for IP mutes
            // which can affect accounts other than the named target.
            return new MuteState(false, false, System.currentTimeMillis() + 5_000L);
        }

        private static MuteState fromPunishment(Punishment punishment) {
            if (punishment == null || punishment.isExpired()) {
                return notMuted();
            }
            String reason = punishment.getReason();
            boolean shadow = reason != null && reason.startsWith("[SHADOW]");
            return new MuteState(true, shadow, punishment.getExpiryTime());
        }
    }

    /** Immutable player state captured in the player's own region. */
    private record ChatSessionSnapshot(UUID uuid, String ip, boolean bypassChat) {
    }

    private static final long CHAT_SESSION_TIMEOUT_MS = 1000L;

    private final Map<UUID, MuteState> muteStates = new ConcurrentHashMap<>();
    private final Map<UUID, Long> muteStateVersions = new ConcurrentHashMap<>();
    private final AtomicLong muteStateGeneration = new AtomicLong();

    private final Map<UUID, Long> lastNotification = new ConcurrentHashMap<>();

    public PlayerChatListener(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.punishmentService = plugin.getPunishmentService();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerChat(AsyncChatEvent event) {
        // The async event owns the live Player, but the plugin must not retain
        // it after this handler returns. Capture only the immutable identity
        // and resolve the player again in its owning region when needed.
        UUID playerId = event.getPlayer().getUniqueId();
        handleChat(playerId, event);
    }

    private void handleChat(UUID playerId, AsyncChatEvent modernEvent) {
        ChatSessionSnapshot session = captureChatSession(playerId);
        if (session == null) {
            // A chat event cannot safely continue when the player's region
            // cannot provide a current address/permission snapshot.
            cancelEvent(modernEvent);
            return;
        }

        if (!plugin.getChatManager().canChat(session.uuid(), session.bypassChat())) {
            cancelEvent(modernEvent);
            return;
        }

        MuteState cachedState = muteStates.get(session.uuid());
        if (isExpired(cachedState)) {
            muteStates.remove(session.uuid());
            cachedState = null;
        }

        if (cachedState != null) {
            enforceMuteState(session, cachedState, modernEvent);
            return;
        }

        // Cache miss: one bounded direct DB check. Positive states remain
        // until their punishment expires or is invalidated; negative states
        // expire after five seconds as a cross-server safety net.
        long generation = muteStateGeneration.get();
        long version = currentMuteStateVersion(session.uuid());
        MuteState state = resolveStateForChat(session.uuid(), session.ip());
        if (state != null && publishMuteStateIfCurrent(session.uuid(), state, generation, version)) {
            enforceMuteState(session, state, modernEvent);
            return;
        }

        // A punishment changed while this lookup was running. Never publish or
        // enforce its older result over the newer decision.
        MuteState newerState = muteStates.get(session.uuid());
        enforceMuteState(session, state == null || newerState == null
                ? failClosedState() : newerState, modernEvent);
    }

    /** Hard upper bound for the chat-path mute lookup. */
    private static final long CHAT_LOOKUP_TIMEOUT_MS = 2000L;

    /** Fail-closed state used when the database does not answer in time. */
    private static MuteState failClosedState() {
        return new MuteState(true, false, System.currentTimeMillis() + 10_000L);
    }

    /**
     * Resolves the mute state for the chat path. Returns {@code null} when
     * the lookup failed (the caller then fails closed without caching it).
     */
    private MuteState resolveStateForChat(UUID uuid, String ip) {
        try {
            return buildMuteState(uuid, ip).get(CHAT_LOOKUP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            plugin.getLogger().warning("Mute lookup for " + uuid + " timed out — failing closed for this message.");
            return null;
        }
    }

    private CompletableFuture<MuteState> buildMuteState(UUID uuid, String ip) {
        return punishmentService.getActiveMuteForEnforcement(uuid).thenCompose(opt -> {
            if (opt.isPresent() && !opt.get().isExpired()) {
                return java.util.concurrent.CompletableFuture.completedFuture(MuteState.fromPunishment(opt.get()));
            }
            if (ip == null) {
                return java.util.concurrent.CompletableFuture.completedFuture(MuteState.notMuted());
            }
            return punishmentService.getActiveIpMute(ip)
                    .thenApply(ipOpt -> ipOpt.filter(punishment -> !punishment.isExpired())
                            .map(MuteState::fromPunishment)
                            .orElse(MuteState.notMuted()));
        });
    }

    private static boolean isExpired(MuteState state) {
        return state != null && state.expiry() > 0 && System.currentTimeMillis() > state.expiry();
    }

    private long currentMuteStateVersion(UUID uuid) {
        return muteStateVersions.getOrDefault(uuid, 0L);
    }

    private boolean publishMuteStateIfCurrent(UUID uuid, MuteState state,
                                               long generation, long version) {
        if (muteStateGeneration.get() != generation) {
            return false;
        }
        boolean[] published = {false};
        muteStateVersions.compute(uuid, (ignored, current) -> {
            long currentVersion = current == null ? 0L : current;
            if (muteStateGeneration.get() != generation || currentVersion != version) {
                return currentVersion;
            }
            muteStates.put(uuid, state);
            published[0] = true;
            return currentVersion;
        });
        return published[0];
    }

    private void enforceMuteState(ChatSessionSnapshot session, MuteState state,
                                  AsyncChatEvent modernEvent) {
        if (!state.muted()) {
            return;
        }

        if (state.shadow()) {
            if (modernEvent != null) {
                Set<UUID> permittedViewers = captureShadowViewers(modernEvent);
                modernEvent.viewers().removeIf(viewer ->
                        viewer instanceof Player viewerPlayer
                                && !session.uuid().equals(viewerPlayer.getUniqueId())
                                && !permittedViewers.contains(viewerPlayer.getUniqueId())
                );
            }
            return;
        }

        cancelEvent(modernEvent);
        sendMuteMessage(session.uuid(), session.ip());
    }

    /**
     * Captures the sender's current address and permissions in the sender's
     * entity region. Only the UUID crosses from the async chat thread; the
     * live Player is supplied by the scheduler inside the owning region and
     * is never retained by an asynchronous callback.
     */
    private ChatSessionSnapshot captureChatSession(UUID playerId) {
        try {
            return plugin.getSchedulerAdapter().callSyncForPlayer(playerId, (Player player) -> {
                String ip = punishmentService.getPlayerResolver().getPlayerIp(player);
                return new ChatSessionSnapshot(
                        player.getUniqueId(),
                        ip,
                        player.hasPermission("controlbans.bypass.chat")
                );
            }).get(CHAT_SESSION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            plugin.getLogger().warning("Could not capture the chat session for "
                    + playerId + "; failing closed for this message.");
            return null;
        }
    }

    /**
     * Reads the shadow-mute viewer permission in each viewer's own region.
     * Unknown/failed viewers are conservatively removed from a shadowed
     * message, so a permission lookup failure cannot disclose the message.
     *
     * <p>Only immutable viewer UUIDs cross the asynchronous boundary. The
     * result is copied into an immutable set before it is returned, so a late
     * permission callback cannot mutate the authorization decision already
     * made for this message.</p>
     */
    private Set<UUID> captureShadowViewers(AsyncChatEvent event) {
        Map<UUID, Boolean> permissionResults = new ConcurrentHashMap<>();
        List<CompletableFuture<Void>> checks = new java.util.ArrayList<>();
        for (Object viewer : event.viewers()) {
            if (!(viewer instanceof Player viewerPlayer)) continue;
            UUID viewerUuid = viewerPlayer.getUniqueId();
            checks.add(captureShadowPermission(viewerUuid).thenAccept(allowed -> {
                permissionResults.put(viewerUuid, Boolean.TRUE.equals(allowed));
            }));
        }

        try {
            CompletableFuture.allOf(checks.toArray(new CompletableFuture[0]))
                    .get(CHAT_SESSION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            plugin.getLogger().fine("Shadow-mute viewer permission snapshot timed out; "
                    + "unknown viewers will not receive the shadowed message.");
        }

        Set<UUID> permitted = ConcurrentHashMap.newKeySet();
        for (Map.Entry<UUID, Boolean> result : permissionResults.entrySet()) {
            if (Boolean.TRUE.equals(result.getValue())) {
                permitted.add(result.getKey());
            }
        }
        return Set.copyOf(permitted);
    }

    private CompletableFuture<Boolean> captureShadowPermission(UUID playerId) {
        return plugin.getSchedulerAdapter()
                .callSyncForPlayer(playerId,
                        (Player player) -> player.hasPermission("controlbans.shadowmute.see"))
                .exceptionally(error -> false);
    }

    public void preloadMuteState(UUID uuid, String ip) {
        long generation = muteStateGeneration.get();
        long version = currentMuteStateVersion(uuid);
        buildMuteState(uuid, ip).thenAccept(state ->
                publishMuteStateIfCurrent(uuid, state, generation, version));
    }

    /**
     * Preloads the mute state for an online player. The join event contributes
     * only the UUID; the live Player is resolved and used inside its entity
     * region and is not retained by the asynchronous database callback.
     */
    private void preloadMuteState(UUID playerId) {
        plugin.getSchedulerAdapter().callSyncForPlayer(playerId, (Player player) -> {
            if (player == null || !player.isOnline()) {
                return null;
            }
            String ip = punishmentService.getPlayerResolver().getPlayerIp(player);
            return new ChatSessionSnapshot(
                    player.getUniqueId(),
                    ip,
                    player.hasPermission("controlbans.bypass.chat")
            );
        }).thenAccept(snapshot -> {
            if (snapshot != null) {
                preloadMuteState(snapshot.uuid(), snapshot.ip());
            }
        });
    }

    private void sendMuteMessage(UUID uuid, String ip) {
        long now = System.currentTimeMillis();

        if (now - lastNotification.getOrDefault(uuid, 0L) < 2000)
            return;
        lastNotification.put(uuid, now);

        punishmentService.getActiveMute(uuid).thenCompose(opt -> {
            if (opt.isPresent()) {
                return CompletableFuture.completedFuture(opt);
            }

            if (ip == null) {
                return CompletableFuture.completedFuture(opt);
            }

            return punishmentService.getActiveIpMute(ip);
        }).thenAccept(opt -> {
            if (opt.isEmpty() || opt.get().isExpired()) return;

            List<Component> messageLines = plugin.getNotificationService().formatMuteScreen(opt.get());
            plugin.getSchedulerAdapter().runTaskForPlayer(uuid, player -> {
                for (Component line : messageLines) {
                    player.sendMessage(line);
                }
            });
        });
    }

    private void cancelEvent(AsyncChatEvent modernEvent) {
        if (modernEvent != null) {
            modernEvent.setCancelled(true);
            modernEvent.viewers().clear();
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        preloadMuteState(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        invalidateMuteCache(uuid);
        lastNotification.remove(uuid);
        if (plugin.getReportService() != null) {
            plugin.getReportService().cleanupPlayer(uuid);
        }
    }

    public void cacheMuteState(UUID uuid, Punishment punishment) {
        muteStateVersions.compute(uuid, (ignored, current) -> {
            muteStates.put(uuid, MuteState.fromPunishment(punishment));
            return (current == null ? 0L : current) + 1L;
        });
    }

    public void invalidateMuteCache(UUID uuid) {
        muteStateVersions.compute(uuid, (ignored, current) -> {
            muteStates.remove(uuid);
            return (current == null ? 0L : current) + 1L;
        });
    }

    public void clearAllMuteStates() {
        muteStateGeneration.incrementAndGet();
        muteStates.clear();
        lastNotification.clear();
    }

    public boolean isMutedOrUnknown(UUID uuid) {
        MuteState state = muteStates.get(uuid);
        // DiscordSRV can receive a chat message before the normal in-game
        // chat path has populated the cache. Treat that unknown state as
        // muted so the integration cannot bypass an active punishment.
        if (state == null) return true;
        if (isExpired(state)) {
            muteStates.remove(uuid);
            return true;
        }
        return state.muted();
    }

    private String getPlayerIp(Player player) {
        return punishmentService.getPlayerResolver().getPlayerIp(player);
    }

    public boolean isMuted(UUID uuid) {
        MuteState state = muteStates.get(uuid);
        if (state == null) return false;
        if (isExpired(state)) {
            muteStates.remove(uuid);
            return false;
        }
        return state.muted();
    }

    private MuteState resolveStateSync(Player player) {
        UUID uuid = player.getUniqueId();
        MuteState state = muteStates.get(uuid);
        if (state != null) {
            if (isExpired(state)) {
                muteStates.remove(uuid);
            } else {
                return state;
            }
        }

        // Cache miss on a sync path (commands/signs/books): never perform
        // database I/O on a region tick thread. Start an asynchronous refresh
        // and fail closed for this event; the next event can use the result.
        String ip = getPlayerIp(player);
        preloadMuteState(uuid, ip);
        return failClosedState();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommandPreprocess(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        MuteState state = resolveStateSync(player);
        if (state.muted()) {
            String message = event.getMessage().toLowerCase();
            String command = message.split(" ")[0].substring(1);
            // Strip a namespace prefix so e.g. /minecraft:msg matches "msg".
            int colonIndex = command.indexOf(':');
            if (colonIndex >= 0) {
                command = command.substring(colonIndex + 1);
            }
            List<String> blockedCommands = plugin.getConfigManager().getMutesBlockedCommands();
            if (blockedCommands != null && blockedCommands.stream().map(String::toLowerCase).anyMatch(command::equals)) {
                event.setCancelled(true);
                sendMuteMessage(player.getUniqueId(), getPlayerIp(player));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSignChange(org.bukkit.event.block.SignChangeEvent event) {
        if (!plugin.getConfigManager().isMutesBlockSigns()) return;
        Player player = event.getPlayer();
        MuteState state = resolveStateSync(player);
        if (state.muted()) {
            String replaceText = plugin.getConfigManager().getMutesSignReplacementText();
            for (int i = 0; i < 4; i++) {
                event.line(i, Component.text(replaceText));
            }
            sendMuteMessage(player.getUniqueId(), getPlayerIp(player));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBookEdit(org.bukkit.event.player.PlayerEditBookEvent event) {
        if (!plugin.getConfigManager().isMutesBlockSigns()) return;
        Player player = event.getPlayer();
        MuteState state = resolveStateSync(player);
        if (state.muted()) {
            String replaceText = plugin.getConfigManager().getMutesSignReplacementText();
            org.bukkit.inventory.meta.BookMeta meta = event.getNewBookMeta();
            meta.pages(java.util.Collections.singletonList(Component.text(replaceText)));
            event.setNewBookMeta(meta);
            event.setCancelled(true);
            sendMuteMessage(player.getUniqueId(), getPlayerIp(player));
        }
    }
}
