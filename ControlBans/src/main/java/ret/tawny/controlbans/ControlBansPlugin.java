package ret.tawny.controlbans;

import org.bstats.bukkit.Metrics;
import org.bstats.charts.DrilldownPie;
import org.bstats.charts.SimplePie;
import org.bukkit.plugin.java.JavaPlugin;
import ret.tawny.controlbans.commands.*;
import ret.tawny.controlbans.api.ControlBansAPI;
import ret.tawny.controlbans.commands.gui.AltsGuiManager;
import ret.tawny.controlbans.commands.gui.AppealsGuiManager;
import ret.tawny.controlbans.commands.gui.HistoryGuiManager;
import ret.tawny.controlbans.commands.gui.MainMenuGuiManager;
import ret.tawny.controlbans.commands.gui.MyReportsGuiManager;
import ret.tawny.controlbans.commands.gui.OnlinePlayersGuiManager;
import ret.tawny.controlbans.commands.gui.PunishGuiManager;
import ret.tawny.controlbans.commands.gui.ReportGuiManager;
import ret.tawny.controlbans.commands.gui.SettingsGuiManager;
import ret.tawny.controlbans.commands.gui.StaffHistoryGuiManager;
import ret.tawny.controlbans.commands.gui.StaffReportsGuiManager;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.config.ConfigUpdater;
import ret.tawny.controlbans.listeners.*;
import ret.tawny.controlbans.config.LocaleValidator;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.services.*;
import ret.tawny.controlbans.storage.DatabaseManager;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.ui.DialogTheme;
import ret.tawny.controlbans.ui.PunishUiManager;
import ret.tawny.controlbans.util.SchedulerAdapter;
import ret.tawny.controlbans.util.ServerVersion;
import ret.tawny.controlbans.util.UpdateChecker;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;

public class ControlBansPlugin extends JavaPlugin {

    private static ControlBansPlugin instance;

    private ConfigManager configManager;
    private LocaleManager localeManager;
    private StorageInterface storage;
    private PunishmentService punishmentService;
    private AltService altService;
    private volatile IntegrationService integrationService;
    private ImportService importService;
    private SchedulerAdapter schedulerAdapter;
    private ProxyService proxyService;
    private HistoryGuiManager historyGuiManager;
    private AltsGuiManager altsGuiManager;
    private SettingsGuiManager settingsGuiManager;
    private PunishGuiManager punishGuiManager;
    private ReportGuiManager reportGuiManager;
    private MyReportsGuiManager myReportsGuiManager;
    private MainMenuGuiManager mainMenuGuiManager;
    private OnlinePlayersGuiManager onlinePlayersGuiManager;
    private StaffHistoryGuiManager staffHistoryGuiManager;
    private StaffReportsGuiManager staffReportsGuiManager;
    private AppealsGuiManager appealsGuiManager;
    private SkinBanService skinBanService;
    private AppealService appealService;
    private CacheService cacheService;
    private volatile VoiceChatService voiceChatService;
    private OffenceRegistry offenceRegistry;
    private RankService rankService;
    private OffenceAccessService offenceAccessService;
    private EscalationService escalationService;
    private PunishUiManager punishUiManager;
    private ChatInputListener chatInputListener;
    private FreezeManager freezeManager;
    private DialogTheme dialogTheme;
    private ret.tawny.controlbans.ui.MenuManager menuManager;
    private ChatManager chatManager;
    private DataExportService dataExportService;
    private ReportService reportService;
    private NoteService noteService;
    private ScheduledService scheduledService;
    private UpdateChecker updateChecker;
    private OnlinePlayerRegistry onlinePlayerRegistry;

    private PlayerChatListener playerChatListener;

    /**
     * Set as soon as {@link #onDisable()} runs. Listeners use it to tell a
     * real disconnect from a server shutdown — Paper disables the plugins
     * before it disconnects the players, so the "plugin disabled" check alone
     * cannot be relied on.
     */
    private volatile boolean shuttingDown;

