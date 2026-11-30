package ret.tawny.controlbans.services;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.locale.LocaleManager;
import ret.tawny.controlbans.model.Punishment;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.IdUtil;
import ret.tawny.controlbans.util.IpUtil;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.stream.Stream;

public class ImportService {

    private static final int MAX_CONCURRENT_IMPORTS = 50;
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private static final List<String> IMPORT_MESSAGE_KEYS = List.of(
            "import.essentials-not-installed",
            "import.essentials-userdata-not-found",
            "import.essentials-starting",
            "import.essentials-success",
            "import.import-failed",
            "import.litebans-connecting",
            "import.litebans-connection-failed",
            "import.litebans-connection-success",
            "import.litebans-import-complete",
            "import.litebans-import-error",
            "import.advancedban-connecting",
            "import.advancedban-connection-failed",
            "import.advancedban-connection-success",
            "import.advancedban-import-complete",
            "import.advancedban-import-error",
            "import.import-table-failed"
    );

    private final ControlBansPlugin plugin;
    private final StorageInterface storage;
    private final LocaleManager locale;
    private final SchedulerAdapter scheduler;

    public ImportService(ControlBansPlugin plugin, StorageInterface storage, LocaleManager locale) {
        this.plugin = plugin;
        this.storage = storage;
        this.locale = locale;
        this.scheduler = plugin.getSchedulerAdapter();
    }

    /**
     * Immutable recipient state. Player feedback is resolved by UUID in the
     * player's entity region; console/RCON feedback uses the global region.
     */
    record FeedbackTarget(UUID playerUuid, CommandSender globalSender) {
        static FeedbackTarget capture(CommandSender sender) {
            if (sender instanceof Player player) {
                return new FeedbackTarget(player.getUniqueId(), null);
            }
            return new FeedbackTarget(null, sender);
        }
    }

    /** Immutable locale templates captured on the global region. */
    record ImportMessages(Map<String, String> templates) {
        ImportMessages {
            templates = templates == null ? Map.of() : Map.copyOf(templates);
        }

        Component render(String key, TagResolver... resolvers) {
            String template = templates.get(key);
            if (template == null) {
                template = "<red>Missing translation key: " + key;
            }
            return MINI_MESSAGE.deserialize(template, resolvers);
        }
    }

    /** Immutable Essentials/plugin state captured on the global region. */
    record EssentialsSnapshot(boolean installed, Path userdataFolder, ImportMessages messages) {
    }

    /** Immutable source-database settings captured on the global region. */
    record DatabaseSettings(
            String type,
            String host,
            int port,
            String database,
            String username,
            String password,
            String file
    ) {
    }

    record DatabaseSnapshot(DatabaseSettings settings, ImportMessages messages) {
    }

    public void importFromEssentials(CommandSender sender) {
        FeedbackTarget feedback = FeedbackTarget.capture(sender);
        captureEssentialsSnapshot().whenComplete((snapshot, error) -> {
            if (error != null) {
                tell(feedback, Component.text("Import failed: " + error.getMessage()));
                return;
            }
            CompletableFuture.runAsync(() -> runEssentialsImport(feedback, snapshot));
        });
    }

    public void importFromLiteBans(CommandSender sender) {
        FeedbackTarget feedback = FeedbackTarget.capture(sender);
        captureDatabaseSnapshot("import.sources.litebans", "mysql", "litebans.db")
                .whenComplete((snapshot, error) -> {
                    if (error != null) {
                        tell(feedback, Component.text("Import failed: " + error.getMessage()));
                        return;
                    }
                    CompletableFuture.runAsync(() -> runLiteBansImport(feedback, snapshot));
                });
    }

    public void importFromAdvancedBan(CommandSender sender) {
        FeedbackTarget feedback = FeedbackTarget.capture(sender);
        captureDatabaseSnapshot("import.sources.advancedban", "mysql", "advancedban.db")
                .whenComplete((snapshot, error) -> {
                    if (error != null) {
                        tell(feedback, Component.text("Import failed: " + error.getMessage()));
                        return;
                    }
                    CompletableFuture.runAsync(() -> runAdvancedBanImport(feedback, snapshot));
                });
    }

