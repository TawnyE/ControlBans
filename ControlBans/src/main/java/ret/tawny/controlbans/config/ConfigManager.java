package ret.tawny.controlbans.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class ConfigManager {

    private final ControlBansPlugin plugin;
    private volatile FileConfiguration config;
    private final Map<String, Object> cachedValues = new ConcurrentHashMap<>();
    private final ReentrantLock fileLock = new ReentrantLock();

    public ConfigManager(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Loads the configuration during plugin startup. Runtime reloads use
     * {@link #reloadAsync()} so filesystem work never runs on a tick thread.
     */
    public void loadConfig() {
        fileLock.lock();
        try {
            loadConfigLocked();
        } finally {
            fileLock.unlock();
        }
    }

    /**
     * Re-reads config.yml and the bundled update metadata off the server's
     * tick threads. The update and load are serialized with runtime setting
     * changes so the owner file cannot be overwritten by a racing writer.
     */
    public CompletableFuture<Void> reloadAsync() {
        SchedulerAdapter scheduler = plugin.getSchedulerAdapter();
        if (scheduler == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Scheduler is not initialized"));
        }
        return scheduler.supplyAsync(() -> {
            fileLock.lock();
            try {
                if (!ConfigUpdater.update(plugin)) {
                    throw new IllegalStateException("Failed to update config.yml");
                }
                loadConfigLocked();
                return null;
            } finally {
                fileLock.unlock();
            }
        });
    }

    /**
     * Applies one owner setting and reloads the resulting file atomically.
     * The copy-on-write update avoids mutating the live configuration while
     * other threads are reading it.
     */
    public CompletableFuture<Void> updateValueAndReloadAsync(String path, Object value) {
        if (path == null || path.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Configuration path is required"));
        }
        return updateValuesAsync(Map.of(path, value));
    }

    /**
     * Applies owner settings off the tick threads and publishes the new
     * configuration snapshot. Callers that need the rest of the plugin to
     * reload can compose their service reload after this future completes.
     */
    public CompletableFuture<Void> updateValuesAsync(Map<String, Object> values) {
        if (values == null || values.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Configuration values are required"));
        }
        SchedulerAdapter scheduler = plugin.getSchedulerAdapter();
        if (scheduler == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Scheduler is not initialized"));
        }
        return scheduler.supplyAsync(() -> {
            fileLock.lock();
            try {
                FileConfiguration current = config;
                if (current == null) {
                    current = plugin.getConfig();
                }
                FileConfiguration updated = YamlConfiguration.loadConfiguration(
                        new java.io.StringReader(current.saveToString()));
                for (Map.Entry<String, Object> entry : values.entrySet()) {
                    updated.set(entry.getKey(), entry.getValue());
                }

                File configFile = new File(plugin.getDataFolder(), "config.yml");
                try {
                    saveConfigAtomically(updated, configFile);
                } catch (IOException exception) {
                    throw new java.io.UncheckedIOException("Failed to save config.yml", exception);
                }

                if (!ConfigUpdater.update(plugin)) {
                    throw new IllegalStateException("Failed to update config.yml");
                }
                loadConfigLocked();
                return null;
            } finally {
                fileLock.unlock();
            }
        });
    }

    private void saveConfigAtomically(FileConfiguration updated, File configFile) throws IOException {
        Path target = configFile.toPath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path temporary = target.resolveSibling(target.getFileName().toString() + ".tmp");
        Files.writeString(temporary, updated.saveToString(), StandardCharsets.UTF_8);
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void loadConfigLocked() {
        quarantineBrokenConfig();
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration loaded = plugin.getConfig();
        syncConfigWithDefaults(loaded);
        this.config = loaded;
        cachedValues.clear();
        // Keep timestamps consistent across the network — respect configured timezone/date-format
        try {
            ret.tawny.controlbans.util.TimeUtil.configure(getDateFormat(), getTimezoneId());
        } catch (Exception ignored) {}
        plugin.getLogger().info("Configuration loaded");
    }

    /**
     * Quarantines an unparseable config.yml instead of silently running on
     * defaults: Bukkit's {@code reloadConfig()} swallows YAML errors and loads
     * an EMPTY configuration, which would otherwise look like "everything is
     * missing" with no explanation. The broken file is renamed (never
     * deleted), a fresh default is generated in its place, and the user is
     * told how to re-apply their settings.
     */
    private void quarantineBrokenConfig() {
        File configFile = new File(plugin.getDataFolder(), "config.yml");
        if (!configFile.isFile()) {
            return;
        }
        String healthError = YamlHealth.validate(configFile);
        if (healthError == null) {
            return;
        }
        plugin.getLogger().warning("------------------------------------------------------------");
        plugin.getLogger().warning("config.yml could not be read (" + healthError + ").");
        plugin.getLogger().warning("This is usually a spacing or indentation mistake in the YAML.");
        File backup = YamlHealth.quarantine(configFile);
        if (backup != null) {
            plugin.getLogger().warning("Your old file was kept as " + backup.getName() + ".");
            try {
                plugin.saveResource("config.yml", true);
                plugin.getLogger().warning("A fresh default config.yml was created — re-apply your settings from the backup.");
            } catch (IllegalArgumentException extractFailure) {
                plugin.getLogger().severe("Could not extract a default config.yml from the plugin JAR: "
                        + extractFailure.getMessage());
            }
        } else {
            plugin.getLogger().warning("The file could not be renamed automatically — please fix or remove it by hand, then restart.");
        }
        plugin.getLogger().warning("------------------------------------------------------------");
    }

    public String getTimezoneId() { return getCachedOrLoad("time-format.timezone", String.class, "UTC"); }
    public String getDateFormat() { return getCachedOrLoad("time-format.date-format", String.class, "yyyy-MM-dd HH:mm:ss"); }
    public boolean isDebugLoggingEnabled() { return getCachedOrLoad("performance.debug-logging", Boolean.class, false); }

    private <T extends Number> T getNumber(FileConfiguration current, String key, T defaultValue) {
        Object value = current.get(key, defaultValue);
        if (value instanceof Number num) {
            if (defaultValue instanceof Long) return (T) Long.valueOf(num.longValue());
            if (defaultValue instanceof Integer) return (T) Integer.valueOf(num.intValue());
            if (defaultValue instanceof Double) return (T) Double.valueOf(num.doubleValue());
        }
        return defaultValue;
    }

    @SuppressWarnings("unchecked")
    private <T> T getCachedOrLoad(String key, Class<T> type, T defaultValue) {
        FileConfiguration current = config;
        if (current == null) {
            return defaultValue;
        }
        Object value = cachedValues.computeIfAbsent(key, k -> {
            if (defaultValue instanceof Number) {
                return getNumber(current, k, (Number) defaultValue);
            }
            Object raw = current.get(k, defaultValue);
            if (type == Boolean.class) {
                if (raw instanceof Boolean) {
                    return raw;
                }
                plugin.getLogger().warning("Config key '" + k + "' must be a Boolean (true/false) but is "
                        + describeType(raw) + " — using default " + defaultValue);
                return defaultValue;
            }
            if (type == String.class) {
                if (raw instanceof String) {
                    return raw;
                }
                // Lenient coercion for simple scalars (e.g. an unquoted number), hard-fail otherwise
                if (raw instanceof Number || raw instanceof Boolean) {
                    return String.valueOf(raw);
                }
                plugin.getLogger().warning("Config key '" + k + "' must be a String but is "
                        + describeType(raw) + " — using default " + defaultValue);
                return defaultValue;
            }
            return raw;
        });
        return type.cast(value);
    }

    private static String describeType(Object raw) {
        return raw == null ? "null" : raw.getClass().getSimpleName() + " (" + raw + ")";
    }

    public String getLanguage() { return getCachedOrLoad("language", String.class, "en"); }

    /** Reads a string from the current immutable configuration snapshot. */
    public String getString(String path, String defaultValue) {
        FileConfiguration current = config;
        if (current == null) return defaultValue;
        return current.getString(path, defaultValue);
    }

    public String getString(String path) {
        return getString(path, null);
    }

    /** Reads an integer from the current immutable configuration snapshot. */
    public int getInt(String path, int defaultValue) {
        FileConfiguration current = config;
        if (current == null) return defaultValue;
        return current.getInt(path, defaultValue);
    }

    public int getInt(String path) {
        return getInt(path, 0);
    }

    /** Reads a long from the current immutable configuration snapshot. */
    public long getLong(String path, long defaultValue) {
        FileConfiguration current = config;
        if (current == null) return defaultValue;
        return current.getLong(path, defaultValue);
    }

    public long getLong(String path) {
        return getLong(path, 0L);
    }

    /** Reads a boolean from the current immutable configuration snapshot. */
    public boolean getBoolean(String path, boolean defaultValue) {
        FileConfiguration current = config;
        if (current == null) return defaultValue;
        return current.getBoolean(path, defaultValue);
    }

    public boolean getBoolean(String path) {
        return getBoolean(path, false);
    }

    // --- versioned file sync (config.yml / locales/en.yml) ---
    /** Whether the plugin may update the values in the owner's config.yml. */
    public boolean isConfigAutoUpdateEnabled() { return getCachedOrLoad(ConfigUpdater.AUTO_UPDATE_KEY, Boolean.class, true); }
    /** Whether the owner asked for a one-shot re-sync of config.yml. */
    public boolean isConfigResyncRequested() { return getCachedOrLoad(ConfigUpdater.RESYNC_KEY, Boolean.class, false); }
    /** Whether the plugin may update the values in the owner's locale file. */
    public boolean isLocaleAutoUpdateEnabled() { return getCachedOrLoad(ConfigUpdater.LOCALE_AUTO_UPDATE_KEY, Boolean.class, true); }
    /** Whether the owner asked for a one-shot re-sync of the locale file. */
    public boolean isLocaleResyncRequested() { return getCachedOrLoad(ConfigUpdater.LOCALE_RESYNC_KEY, Boolean.class, false); }
    /** The bundled config version that was last applied to the owner's file. */
    public int getConfigVersion() { return getCachedOrLoad(ConfigUpdater.VERSION_KEY, Integer.class, 0); }

    public String getDatabaseType() { return getCachedOrLoad("database.type", String.class, "sqlite"); }
    public String getDatabaseHost() { return getCachedOrLoad("database.host", String.class, "localhost"); }
    public int getDatabasePort() { return getCachedOrLoad("database.port", Integer.class, 3306); }
    public String getDatabaseName() { return getCachedOrLoad("database.name", String.class, "controlbans"); }
    public String getDatabaseUsername() { return getCachedOrLoad("database.username", String.class, "root"); }
    public String getDatabasePassword() { return getCachedOrLoad("database.password", String.class, "password"); }
    public String getDatabaseSqliteFile() { return getCachedOrLoad("database.sqlite.file", String.class, "controlbans.db"); }
    public boolean isDatabaseSslEnabled() { return getCachedOrLoad("database.ssl.enabled", Boolean.class, true); }
    public boolean isDatabaseCertificateVerificationEnabled() {
        return getCachedOrLoad("database.ssl.verify-server-certificate", Boolean.class, false);
    }

    public int getPoolMaximumSize() { return getCachedOrLoad("database.pool.maximum-pool-size", Integer.class, 10); }
    public int getPoolMinimumIdle() { return getCachedOrLoad("database.pool.minimum-idle", Integer.class, 5); }
    public long getConnectionTimeout() { return getCachedOrLoad("database.pool.connection-timeout", Long.class, 30000L); }
    public long getIdleTimeout() { return getCachedOrLoad("database.pool.idle-timeout", Long.class, 300000L); }
    public long getMaxLifetime() { return getCachedOrLoad("database.pool.max-lifetime", Long.class, 1800000L); }

    public boolean isStealthModeEnabled() { return getCachedOrLoad("stealth-mode.enabled", Boolean.class, false); }
    public String getStealthDummyIp() { return getCachedOrLoad("stealth-mode.dummy-ip", String.class, "0.0.0.0"); }
    public boolean isStealthBypassAltDetection() { return getCachedOrLoad("stealth-mode.bypass-alt-detection", Boolean.class, true); }
    public boolean isStealthSuppressAltAlerts() { return getCachedOrLoad("stealth-mode.suppress-alt-alerts", Boolean.class, true); }

    public boolean isAltPunishEnabled() { return getCachedOrLoad("alts-punish.enabled", Boolean.class, false); }
    public boolean isAltPunishApplyBans() { return getCachedOrLoad("alts-punish.apply-to.bans", Boolean.class, true); }
    public boolean isAltPunishApplyTempBans() { return getCachedOrLoad("alts-punish.apply-to.tempbans", Boolean.class, false); }
    public boolean isAltPunishApplyMutes() { return getCachedOrLoad("alts-punish.apply-to.mutes", Boolean.class, false); }
    public int getAltMaxPunishments() { return getCachedOrLoad("alts-punish.safety.max-alts", Integer.class, 5); }
    public int getAltIpAccountLimit() { return getCachedOrLoad("alts-punish.safety.ip-account-limit", Integer.class, 15); }
    public boolean isAltJoinAlertEnabled() { return getCachedOrLoad("alts-punish.join-alert.enabled", Boolean.class, true); }
    public int getAltJoinAlertMaxNames() { return getCachedOrLoad("alts-punish.join-alert.max-names", Integer.class, 5); }
    public boolean isAltBypassEnabled() { return getCachedOrLoad("alts-punish.bypass.enabled", Boolean.class, true); }
    public String getAltBypassPermission() { return getCachedOrLoad("alts-punish.bypass.permission", String.class, "controlbans.bypass.alts"); }

    public boolean isDiscordEnabled() { return getCachedOrLoad("integrations.discord.enabled", Boolean.class, false); }
    public String getDiscordWebhookUrl() { return getCachedOrLoad("integrations.discord.webhook-url", String.class, ""); }
    public ConfigurationSection getDiscordMessageConfig(String type) {
        FileConfiguration current = config;
        return current == null ? null : current.getConfigurationSection("integrations.discord.messages." + type);
    }
    public boolean isGeyserEnabled() { return getCachedOrLoad("integrations.geyser.enabled", Boolean.class, false); }
    public String getBedrockPrefix() { return getCachedOrLoad("integrations.geyser.bedrock-prefix", String.class, "."); }
    public boolean isVoiceChatIntegrationEnabled() { return getCachedOrLoad("integrations.voicechat.enabled", Boolean.class, false); }

    public boolean isCacheEnabled() { return getCachedOrLoad("cache.enabled", Boolean.class, true); }
    public long getPlayerLookupTTL() { return getCachedOrLoad("cache.ttl.player-lookup", Long.class, 300L); }
    public long getPunishmentCheckTTL() { return getCachedOrLoad("cache.ttl.punishment-check", Long.class, 60L); }

    public long getOfflineSuggestionsTTL() { return getCachedOrLoad("cache.ttl.offline-suggestions", Long.class, 30L); }
    public int getCacheMaxSize() { return getCachedOrLoad("cache.max-size", Integer.class, 10000); }

    public String getDefaultBanReason() { return getCachedOrLoad("punishments.default-reasons.ban", String.class, "Unspecified"); }
    public String getDefaultMuteReason() { return getCachedOrLoad("punishments.default-reasons.mute", String.class, "Unspecified"); }
    public String getDefaultWarnReason() { return getCachedOrLoad("punishments.default-reasons.warn", String.class, "Unspecified"); }
    public String getDefaultKickReason() { return getCachedOrLoad("punishments.default-reasons.kick", String.class, "Disconnected"); }
    public long getMaxTempBanDuration() { return getCachedOrLoad("punishments.max-duration.tempban", Long.class, 2592000L); }
    public long getMaxTempMuteDuration() { return getCachedOrLoad("punishments.max-duration.tempmute", Long.class, 604800L); }
    public boolean isBroadcastEnabled() { return getCachedOrLoad("punishments.broadcast.enabled", Boolean.class, true); }
    public boolean isBroadcastConsole() { return getCachedOrLoad("punishments.broadcast.console", Boolean.class, true); }
    public boolean isBroadcastPlayers() { return getCachedOrLoad("punishments.broadcast.players", Boolean.class, true); }
    public boolean isSilentByDefault() { return getCachedOrLoad("punishments.broadcast.silent-by-default", Boolean.class, false); }

    public boolean isMutesBlockSigns() { return getCachedOrLoad("punishments.mutes.block-signs", Boolean.class, true); }
    public String getMutesSignReplacementText() { return getCachedOrLoad("punishments.mutes.sign-replacement-text", String.class, "[MUTED]"); }
    public List<String> getMutesBlockedCommands() {
        FileConfiguration current = config;
        return current == null ? List.of() : List.copyOf(current.getStringList("punishments.mutes.blocked-commands"));
    }

    public boolean isStaffAlertsEnabled() { return getCachedOrLoad("staff-alerts.enabled", Boolean.class, true); }
    public boolean isStaffAlertSoundEnabled() { return getCachedOrLoad("staff-alerts.sound.enabled", Boolean.class, true); }
    public String getStaffAlertSound() { return getCachedOrLoad("staff-alerts.sound.type", String.class, "BLOCK_NOTE_BLOCK_PLING"); }
    public float getStaffAlertVolume() { return getCachedOrLoad("staff-alerts.sound.volume", Double.class, 0.7).floatValue(); }
    public float getStaffAlertPitch() { return getCachedOrLoad("staff-alerts.sound.pitch", Double.class, 1.5).floatValue(); }

    public String getAppealLink() { return getCachedOrLoad("appeals.appeal-link", String.class, "discord.gg/yourserver"); }
    public boolean isAppealsEnabled() { return getCachedOrLoad("appeals.enabled", Boolean.class, true); }
    public Duration getAppealCooldown() {
        long hours = getCachedOrLoad("appeals.cooldown-hours", Long.class, 24L);
        return Duration.ofHours(Math.max(0L, hours));
    }
    public int getAppealMaxSubmissions() { return Math.max(0, getCachedOrLoad("appeals.max-submissions", Integer.class, 3)); }
    public Duration getAppealWindowDuration() {
        long days = getCachedOrLoad("appeals.window-days", Long.class, 7L);
        if (days <= 0) return Duration.ZERO;
        return Duration.ofDays(days);
    }

    // /punish UI + escalation presets (escalation.yml)
    public boolean isEscalationEnabled() { return getCachedOrLoad("punish.escalation-enabled", Boolean.class, true); }
    public String getPunishInterface() { return getCachedOrLoad("punish.interface", String.class, "auto"); }
    public String getFreezeDiscord() { return getCachedOrLoad("freeze.discord", String.class, "discord.gg/yourserver"); }

    // --- offence taxonomy (offences.yml) ---

    /** Whether the offence taxonomy is used at all. */
    public boolean isOffencesEnabled() { return getCachedOrLoad("punish.offences-enabled", Boolean.class, true); }

    /** Whether the deprecated escalation.yml presets are still offered in the UI. */
    public boolean isLegacyPresetsEnabled() { return getCachedOrLoad("punish.legacy-presets-enabled", Boolean.class, false); }

    /**
     * Whether a sprite whose texture does not exist is dropped instead of being
     * sent to the client.
     *
     * <p>With this on, a wrong sprite path in {@code offences.yml} makes the
     * menu fall back to the plain icon instead of showing the client's
     * "missing texture" box. Turn it off to use the custom textures of a
     * resource pack.</p>
     */
    public boolean isStrictSprites() { return getCachedOrLoad("punish.sprite-strict", Boolean.class, true); }

    /**
     * Whether a staff member needs the permission of every punishment a tier
     * applies (the same nodes the commands use: {@code controlbans.ban},
     * {@code controlbans.mute}, ...).
     *
     * <p>When this is off, every staff member with {@code controlbans.punish}
     * may apply every tier.</p>
     */
    public boolean isActionPermissionRequired() { return getCachedOrLoad("punish.require-action-permission", Boolean.class, true); }

    /** How long a prior offence keeps counting towards the escalation ladder, in days. */
    public int getEscalationDecayDays() {
        int days = getCachedOrLoad("punish.escalation.decay-days", Integer.class, 90);
        return Math.max(0, days);
    }

    /**
     * Whether an offence counts every offence of its category, not only itself.
     * Useful for servers that want "chat offences" to escalate as a whole.
     */
    public boolean isEscalationCrossOffence() { return getCachedOrLoad("punish.escalation.cross-offence", Boolean.class, false); }

    /** The template used to build the stored reason of an offence punishment. */
    public String getEscalationReasonTemplate() {
        return getCachedOrLoad("punish.escalation.reason-template", String.class, "{offence} ({tier}): {reason}");
    }

    // --- staff rank limits ---

    /** Whether the staff rank duration caps are enforced. */
    public boolean isRankEnabled() { return getCachedOrLoad("punish.rank.enabled", Boolean.class, true); }

    /**
     * The fallback duration cap in days for staff members without a rank
     * permission. {@code 0} means "no cap", which keeps the behaviour of
     * installations that never configured rank limits.
     */
    public int getRankDefaultCapDays() {
        int days = getCachedOrLoad("punish.rank.default-cap-days", Integer.class, 0);
        return Math.max(0, days);
    }

    /** Whether the staff member's rank (from LuckPerms) is shown in the UI. */
    public boolean isRankDisplayEnabled() { return getCachedOrLoad("punish.rank.display-rank", Boolean.class, true); }

    /** Commands a frozen player is still allowed to run (without the leading slash). */
    public List<String> getFreezeAllowedCommands() {
        FileConfiguration current = config;
        if (current == null) return List.of();
        List<?> configured = current.getList("freeze.allowed-commands");
        if (configured == null) return List.of();
        List<String> list = new ArrayList<>();
        for (Object item : configured) {
            if (item != null) {
                String cmd = String.valueOf(item).trim().toLowerCase(java.util.Locale.ROOT).replaceFirst("^/", "");
                if (!cmd.isEmpty()) list.add(cmd);
            }
        }
        return List.copyOf(list);
    }

    /** Whether frozen players are prevented from chatting. */
    public boolean isFreezeBlockChat() { return getCachedOrLoad("freeze.block-chat", Boolean.class, Boolean.TRUE); }
    public String getReportNotifyPermission() { return getCachedOrLoad("report.notify-staff-permission", String.class, "controlbans.alerts.receive"); }
    public boolean isReportEnabled() { return getCachedOrLoad("report.enabled", Boolean.class, true); }
    public long getReportCooldownSeconds() { return getCachedOrLoad("report.cooldown-seconds", Long.class, 60L); }
    public long getReportDuplicateWindowSeconds() { return getCachedOrLoad("report.duplicate-window-seconds", Long.class, 300L); }
    public boolean isReportCustomReasonAllowed() { return getCachedOrLoad("report.allow-custom-reason", Boolean.class, true); }
    public boolean isReportTeleportPlayers() { return getCachedOrLoad("report.teleport-to-players", Boolean.class, true); }

    public List<ReportCategory> getReportCategories() {
        FileConfiguration current = config;
        if (current == null) return List.of();
        List<ReportCategory> categories = new ArrayList<>();
        List<Map<?, ?>> rawList = current.getMapList("report.categories");
        for (Map<?, ?> raw : rawList) {
            if (raw == null) continue;
            Object idObj = raw.get("id");
            String id = idObj != null ? String.valueOf(idObj) : "other";
            Object iconObj = raw.get("icon");
            org.bukkit.Material material = iconObj != null
                    ? org.bukkit.Material.matchMaterial(String.valueOf(iconObj))
                    : null;
            if (material == null) material = org.bukkit.Material.BARRIER;
            Object nameObj = raw.get("name");
            String name = nameObj != null ? String.valueOf(nameObj) : id;
            List<String> lore = new ArrayList<>();
            Object loreObj = raw.get("lore");
            if (loreObj instanceof List<?> loreList) {
                for (Object line : loreList) {
                    if (line != null) lore.add(String.valueOf(line));
                }
            }
            categories.add(new ReportCategory(id, material, name, lore));
        }
        if (categories.isEmpty()) {
            categories.add(new ReportCategory("other", org.bukkit.Material.BOOK, "<aqua>Other</aqua>", List.of("<gray>Something else.")));
        }
        return categories;
    }
    public boolean isNotesEnabled() { return getCachedOrLoad("notes.enabled", Boolean.class, true); }
    public int getNotesMaxPerPlayer() {
        return Math.max(0, getCachedOrLoad("notes.max-notes-per-player", Integer.class, 50));
    }

    public int getJanitorBanRetentionDays() { return getCachedOrLoad("database.janitor.ban-retention-days", Integer.class, 30); }
    public int getJanitorMuteRetentionDays() { return getCachedOrLoad("database.janitor.mute-retention-days", Integer.class, 90); }
    public int getJanitorKickRetentionDays() { return getCachedOrLoad("database.janitor.kick-retention-days", Integer.class, 90); }
    public int getJanitorWarningRetentionDays() { return getCachedOrLoad("database.janitor.warning-retention-days", Integer.class, 90); }
    public int getJanitorReportRetentionDays() { return getCachedOrLoad("database.janitor.report-retention-days", Integer.class, 60); }

    private void syncConfigWithDefaults(FileConfiguration targetConfig) {
        try (InputStream defaultConfigStream = plugin.getResource("config.yml")) {
            if (defaultConfigStream == null) {
                plugin.getLogger().warning("Default config.yml is missing from the plugin JAR.");
                return;
            }

            FileConfiguration defaultConfig = YamlConfiguration.loadConfiguration(new InputStreamReader(defaultConfigStream, StandardCharsets.UTF_8));
            if (mergeMissingValues(defaultConfig, targetConfig, "")) {
                targetConfig.save(new File(plugin.getDataFolder(), "config.yml"));
                plugin.getLogger().info("Backfilled missing config.yml keys from bundled defaults.");
            }
        } catch (Exception exception) {
            plugin.getLogger().warning("Failed to sync config.yml defaults: " + exception.getMessage());
        }
    }

    private boolean mergeMissingValues(FileConfiguration source, FileConfiguration target, String path) {
        boolean changed = false;
        ConfigurationSection sourceSection = path.isEmpty() ? source : source.getConfigurationSection(path);
        if (sourceSection == null) {
            return false;
        }

        Set<String> keys = sourceSection.getKeys(false);
        for (String key : keys) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (source.isConfigurationSection(childPath)) {
                if (!target.isConfigurationSection(childPath) && !target.contains(childPath)) {
                    target.createSection(childPath);
                    changed = true;
                }
                changed |= mergeMissingValues(source, target, childPath);
                continue;
            }

            if (!target.contains(childPath)) {
                target.set(childPath, source.get(childPath));
                changed = true;
            }
        }
        return changed;
    }
}