    /** Prevents overlapping runtime reloads and invalidates late callbacks. */
    private final AtomicBoolean reloadInFlight = new AtomicBoolean(false);
    private final AtomicLong reloadGeneration = new AtomicLong();

    /** Switches for the locale file sync, handed over by the config updater. */
    private volatile boolean localeResyncRequested;
    private volatile boolean localeAutoUpdateRequested = true;

    @Override
    public void onEnable() {
        instance = this;

        // ControlBans 6.6 needs Paper 1.21.6 or newer. Refuse to load on
        // anything older instead of failing at runtime on a newer API call.
        if (!ServerVersion.get().atLeast(1, 21, 6)) {
            getLogger().severe("ControlBans 6.6 requires Paper 1.21.6 or newer (running "
                    + ServerVersion.get().getDisplay() + "). Disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        saveDefaultConfig();

        ConfigUpdater.update(this);

        try {
            initializePlugin();
            getLogger().info("ControlBans has been enabled successfully!");

            this.updateChecker = new UpdateChecker(this);
            if (getConfig().getBoolean("update-checker", true)) {
                schedulerAdapter.runTaskLaterAsync(updateChecker::check, 30L * 20L);
            } else {
                getLogger().info("Update checker disabled (update-checker: false).");
            }
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg != null && msg.contains("ControlBans could not connect to the database")) {
                getLogger().log(Level.SEVERE, "Plugin disabled due to database connection failure. Fix the issues shown above and restart the server.");
            } else {
                getLogger().log(Level.SEVERE, "A critical error occurred during plugin initialization.", e);
            }
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private void initializePlugin() {
        initializeCore();
        LocaleValidator.validate(localeManager, configManager.getLanguage());
        initializeMetrics();
        registerCommands();
        registerListeners();
        initializeOptionalServices();

        // The list of vanilla textures that can be used as an inline sprite.
        // Loading it here means a broken sprite path is reported in the log
        // right away instead of the first time somebody opens the menu.
        ret.tawny.controlbans.util.VanillaSprites.load();

        if (scheduledService != null) {
            scheduledService.loadScheduledPunishments();
            scheduledService.startChecker();
        }
    }

    @Override
    public void onDisable() {
        // Set first: every listener has to be able to tell a shutdown from a
        // real player disconnect, and Paper disables the plugins *before* it
        // disconnects the players.
        shuttingDown = true;
        reloadGeneration.incrementAndGet();
        reloadInFlight.set(false);
        ControlBansAPI.clearProvider();
        getLogger().info("Disabling ControlBans...");
        try {
            getServer().getMessenger().unregisterOutgoingPluginChannel(this);
            getServer().getMessenger().unregisterIncomingPluginChannel(this);

            if (voiceChatService != null) {
                try {
                    voiceChatService.shutdown();
                } catch (Throwable ignored) {}
                voiceChatService = null;
            }
            try {
                ret.tawny.controlbans.services.DiscordSRVIntegration.unregister(this);
            } catch (Throwable ignored) {}

            flushStateDuringShutdown("skin bans", skinBanService);
            flushStateDuringShutdown("frozen players", freezeManager);
            flushStateDuringShutdown("chat state", chatManager);

            if (freezeManager != null) {
                try {
                    freezeManager.clearAll();
                } catch (Throwable ignored) {}
            }
            if (chatInputListener != null) {
                try {
                    chatInputListener.clearAll();
                } catch (Throwable ignored) {}
            }
            if (dataExportService != null) {
                try {
                    dataExportService.shutdown();
                } catch (Throwable ignored) {}
            }
            try {
                ret.tawny.controlbans.services.PlayerResolver.shutdown();
            } catch (Throwable ignored) {}
            if (onlinePlayerRegistry != null) {
                onlinePlayerRegistry.clear();
            }

            if (integrationService != null)
                integrationService.shutdown();

            if (storage != null)
                storage.shutdown();

            getLogger().info("ControlBans has been disabled.");
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "Error during plugin shutdown", e);
        }
        instance = null;
    }

    private void flushStateDuringShutdown(String description, Object service) {
        if (service == null) return;
        try {
            CompletableFuture<Void> pending = switch (service) {
                case SkinBanService skin -> skin.flush();
                case FreezeManager freeze -> freeze.flush();
                case ChatManager chat -> chat.flush();
                default -> null;
            };
            if (pending != null) {
                pending.get(5L, TimeUnit.SECONDS);
            }
        } catch (Exception exception) {
            getLogger().log(Level.WARNING, "Failed to flush " + description + " during shutdown", exception);
        }
    }

    private void initializeCore() {
        configManager = new ConfigManager(this);
        configManager.loadConfig();

        localeManager = new LocaleManager(this);

        schedulerAdapter = new SchedulerAdapter(this);
        onlinePlayerRegistry = new OnlinePlayerRegistry();
        onlinePlayerRegistry.initializeExistingPlayers(this);
        proxyService = new ProxyService(this, schedulerAdapter);

        initializeStorage();

        cacheService = new CacheService(configManager);

        punishmentService = new PunishmentService(this, storage, cacheService);
        // The offence taxonomy has to be loaded before the escalation service:
        // the legacy presets are merged into the offence catalogue.
        offenceRegistry = new OffenceRegistry(this);
        offenceRegistry.reload();
        rankService = new RankService(this);
        offenceAccessService = new OffenceAccessService(this);
        escalationService = new EscalationService(this);
        altService = new AltService(this, storage, cacheService);
        appealService = new AppealService(storage, configManager);
        reportService = new ReportService(this);
        noteService = new NoteService(this);

        historyGuiManager = new HistoryGuiManager(this);
        altsGuiManager = new AltsGuiManager(this);
        dialogTheme = new DialogTheme(this);
        menuManager = new ret.tawny.controlbans.ui.MenuManager(this);
        menuManager.reload();
        punishGuiManager = new PunishGuiManager(this);
        punishUiManager = new PunishUiManager(this, punishGuiManager);
        reportGuiManager = new ReportGuiManager(this);
        myReportsGuiManager = new MyReportsGuiManager(this);
        mainMenuGuiManager = new MainMenuGuiManager(this);
        onlinePlayersGuiManager = new OnlinePlayersGuiManager(this);
        staffHistoryGuiManager = new StaffHistoryGuiManager(this);
        staffReportsGuiManager = new StaffReportsGuiManager(this);
        appealsGuiManager = new AppealsGuiManager(this);
        skinBanService = new SkinBanService(this);

        // Public API provider: immutable snapshots over the internal services.
        ControlBansAPI.setProvider(new ApiProvider(this));

        chatInputListener = new ChatInputListener(this);
        settingsGuiManager = new SettingsGuiManager(this, chatInputListener);

        freezeManager = new FreezeManager(this);
        chatManager = new ChatManager(this);
        scheduledService = new ScheduledService(this);
    }

    private void initializeStorage() {
        String dbType = configManager.getDatabaseType();
        storage = new DatabaseManager(this, configManager);
        storage.initialize();
        getLogger().info("Storage initialized using " + dbType + ".");
    }

    private void initializeMetrics() {
        int pluginId = 27613;
        Metrics metrics = new Metrics(this, pluginId);

        metrics.addCustomChart(new SimplePie("database_type", () -> configManager.getDatabaseType()));
        metrics.addCustomChart(new SimplePie("language", () -> configManager.getLanguage()));
        metrics.addCustomChart(new DrilldownPie("enabled_integrations", () -> {
            Map<String, Map<String, Integer>> map = new HashMap<>();
            Map<String, Integer> integrations = new HashMap<>();
            if (configManager.isDiscordEnabled())
                integrations.put("DiscordSRV", 1);
            if (integrations.isEmpty())
                integrations.put("None", 1);
            map.put("Integrations", integrations);
            return map;
        }));
        metrics.addCustomChart(new SimplePie("alt_punishment_enabled",
                () -> configManager.isAltPunishEnabled() ? "Enabled" : "Disabled"));
        getLogger().info("bStats metrics initialized.");
    }

    private void registerCommands() {
        new BanCommand(this).register();
        new TempBanCommand(this).register();
        new UnbanCommand(this).register();
        new MuteCommand(this).register();
        new TempMuteCommand(this).register();
        new UnmuteCommand(this).register();
        new ShadowMuteCommand(this).register();
        new WarnCommand(this).register();
        new KickCommand(this).register();
        new IpBanCommand(this).register();
        new IpMuteCommand(this).register();
        new UnIpBanCommand(this).register();
        new UnIpMuteCommand(this).register();
        new HistoryCommand(this, historyGuiManager).register();
        new CheckCommand(this).register();
        new AltsCommand(this, altsGuiManager).register();
        new AppealCommand(this).register();
        new ControlBansCommand(this).register();
        new VoiceMuteCommand(this).register();
        new TempVoiceMuteCommand(this).register();
        new VoiceUnmuteCommand(this).register();
        new FreezeCommand(this).register();
        new ChatCommand(this).register();
        new PunishCommand(this).register();
        new ReportCommand(this).register();
        new ReportsCommand(this).register();
        new BanlistCommand(this).register();
        new MutelistCommand(this).register();
        new BlameCommand(this).register();
        new NoteCommand(this).register();
        new StaffCommand(this).register();
        new ScheduledPunishmentCommand(this).register();
        new BulkPunishmentCommand(this).register();
        new AppealsCommand(this).register();
        new BanSkinCommand(this).register();
        new UnbanSkinCommand(this).register();
        getLogger().info("Commands registered");
    }

    private void registerListeners() {
        playerChatListener = new PlayerChatListener(this);

        getServer().getPluginManager().registerEvents(new PlayerJoinListener(this), this);
        new ProxyMessengerListener(this);
        getServer().getPluginManager().registerEvents(playerChatListener, this);
        getServer().getPluginManager()
                .registerEvents(new GuiListener(historyGuiManager, altsGuiManager, settingsGuiManager, punishGuiManager, reportGuiManager, myReportsGuiManager, mainMenuGuiManager, onlinePlayersGuiManager, staffHistoryGuiManager, staffReportsGuiManager, appealsGuiManager, this), this);
        getServer().getPluginManager().registerEvents(new SkinBanListener(this, skinBanService), this);
        getServer().getPluginManager().registerEvents(new FreezeListener(this, freezeManager), this);
        getServer().getPluginManager().registerEvents(chatInputListener, this);
        getServer().getPluginManager().registerEvents(chatManager, this);
        getLogger().info("Listeners registered");
    }

    private void initializeOptionalServices() {
        try {
            integrationService = new IntegrationService(this, configManager);
            integrationService.initialize();
            getLogger().info("Integration service initialized");
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "Failed to initialize integration service", e);
        }

        importService = new ImportService(this, storage, localeManager);
        dataExportService = new DataExportService(this, punishmentService);
        getLogger().info("Import/Export service initialized");

        if (configManager.isVoiceChatIntegrationEnabled()) {
            if (getServer().getPluginManager().isPluginEnabled("voicechat")) {
                try {
                    Class.forName("de.maxhenkel.voicechat.api.VoicechatPlugin");
                    VoiceChatService service = new VoiceChatService(this);
                    if (service.initialize()) {
                        voiceChatService = service;
                        getLogger().info("Voice Chat integration initialized.");
                    }
                } catch (ClassNotFoundException e) {
                    getLogger().warning("Voice Chat plugin found but API classes missing. Integration disabled.");
                } catch (Throwable t) {
                    getLogger().log(Level.WARNING, "Failed to initialize Voice Chat integration", t);
                }
            } else {
                getLogger().warning("Voice Chat integration is enabled in config, but 'voicechat' plugin is not found!");
            }
        }

        if (getServer().getPluginManager().isPluginEnabled("DiscordSRV")) {
            try {
                ret.tawny.controlbans.services.DiscordSRVIntegration.register(this);
                getLogger().info("DiscordSRV hook registered for preventing muted players from sending messages.");
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "Failed to register DiscordSRV hook", t);
            }
        }
    }