    private CompletableFuture<EssentialsSnapshot> captureEssentialsSnapshot() {
        return scheduler.callSync(() -> {
            Plugin essentials = Bukkit.getPluginManager().getPlugin("Essentials");
            Path userdata = essentials == null
                    ? null
                    : essentials.getDataFolder().toPath().resolve("userdata");
            return new EssentialsSnapshot(essentials != null, userdata, captureMessages());
        });
    }

    CompletableFuture<DatabaseSnapshot> captureDatabaseSnapshot(
            String configPath, String defaultType, String defaultFile) {
        ConfigManager configManager = plugin.getConfigManager();
        org.bukkit.configuration.file.FileConfiguration cfg = configManager != null ? null : plugin.getConfig();
        String type = configManager != null ? configManager.getString(configPath + ".type", defaultType)
                : (cfg != null ? cfg.getString(configPath + ".type", defaultType) : defaultType);
        String host = configManager != null ? configManager.getString(configPath + ".host")
                : (cfg != null ? cfg.getString(configPath + ".host") : null);
        int port = configManager != null ? configManager.getInt(configPath + ".port")
                : (cfg != null ? cfg.getInt(configPath + ".port") : 0);
        String database = configManager != null ? configManager.getString(configPath + ".database")
                : (cfg != null ? cfg.getString(configPath + ".database") : null);
        String username = configManager != null ? configManager.getString(configPath + ".username")
                : (cfg != null ? cfg.getString(configPath + ".username") : null);
        String password = configManager != null ? configManager.getString(configPath + ".password")
                : (cfg != null ? cfg.getString(configPath + ".password") : null);
        String file = configManager != null
                ? configManager.getString(configPath + ".file",
                        configManager.getString(configPath + ".sqlite-file",
                                configManager.getString(configPath + ".database", defaultFile)))
                : (cfg != null
                        ? cfg.getString(configPath + ".file",
                                cfg.getString(configPath + ".sqlite-file",
                                        cfg.getString(configPath + ".database", defaultFile)))
                        : defaultFile);
        return CompletableFuture.completedFuture(new DatabaseSnapshot(
                new DatabaseSettings(type, host, port, database, username, password, file),
                captureMessages()));
    }

    /** Captures locale templates while the locale configuration is stable. */
    private ImportMessages captureMessages() {
        Map<String, String> templates = new LinkedHashMap<>();
        for (String key : IMPORT_MESSAGE_KEYS) {
            templates.put(key, locale.getRawMessage(key));
        }
        return new ImportMessages(templates);
    }