    /**
     * Result of an asynchronous runtime reload. Warnings identify optional
     * integrations that could not be reconciled; core file-backed state was
     * published successfully when this result is returned.
     */
    public record ReloadResult(List<String> warnings) {
        public ReloadResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    /**
     * Reloads all file-backed configuration and runtime services without
     * running filesystem or SQL work on a command, region, or global tick
     * thread.
     */
    public CompletableFuture<ReloadResult> reload() {
        return runReload(configManager::reloadAsync, "Reloading ControlBans configuration");
    }

    /**
     * Applies one owner setting and then reloads the dependent runtime state.
     * Only the immutable path/value cross into the asynchronous writer.
     */
    public CompletableFuture<ReloadResult> updateConfigValue(String path, Object value) {
        return runReload(() -> configManager.updateValueAndReloadAsync(path, value),
                "Updating ControlBans setting " + path);
    }

    private CompletableFuture<ReloadResult> runReload(Supplier<CompletableFuture<Void>> preparationSupplier,
                                                       String description) {
        if (!reloadInFlight.compareAndSet(false, true)) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("A ControlBans reload is already in progress"));
        }

        final long token = reloadGeneration.incrementAndGet();
        getLogger().info(description + "...");

        CompletableFuture<Void> configPreparation;
        try {
            // Do not start configuration I/O until this reload owns the
            // interlock. A rejected overlapping reload must have no side effects.
            configPreparation = preparationSupplier.get();
        } catch (Throwable throwable) {
            if (token == reloadGeneration.get()) {
                reloadInFlight.set(false);
            }
            return CompletableFuture.failedFuture(throwable);
        }