    private void runEssentialsImport(FeedbackTarget feedback, EssentialsSnapshot snapshot) {
        ImportMessages messages = snapshot.messages();
        if (!snapshot.installed()) {
            tell(feedback, messages.render("import.essentials-not-installed"));
            return;
        }

        Path userdataFolder = snapshot.userdataFolder();
        if (userdataFolder == null || !Files.isDirectory(userdataFolder)) {
            tell(feedback, messages.render("import.essentials-userdata-not-found"));
            return;
        }

        tell(feedback, messages.render("import.essentials-starting"));

        AtomicInteger count = new AtomicInteger(0);
        Semaphore semaphore = new Semaphore(MAX_CONCURRENT_IMPORTS);
        List<CompletableFuture<Boolean>> importTasks = new ArrayList<>();

        try (Stream<Path> paths = Files.walk(userdataFolder)) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".yml"))
                    .forEach(path -> {
                        try {
                            semaphore.acquire();
                            CompletableFuture<Boolean> task = processEssentialsFile(path.toFile()).whenComplete((value, error) -> {
                                semaphore.release();
                                if (error == null && Boolean.TRUE.equals(value)) {
                                    count.incrementAndGet();
                                }
                            });
                            importTasks.add(task);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                    });

            CompletableFuture.allOf(importTasks.toArray(new CompletableFuture[0])).join();
            tell(feedback, messages.render("import.essentials-success",
                    Placeholder.unparsed("count", String.valueOf(count.get()))));
        } catch (Exception exception) {
            tell(feedback, messages.render("import.import-failed",
                    Placeholder.unparsed("error", String.valueOf(exception.getMessage()))));
            plugin.getLogger().log(Level.SEVERE, "Error reading Essentials directory", exception);
        }
    }

    private CompletableFuture<Boolean> processEssentialsFile(File userFile) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                org.bukkit.configuration.file.YamlConfiguration userData =
                        org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(userFile);
                if (userData.getBoolean("muted", false)) {
                    long timeout = userData.getLong("mute-timeout", 0);
                    long created = userData.getLong("timestamps.mute", System.currentTimeMillis());
                    String reason = userData.getString("mute-reason", "Imported from Essentials");
                    String filename = userFile.getName().replace(".yml", "");

                    UUID uuid;
                    try {
                        uuid = UUID.fromString(filename);
                    } catch (IllegalArgumentException exception) {
                        return false;
                    }

                    Punishment.Builder builder = Punishment.builder()
                            .punishmentId(IdUtil.generatePunishmentId())
                            .targetUuid(uuid)
                            .reason(reason)
                            .staffName("Imported")
                            .createdTime(created)
                            .active(true);

                    if (timeout > 0 && timeout <= System.currentTimeMillis()) {
                        // Essentials keeps expired mute metadata in the user
                        // file. Importing it as permanent would resurrect and
                        // worsen a punishment that had already ended.
                        return false;
                    }
                    if (timeout > 0) {
                        builder.type(PunishmentType.TEMPMUTE).expiryTime(timeout);
                    } else {
                        builder.type(PunishmentType.MUTE).expiryTime(-1);
                    }

                    storage.importPunishment(builder.build()).join();
                    return true;
                }
            } catch (Exception ignored) {
            }
            return false;
        });
    }

    private void runLiteBansImport(FeedbackTarget feedback, DatabaseSnapshot snapshot) {
        ImportMessages messages = snapshot.messages();
        tell(feedback, messages.render("import.litebans-connecting"));

        HikariConfig sourceConfig = new HikariConfig();
        try {
            configureDataSource(sourceConfig, snapshot.settings());
        } catch (Exception exception) {
            tell(feedback, messages.render("import.litebans-connection-failed"));
            return;
        }

        sourceConfig.setPoolName("ControlBans-LiteBans-Importer");
        sourceConfig.setMaximumPoolSize(1);

        try (HikariDataSource sourceDataSource = new HikariDataSource(sourceConfig);
             Connection sourceConn = sourceDataSource.getConnection()) {
            tell(feedback, messages.render("import.litebans-connection-success"));

            int total = 0;
            total += importTable(sourceConn, "bans", feedback, messages);
            total += importTable(sourceConn, "mutes", feedback, messages);
            total += importTable(sourceConn, "warnings", feedback, messages);
            total += importTable(sourceConn, "kicks", feedback, messages);

            tell(feedback, messages.render("import.litebans-import-complete",
                    Placeholder.unparsed("count", String.valueOf(total))));
        } catch (Exception exception) {
            tell(feedback, messages.render("import.litebans-import-error",
                    Placeholder.unparsed("error", String.valueOf(exception.getMessage()))));
        }
    }

    private void runAdvancedBanImport(FeedbackTarget feedback, DatabaseSnapshot snapshot) {
        ImportMessages messages = snapshot.messages();
        tell(feedback, messages.render("import.advancedban-connecting"));

        HikariConfig sourceConfig = new HikariConfig();
        try {
            configureDataSource(sourceConfig, snapshot.settings());
        } catch (Exception exception) {
            tell(feedback, messages.render("import.advancedban-connection-failed"));
            return;
        }

        sourceConfig.setPoolName("ControlBans-AdvancedBan-Importer");
        sourceConfig.setMaximumPoolSize(1);

        try (HikariDataSource sourceDataSource = new HikariDataSource(sourceConfig);
             Connection sourceConn = sourceDataSource.getConnection()) {
            tell(feedback, messages.render("import.advancedban-connection-success"));

            int total = importAdvancedBanTable(sourceConn, feedback, messages);
            tell(feedback, messages.render("import.advancedban-import-complete",
                    Placeholder.unparsed("count", String.valueOf(total))));
        } catch (Exception exception) {
            tell(feedback, messages.render("import.advancedban-import-error",
                    Placeholder.unparsed("error", String.valueOf(exception.getMessage()))));
        }
    }

    private int importAdvancedBanTable(
            Connection sourceConn, FeedbackTarget feedback, ImportMessages messages) {
        int count = 0;
        Semaphore semaphore = new Semaphore(MAX_CONCURRENT_IMPORTS);
        List<CompletableFuture<Void>> importTasks = new ArrayList<>();

        try (Statement statement = sourceConn.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT * FROM Punishments")) {
            while (resultSet.next()) {
                try {
                    String uuidString = resultSet.getString("uuid");
                    String name = resultSet.getString("name");
                    String reason = resultSet.getString("reason");
                    String operator = resultSet.getString("operator");
                    String typeString = resultSet.getString("punishmentType");
                    long start = resultSet.getLong("start");
                    long end = resultSet.getLong("end");

                    if (uuidString == null || typeString == null) {
                        continue;
                    }

                    PunishmentType type = switch (typeString.toUpperCase(Locale.ROOT)) {
                        case "BAN" -> PunishmentType.BAN;
                        case "TEMP_BAN" -> PunishmentType.TEMPBAN;
                        case "IP_BAN" -> end == -1 ? PunishmentType.IPBAN : PunishmentType.TEMPIPBAN;
                        case "MUTE" -> PunishmentType.MUTE;
                        case "TEMP_MUTE" -> PunishmentType.TEMPMUTE;
                        case "WARNING" -> PunishmentType.WARN;
                        case "KICK" -> PunishmentType.KICK;
                        default -> null;
                    };

                    if (type == null) {
                        continue;
                    }

                    boolean ipBan = type == PunishmentType.IPBAN || type == PunishmentType.TEMPIPBAN;
                    String targetIp = ipBan ? IpUtil.normalizeIpOrCidr(uuidString) : null;
                    if (ipBan && targetIp == null) {
                        throw new IllegalArgumentException("IP_BAN row has no valid IP target");
                    }
                    UUID targetUuid = ipBan
                            ? UUID.nameUUIDFromBytes(targetIp.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                            : UUID.fromString(uuidString);
                    String targetName = ipBan && (name == null || name.isBlank()) ? targetIp : name;

                    Punishment punishment = Punishment.builder()
                            .punishmentId(IdUtil.generatePunishmentId())
                            .targetUuid(targetUuid)
                            .targetName(targetName)
                            .targetIp(targetIp)
                            .reason(reason)
                            .staffName(operator)
                            .createdTime(start)
                            .expiryTime(end == -1 ? -1 : end)
                            .type(type)
                            .ipBan(ipBan)
                            .active(true)
                            .build();

                    semaphore.acquire();
                    CompletableFuture<Void> task = storage.importPunishment(punishment)
                            .whenComplete((value, error) -> semaphore.release());
                    importTasks.add(task);
                    count++;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception exception) {
                    // One malformed row must not abort the whole import.
                    plugin.getLogger().log(Level.FINE,
                            "Skipping malformed AdvancedBan row: " + exception);
                }
            }
            CompletableFuture.allOf(importTasks.toArray(new CompletableFuture[0])).join();
        } catch (Exception exception) {
            tell(feedback, messages.render("import.import-table-failed",
                    Placeholder.unparsed("table", "Punishments")));
            plugin.getLogger().log(Level.SEVERE, "Failed to import from AdvancedBan", exception);
        }
        return count;
    }

    private void configureDataSource(HikariConfig config, DatabaseSettings settings) {
        String type = settings.type() == null ? "" : settings.type();
        switch (type.toLowerCase(Locale.ROOT)) {
            case "mysql", "mariadb" -> {
                config.setDriverClassName(resolveDriver(
                        "ret.tawny.controlbans.libs.mysql.cj.jdbc.Driver",
                        "com.mysql.cj.jdbc.Driver"));
                config.setJdbcUrl(String.format(
                        "jdbc:mysql://%s:%d/%s?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                        settings.host(), settings.port(), settings.database()));
                config.setUsername(settings.username());
                config.setPassword(settings.password());
            }
            case "sqlite" -> {
                config.setDriverClassName("org.sqlite.JDBC");
                config.setJdbcUrl("jdbc:sqlite:" + settings.file());
            }
            default -> throw new IllegalArgumentException("Unsupported type: " + type);
        }
    }

    private static String resolveDriver(String shaded, String unshaded) {
        try {
            Class.forName(shaded);
            return shaded;
        } catch (ClassNotFoundException ignored) {
            return unshaded;
        }
    }

    /**
     * Delivers import feedback without retaining a live player handle. Player
     * recipients are resolved by UUID in their entity region; console and RCON
     * recipients remain global-region senders.
     */
    void tell(FeedbackTarget feedback, Component message) {
        if (feedback == null || message == null) {
            return;
        }

        try {
            if (feedback.playerUuid() != null) {
                scheduler.runTaskForPlayer(feedback.playerUuid(), player -> {
                    if (player != null && player.isOnline()) {
                        player.sendMessage(message);
                    }
                });
            } else if (feedback.globalSender() != null) {
                scheduler.runTask(() -> feedback.globalSender().sendMessage(message));
            }
        } catch (Throwable throwable) {
            plugin.getLogger().log(Level.WARNING,
                    "Could not schedule import feedback: " + throwable.getMessage());
        }
    }

    private int importTable(
            Connection sourceConn, String type, FeedbackTarget feedback, ImportMessages messages) {
        String tableName = "litebans_" + type;
        int count = 0;
        Semaphore semaphore = new Semaphore(MAX_CONCURRENT_IMPORTS);
        List<CompletableFuture<Void>> importTasks = new ArrayList<>();

        try (Statement statement = sourceConn.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT * FROM " + tableName)) {
            while (resultSet.next()) {
                try {
                    String uuid = resultSet.getString("uuid");
                    if (uuid == null) {
                        continue;
                    }

                    long untilRaw = resultSet.getLong("until");
                    if (resultSet.wasNull()) {
                        untilRaw = -1;
                    }
                    long until = untilRaw <= 0 ? -1 : untilRaw;
                    String targetIp = resultSet.getString("ip");
                    Punishment.Builder builder = Punishment.builder()
                            .punishmentId(IdUtil.generatePunishmentId())
                            .targetUuid(UUID.fromString(uuid))
                            .targetIp(targetIp)
                            .reason(resultSet.getString("reason"))
                            .staffName(resultSet.getString("banned_by_name"))
                            .createdTime(resultSet.getLong("time"))
                            .expiryTime(until)
                            .active(resultSet.getBoolean("active"));

                    Punishment punishment = switch (type) {
                        case "bans", "mutes" -> {
                            boolean ipBan = resultSet.getBoolean("ipban");
                            if (ipBan && (targetIp == null || targetIp.isBlank())) {
                                throw new IllegalArgumentException("IP punishment is missing its address");
                            }
                            if ("bans".equals(type)) {
                                yield builder.type(ipBan
                                                ? (until <= 0 ? PunishmentType.IPBAN : PunishmentType.TEMPIPBAN)
                                                : (until <= 0 ? PunishmentType.BAN : PunishmentType.TEMPBAN))
                                        .ipBan(ipBan)
                                        .build();
                            }
                            yield builder.type(ipBan
                                            ? (until <= 0 ? PunishmentType.IPMUTE : PunishmentType.TEMPIPMUTE)
                                            : (until <= 0 ? PunishmentType.MUTE : PunishmentType.TEMPMUTE))
                                    .ipBan(ipBan)
                                    .build();
                        }
                        case "warnings" -> builder.type(PunishmentType.WARN).build();
                        case "kicks" -> builder.type(PunishmentType.KICK).build();
                        default -> null;
                    };

                    if (punishment != null) {
                        semaphore.acquire();
                        CompletableFuture<Void> task = storage.importPunishment(punishment)
                                .whenComplete((value, error) -> semaphore.release());
                        importTasks.add(task);
                        count++;
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception exception) {
                    // One malformed row must not abort the whole import.
                    plugin.getLogger().log(Level.FINE,
                            "Skipping malformed " + tableName + " row: " + exception);
                }
            }
            CompletableFuture.allOf(importTasks.toArray(new CompletableFuture[0])).join();
        } catch (Exception exception) {
            tell(feedback, messages.render("import.import-table-failed",
                    Placeholder.unparsed("table", tableName)));
            plugin.getLogger().log(Level.SEVERE, "Failed to import from table: " + tableName, exception);
        }
        return count;
    }
}