        CompletableFuture<ReloadResult> reload = configPreparation
                .thenCompose(ignored -> reloadFileBackedComponentsAsync(token))
                .thenCompose(ignored -> reloadScheduledPunishmentsAsync())
                .thenCompose(ignored -> schedulerAdapter.callSync(
                        () -> reconcileRuntimeServices(token)))
                .thenApply(warnings -> new ReloadResult(warnings))
                .whenComplete((result, error) -> {
                    if (token == reloadGeneration.get()) {
                        reloadInFlight.set(false);
                    }
                    if (error != null) {
                        getLogger().log(Level.WARNING, "ControlBans runtime reload failed", error);
                    } else {
                        getLogger().info("ControlBans configuration reloaded successfully. "
                                + "Database backend changes still require a full server restart.");
                    }
                });
        return reload;
    }

    /**
     * Reloads every file-backed component on the asynchronous scheduler. The
     * escalation catalogue is refreshed after offences.yml so both views come
     * from the same reload generation.
     */
    private CompletableFuture<Void> reloadFileBackedComponentsAsync(long token) {
        CompletableFuture<Boolean> locale = schedulerAdapter.supplyAsync(
                () -> localeManager != null && localeManager.reload());
        CompletableFuture<Boolean> offences = schedulerAdapter.supplyAsync(
                () -> offenceRegistry != null && offenceRegistry.reload());
        CompletableFuture<Boolean> menu = schedulerAdapter.supplyAsync(
                () -> menuManager != null && menuManager.reload());
        CompletableFuture<Boolean> theme = schedulerAdapter.supplyAsync(() -> {
            if (dialogTheme != null) {
                dialogTheme.reload();
            }
            return true;
        });
        CompletableFuture<Boolean> chatState = schedulerAdapter.supplyAsync(() -> {
            if (chatManager != null) {
                chatManager.reloadState();
            }
            return true;
        });
        CompletableFuture<Boolean> escalation = offences.thenCompose(loaded ->
                schedulerAdapter.supplyAsync(() -> escalationService != null
                        && escalationService.invalidateCache()));

        return CompletableFuture.allOf(locale, offences, menu, theme, chatState, escalation)
                .thenApply(ignored -> {
                    if (token != reloadGeneration.get() || shuttingDown) {
                        throw new IllegalStateException("The reload was superseded before publication");
                    }
                    if (!locale.join() || !offences.join() || !menu.join() || !escalation.join()) {
                        throw new IllegalStateException(
                                "One or more configuration files could not be loaded; the previous state was kept where possible");
                    }
                    return null;
                });
    }

    private CompletableFuture<Void> reloadScheduledPunishmentsAsync() {
        if (scheduledService == null) {
            return CompletableFuture.completedFuture(null);
        }
        return scheduledService.loadScheduledPunishments().thenApply(ignored -> null);
    }

    /**
     * Reconciles short-lived runtime state on the global region. This phase
     * performs no filesystem or SQL work.
     */
    private List<String> reconcileRuntimeServices(long token) {
        if (token != reloadGeneration.get() || shuttingDown) {
            throw new IllegalStateException("The reload was superseded before publication");
        }

        List<String> warnings = new ArrayList<>();
        if (cacheService != null) {
            cacheService.invalidateAll();
        }
        if (playerChatListener != null) {
            playerChatListener.clearAllMuteStates();
        }
        if (proxyService != null) {
            // Reloading configuration must not discard queued enforcement or
            // invalidation messages for players on other backends.
            proxyService.flushQueuedMessages();
        }

        if (integrationService == null) {
            try {
                integrationService = new IntegrationService(this, configManager);
                integrationService.initialize();
                getLogger().info("Integration service initialized during reload");
            } catch (Exception exception) {
                getLogger().log(Level.WARNING, "Failed to initialize integration service during reload", exception);
                warnings.add("The integration service could not be initialized");
            }
        } else {
            integrationService.reload();
        }

        if (configManager.isVoiceChatIntegrationEnabled()) {
            if (voiceChatService == null) {
                if (getServer().getPluginManager().isPluginEnabled("voicechat")) {
                    try {
                        Class.forName("de.maxhenkel.voicechat.api.VoicechatPlugin");
                        VoiceChatService service = new VoiceChatService(this);
                        if (service.initialize()) {
                            voiceChatService = service;
                            getLogger().info("Voice Chat integration initialized during reload.");
                        } else {
                            warnings.add("The Voice Chat service is unavailable");
                        }
                    } catch (ClassNotFoundException e) {
                        getLogger().warning("Voice Chat API classes missing.");
                        warnings.add("The Voice Chat API classes are missing");
                    } catch (Throwable throwable) {
                        getLogger().log(Level.WARNING, "Failed to initialize Voice Chat integration during reload", throwable);
                        warnings.add("The Voice Chat integration could not be initialized");
                    }
                } else {
                    getLogger().warning("Voice Chat integration is enabled in config, but 'voicechat' plugin is not found!");
                    warnings.add("The Voice Chat plugin is not installed");
                }
            } else if (onlinePlayerRegistry != null) {
                for (UUID playerId : onlinePlayerRegistry.uuids()) {
                    voiceChatService.invalidate(playerId);
                }
            }
        } else if (voiceChatService != null) {
            try {
                voiceChatService.shutdown();
            } catch (Exception ignored) {
            }
            voiceChatService = null;
            getLogger().info("Voice Chat integration unloaded via reload.");
        }

        return warnings;
    }

    public static ControlBansPlugin getInstance() {
        return instance;
    }

    /** True while the plugin is being disabled (the server is going down). */
    public boolean isShuttingDown() {
        return shuttingDown;
    }

    /** True when the owner asked for a one-shot locale re-sync. */
    public boolean isLocaleResyncRequested() {
        return localeResyncRequested;
    }

    public void setLocaleResyncRequested(boolean localeResyncRequested) {
        this.localeResyncRequested = localeResyncRequested;
    }

    /** True when the owner wants the locale file to be kept up to date. */
    public boolean isLocaleAutoUpdateRequested() {
        return localeAutoUpdateRequested;
    }

    public void setLocaleAutoUpdateRequested(boolean localeAutoUpdateRequested) {
        this.localeAutoUpdateRequested = localeAutoUpdateRequested;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public LocaleManager getLocaleManager() {
        return localeManager;
    }

    public StorageInterface getStorage() {
        return storage;
    }

    public DatabaseManager getDatabaseManager() {
        return (DatabaseManager) storage;
    }

    public PunishmentService getPunishmentService() {
        return punishmentService;
    }

    public NotificationService getNotificationService() {
        return punishmentService.getNotificationService();
    }

    public AltService getAltService() {
        return altService;
    }

    public IntegrationService getIntegrationService() {
        return integrationService;
    }

    public ImportService getImportService() {
        return importService;
    }

    public SchedulerAdapter getSchedulerAdapter() {
        return schedulerAdapter;
    }

    public ProxyService getProxyService() {
        return proxyService;
    }

    public AppealService getAppealService() {
        return appealService;
    }

    public CacheService getCacheService() {
        return cacheService;
    }

    public VoiceChatService getVoiceChatService() {
        return voiceChatService;
    }

    public EscalationService getEscalationService() {
        return escalationService;
    }

    /** The offence taxonomy loaded from {@code plugins/ControlBans/offences.yml}. */
    public OffenceRegistry getOffenceRegistry() {
        return offenceRegistry;
    }

    /** The staff rank limits (how long a staff member may punish for). */
    public RankService getRankService() {
        return rankService;
    }

    /**
     * What a staff member may do with an offence tier (action permissions and
     * rank limits).
     */
    public OffenceAccessService getOffenceAccessService() {
        return offenceAccessService;
    }

    public PunishUiManager getPunishUiManager() {
        return punishUiManager;
    }

    public SettingsGuiManager getSettingsGuiManager() {
        return settingsGuiManager;
    }

    public PunishGuiManager getPunishGuiManager() {
        return punishGuiManager;
    }

    public ReportGuiManager getReportGuiManager() {
        return reportGuiManager;
    }

    public MyReportsGuiManager getMyReportsGuiManager() {
        return myReportsGuiManager;
    }

    public ChatInputListener getChatInputListener() {
        return chatInputListener;
    }

    public FreezeManager getFreezeManager() {
        return freezeManager;
    }

    public DialogTheme getDialogTheme() {
        return dialogTheme;
    }

    public ret.tawny.controlbans.ui.MenuManager getMenuManager() {
        return menuManager;
    }

    public ChatManager getChatManager() {
        return chatManager;
    }

    public DataExportService getDataExportService() {
        return dataExportService;
    }

    public PlayerChatListener getPlayerChatListener() {
        return playerChatListener;
    }

    public ReportService getReportService() {
        return reportService;
    }

    public ScheduledService getScheduledService() {
        return scheduledService;
    }

    public NoteService getNoteService() {
        return noteService;
    }

    public UpdateChecker getUpdateChecker() {
        return updateChecker;
    }

    public MainMenuGuiManager getMainMenuGuiManager() {
        return mainMenuGuiManager;
    }

    public OnlinePlayersGuiManager getOnlinePlayersGuiManager() {
        return onlinePlayersGuiManager;
    }

    public StaffHistoryGuiManager getStaffHistoryGuiManager() {
        return staffHistoryGuiManager;
    }

    public StaffReportsGuiManager getStaffReportsGuiManager() {
        return staffReportsGuiManager;
    }

    public AppealsGuiManager getAppealsGuiManager() {
        return appealsGuiManager;
    }

    public SkinBanService getSkinBanService() {
        return skinBanService;
    }

    /** Owner-region-maintained names of currently connected players. */
    public OnlinePlayerRegistry getOnlinePlayerRegistry() {
        return onlinePlayerRegistry;
    }
}