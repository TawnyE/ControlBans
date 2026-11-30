package ret.tawny.controlbans.services;

import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigUpdater;
import ret.tawny.controlbans.config.YamlHealth;
import ret.tawny.controlbans.model.Offence;
import ret.tawny.controlbans.model.OffenceAction;
import ret.tawny.controlbans.model.OffenceCategory;
import ret.tawny.controlbans.model.OffenceContext;
import ret.tawny.controlbans.model.OffenceTier;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.ui.MenuManager;
import ret.tawny.controlbans.util.TimeUtil;

import java.io.File;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Escalation presets for /punish: one preset is an "offense package" that can
 * apply multiple punishments at once (e.g. preset "racism" applies a permanent
 * mute AND a permanent voice mute). Staff pick a chat category (TEXT / VOICE /
 * BOTH) in the UI, then a preset; the preset's actions filtered by that
 * category are executed through the regular {@link PunishmentService} punish
 * methods (so dedup/cache/notifications all behave like normal commands).
 *
 * <p>Every applied punishment persists the preset id in the {@code template}
 * DB column via the {@code templateKey} field, keeping history tracking intact.
 */
public class EscalationService {

    public enum Category { TEXT, VOICE, BOTH }

    public record ActionSpec(PunishmentType type, long durationSeconds, boolean permanent) {}

    public record Preset(
            String id,
            String displayName,
            String description,
            Material icon,
            String permission,
            String reason,
            Set<Category> targets,
            List<ActionSpec> actions
    ) {}

    private static final String RESOURCE_NAME = "escalation.yml";

    /** The id of the synthetic category that holds the converted legacy presets. */
    public static final String LEGACY_CATEGORY_ID = "legacy";

    /**
     * Immutable authorization state captured while the staff member is still
     * in their own entity region. No live {@link CommandSender} is retained
     * after a database/async boundary.
     */
    public record StaffAuthorization(
            UUID uuid,
            String name,
            boolean console,
            Map<String, Boolean> permissions,
            Map<PunishmentType, RankService.Limit> limits
    ) {
        public StaffAuthorization {
            permissions = permissions == null ? Map.of() : Map.copyOf(permissions);
            limits = limits == null ? Map.of() : Map.copyOf(limits);
            name = name == null || name.isBlank() ? "Console" : name;
        }

        public boolean hasPermission(String node) {
            return console || node == null || node.isBlank() || permissions.getOrDefault(node, false);
        }

        public boolean actionPermitted(OffenceAction action, boolean permissionRequired) {
            if (!permissionRequired || action == null || action.type() == null) return true;
            String node = action.type().permissionNode();
            return node == null || node.isBlank() || permissions.getOrDefault(node, false);
        }

        public boolean withinRankLimit(OffenceAction action) {
            if (action == null || !RankService.isDurationLimited(action.type())) return true;
            RankService.Limit limit = limits.get(action.type());
            return limit == null || limit.permits(action.effectiveDurationSeconds());
        }
    }

    private final ControlBansPlugin plugin;
    private volatile List<Preset> cachedPresets = List.of();
    private volatile Catalogue catalogue = Catalogue.empty();
    private final ConcurrentHashMap<ApplicationStripeKey, CompletableFuture<?>> applicationStripes =
            new ConcurrentHashMap<>();

    public EscalationService(ControlBansPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public List<Preset> getPresets() {
        if (!plugin.getConfigManager().isEscalationEnabled()) return List.of();
        List<Preset> presets = cachedPresets;
        return presets != null ? presets : List.of();
    }

    public Optional<Preset> byId(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        String wanted = id.trim().toLowerCase(Locale.ROOT);
        for (Preset preset : getPresets()) {
            if (preset.id().equals(wanted)) return Optional.of(preset);
        }
        return Optional.empty();
    }

    /** Re-reads escalation.yml (called on boot and /cbreload). */
    public boolean invalidateCache() {
        return reload();
    }

    // ------------------------------------------------------------------
    // Offence catalogue (offences.yml + converted legacy presets)
    // ------------------------------------------------------------------

    /**
     * The merged catalogue of everything a staff member can pick.
     *
     * <p>It combines the offences from {@code offences.yml} with the
     * deprecated {@code escalation.yml} presets, which are converted into
     * single-tier offences so that the whole UI works on one data model. An
     * offence defined in {@code offences.yml} always wins over a legacy preset
     * with the same id.</p>
     */
    public static final class Catalogue {

        private final List<OffenceCategory> categories;
        private final List<Offence> offences;
        private final Map<String, Offence> byId;
        private final Map<String, List<Offence>> byCategory;

        private Catalogue(List<OffenceCategory> categories, List<Offence> offences,
                          Map<String, Offence> byId, Map<String, List<Offence>> byCategory) {
            this.categories = List.copyOf(categories);
            this.offences = List.copyOf(offences);
            this.byId = Map.copyOf(byId);
            Map<String, List<Offence>> frozen = new LinkedHashMap<>();
            byCategory.forEach((key, value) -> frozen.put(key, List.copyOf(value)));
            this.byCategory = Collections.unmodifiableMap(frozen);
        }

        static Catalogue empty() {
            return new Catalogue(List.of(), List.of(), Map.of(), Map.of());
        }

        /** All categories in display order. */
        public List<OffenceCategory> categories() {
            return categories;
        }

        /** All offences in display order. */
        public List<Offence> offences() {
            return offences;
        }

        public Optional<Offence> byId(String id) {
            if (id == null || id.isBlank()) return Optional.empty();
            return Optional.ofNullable(byId.get(id.trim().toLowerCase(Locale.ROOT)));
        }

        /** The offences of one category, in display order. */
        public List<Offence> inCategory(String categoryId) {
            if (categoryId == null || categoryId.isBlank()) return List.of();
            return byCategory.getOrDefault(categoryId.trim().toLowerCase(Locale.ROOT), List.of());
        }

        public boolean isEmpty() {
            return offences.isEmpty();
        }
    }

    /**
     * The merged catalogue. Rebuilt whenever the cache is invalidated, so a
     * {@code /controlbans reload} picks up new offences and presets at once.
     */
    public Catalogue getCatalogue() {
        Catalogue current = catalogue;
        if (current != null && !current.isEmpty()) {
            return current;
        }
        synchronized (this) {
            if (catalogue == null || catalogue.isEmpty()) {
                catalogue = buildCatalogue();
            }
            return catalogue;
        }
    }

    private Catalogue buildCatalogue() {
        List<OffenceCategory> categories = new ArrayList<>();
        List<Offence> offences = new ArrayList<>();
        Map<String, Offence> byId = new LinkedHashMap<>();
        Map<String, List<Offence>> byCategory = new LinkedHashMap<>();

        OffenceRegistry registry = plugin.getOffenceRegistry();
        if (registry != null && plugin.getConfigManager().isOffencesEnabled()) {
            for (OffenceCategory category : registry.getCategories()) {
                // A disabled category is gone from the plugin: it is neither
                // listed nor reachable through its offences.
                if (!category.enabled()) continue;
                categories.add(category);
                byCategory.computeIfAbsent(category.id(), key -> new ArrayList<>());
            }
            for (Offence registered : registry.getOffences()) {
                // A disabled offence is gone as well. A hidden one stays in the
                // catalogue — it can still be applied with
                // "/punish <player> <category>.<offence>".
                if (!registered.enabled() || !byCategory.containsKey(registered.categoryId())) continue;
                // The inventory click listener also consults catalogue entries
                // directly, so expose the same effective permission there as
                // the UI and final application checks use.
                Offence offence = withEffectivePermission(registered);
                offences.add(offence);
                byId.put(offence.id(), offence);
                byCategory.computeIfAbsent(offence.categoryId(), key -> new ArrayList<>()).add(offence);
            }
        }

        // The deprecated presets become single-tier offences in their own category.
        if (plugin.getConfigManager().isEscalationEnabled() && plugin.getConfigManager().isLegacyPresetsEnabled()) {
            boolean converted = false;
            for (Preset preset : getPresets()) {
                if (byId.containsKey(preset.id())) {
                    plugin.getLogger().info("[Escalation] Legacy preset '" + preset.id()
                            + "' is shadowed by an offence with the same id in offences.yml — the offence wins.");
                    continue;
                }
                Offence offence = withEffectivePermission(toOffence(preset));
                offences.add(offence);
                byId.put(offence.id(), offence);
                byCategory.computeIfAbsent(offence.categoryId(), key -> new ArrayList<>()).add(offence);
                converted = true;
            }
            if (converted) {
                categories.add(new OffenceCategory(
                        LEGACY_CATEGORY_ID,
                        "<text>Legacy presets</text>",
                        "<muted>Deprecated presets from escalation.yml.</muted>",
                        Material.BOOK,
                        null,
                        null,
                        "",
                        true,
                        false,
                        900));
                byCategory.computeIfAbsent(LEGACY_CATEGORY_ID, key -> new ArrayList<>());
            }
        }

        return new Catalogue(categories, offences, byId, byCategory);
    }

    /** Converts a legacy preset into a single-tier offence. */
    static Offence toOffence(Preset preset) {
        List<OffenceAction> actions = new ArrayList<>();
        for (ActionSpec action : preset.actions()) {
            actions.add(action.permanent()
                    ? OffenceAction.permanent(action.type())
                    : OffenceAction.temporary(action.type(), action.durationSeconds()));
        }
        List<OffenceTier> tiers = List.of(new OffenceTier(0, null, actions));
        return new Offence(
                preset.id(),
                LEGACY_CATEGORY_ID,
                preset.displayName() == null || preset.displayName().isBlank() ? preset.id() : preset.displayName(),
                preset.description() == null ? "" : preset.description(),
                preset.icon() == null ? Material.PAPER : preset.icon(),
                null,
                null,
                preset.permission() == null ? "" : preset.permission(),
                preset.reason() == null ? "" : preset.reason(),
                null,
                tiers,
                -1,
                true,
                true,
                false,
                0);
    }

    // ------------------------------------------------------------------
    // Tier resolution (history-driven escalation)
    // ------------------------------------------------------------------

    /**
     * The outcome of resolving an offence against a player's history.
     *
     * @param offence      the offence that was resolved
     * @param tierIndex    the tier that applies (clamped to the ladder)
     * @param tier         the tier itself
     * @param historyCount how many times the player committed the offence in the window
     * @param windowStart  the timestamp the counting window starts at
     */
    public record TierResolution(Offence offence, int tierIndex, OffenceTier tier, int historyCount, long windowStart) {
        public boolean hasHistory() {
            return historyCount > 0;
        }
    }

    /**
     * Resolves which tier of the ladder applies to the target.
     *
     * <p>The tier is the number of times the player committed the offence
     * inside the decay window. That is what makes the durations "grow
     * automatically with the player's history".</p>
     */
    public CompletableFuture<TierResolution> resolveTier(UUID targetUuid, Offence offence) {
        if (offence == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No offence selected"));
        }
        if (targetUuid == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No target selected"));
        }
        long windowStart = decayWindowStart(offence);
        Collection<String> ids = countedOffenceIds(offence);
        if (ids.isEmpty()) {
            return CompletableFuture.completedFuture(
                    new TierResolution(offence, 0, offence.tierAt(0), 0, windowStart));
        }
        return plugin.getStorage().countOffences(targetUuid, ids, windowStart).thenApply(count -> {
            int tierIndex = Math.min(Math.max(0, count), offence.maxTierIndex());
            return new TierResolution(offence, tierIndex, offence.tierAt(tierIndex), count, windowStart);
        });
    }

    /** The timestamp the counting window starts at (0 = no decay). */
    long decayWindowStart(Offence offence) {
        int days = offence.decayDays() >= 0 ? offence.decayDays() : plugin.getConfigManager().getEscalationDecayDays();
        if (days <= 0) return 0L;
        long window = days * 24L * 60L * 60L * 1000L;
        return Math.max(0L, System.currentTimeMillis() - window);
    }

    /**
     * The offence ids that count towards the ladder: only the offence itself,
     * or every offence of its category when cross-offence escalation is on.
     */
    Collection<String> countedOffenceIds(Offence offence) {
        if (!plugin.getConfigManager().isEscalationCrossOffence()) {
            return offence.enabled() && offence.countsTowardsHistory()
                    ? List.of(offence.id())
                    : List.of();
        }

        OffenceRegistry registry = plugin.getOffenceRegistry();
        if (registry == null) {
            return offence.enabled() && offence.countsTowardsHistory()
                    ? List.of(offence.id())
                    : List.of();
        }

        boolean legacy = LEGACY_CATEGORY_ID.equals(offence.categoryId());
        if (!legacy) {
            Optional<OffenceCategory> category = registry.categoryById(offence.categoryId());
            if (category.isEmpty() || !category.get().enabled()) return List.of();
        }

        List<String> ids = registry.getOffences(offence.categoryId()).stream()
                .filter(Offence::enabled)
                .filter(Offence::countsTowardsHistory)
                .map(Offence::id)
                .toList();
        if (!ids.isEmpty()) return ids;
        return offence.enabled() && offence.countsTowardsHistory()
                ? List.of(offence.id())
                : List.of();
    }

    /**
     * Captures all authorization data needed by an offence or preset in the
     * staff member's region. The returned snapshot is safe to use from a
     * database callback.
     */
    private CompletableFuture<StaffAuthorization> captureAuthorization(
            CommandSender staff,
            Collection<String> extraPermissions,
            Collection<OffenceAction> actions
    ) {
        Set<String> permissionNodes = new java.util.LinkedHashSet<>();
        if (extraPermissions != null) {
            for (String permission : extraPermissions) {
                if (permission != null && !permission.isBlank()) permissionNodes.add(permission);
            }
        }
        permissionNodes.add("controlbans.admin");
        permissionNodes.add(RankService.UNLIMITED_PERMISSION);
        if (actions != null) {
            for (OffenceAction action : actions) {
                if (action != null && action.type() != null) {
                    String node = action.type().permissionNode();
                    if (node != null && !node.isBlank()) permissionNodes.add(node);
                }
            }
        }

        if (staff == null) {
            return CompletableFuture.completedFuture(captureAuthorizationNow(null, permissionNodes, actions));
        }
        if (!(staff instanceof org.bukkit.entity.Player player)) {
            return plugin.getSchedulerAdapter().callSync(() ->
                    captureAuthorizationNow(staff, permissionNodes, actions));
        }
        return plugin.getSchedulerAdapter().callSyncForPlayer(player, () ->
                captureAuthorizationNow(staff, permissionNodes, actions));
    }

    private StaffAuthorization captureAuthorizationNow(
            CommandSender staff,
            Set<String> permissionNodes,
            Collection<OffenceAction> actions
    ) {
        Map<String, Boolean> permissions = new LinkedHashMap<>();
        if (staff != null) {
            for (String node : permissionNodes) {
                permissions.put(node, staff.hasPermission(node));
            }
        } else {
            for (String node : permissionNodes) {
                permissions.put(node, true);
            }
        }

        Map<PunishmentType, RankService.Limit> limits = new LinkedHashMap<>();
        RankService rankService = plugin.getRankService();
        if (staff != null && rankService != null && actions != null) {
            Set<PunishmentType> types = EnumSet.noneOf(PunishmentType.class);
            for (OffenceAction action : actions) {
                if (action != null && action.type() != null) types.add(action.type());
            }
            for (PunishmentType type : types) {
                limits.put(type, rankService.limitFor(staff, type));
            }
        }

        UUID uuid = staff instanceof org.bukkit.entity.Player player ? player.getUniqueId() : null;
        String name = staff != null ? staff.getName() : "Console";
        boolean console = staff == null || !(staff instanceof org.bukkit.entity.Player);
        return new StaffAuthorization(uuid, name, console, permissions, limits);
    }

    private static Collection<OffenceAction> actionsOf(Offence offence) {
        if (offence == null) return List.of();
        List<OffenceAction> actions = new ArrayList<>();
        for (OffenceTier tier : offence.tiers()) {
            actions.addAll(tier.actions());
        }
        return actions;
    }

    private static Collection<OffenceAction> actionsOf(List<ActionSpec> specs) {
        if (specs == null) return List.of();
        List<OffenceAction> actions = new ArrayList<>();
        for (ActionSpec spec : specs) {
            if (spec == null || spec.type() == null) continue;
            actions.add(spec.permanent()
                    ? OffenceAction.permanent(spec.type())
                    : OffenceAction.temporary(spec.type(), spec.durationSeconds()));
        }
        return actions;
    }

    // ------------------------------------------------------------------
    // Applying an offence
    // ------------------------------------------------------------------

    /**
     * The result of applying an offence.
     *
     * @param applied      how many actions were applied
     * @param skipped      how many actions were skipped (rank limit, duplicate guard, …)
     * @param appliedLabels human readable list of the applied actions
     * @param reason       the reason that was stored with the punishments
     * @param error        the first error that occurred, or {@code null}
     */
    public record OffenceApplyResult(int applied, int skipped, List<String> appliedLabels, String reason, String error) {
        public boolean succeeded() {
            return applied > 0;
        }
    }

    /** The currently enabled owning category, or empty when the offence is no longer usable. */
    private Optional<OffenceCategory> enabledCategory(Offence offence) {
        if (!offence.enabled()) return Optional.empty();
        if (LEGACY_CATEGORY_ID.equals(offence.categoryId())) {
            return getCatalogue().categories().stream()
                    .filter(category -> LEGACY_CATEGORY_ID.equals(category.id()) && category.enabled())
                    .findFirst();
        }
        OffenceRegistry registry = plugin.getOffenceRegistry();
        if (registry == null) return Optional.empty();
        return registry.categoryById(offence.categoryId()).filter(OffenceCategory::enabled);
    }

    String effectiveCategoryPermission(OffenceCategory category) {
        MenuManager menuManager = plugin.getMenuManager();
        return menuManager == null ? category.permission() : menuManager.categoryPermission(category);
    }

    String effectiveOffencePermission(Offence offence) {
        MenuManager menuManager = plugin.getMenuManager();
        return menuManager == null ? offence.permission() : menuManager.offencePermission(offence);
    }

    private Offence withEffectivePermission(Offence offence) {
        String permission = effectiveOffencePermission(offence);
        if (permission == null ? offence.permission() == null : permission.equals(offence.permission())) {
            return offence;
        }
        return new Offence(
                offence.id(), offence.categoryId(), offence.name(), offence.description(), offence.icon(),
                offence.sprite(), offence.head(), permission, offence.reason(), offence.reasonTemplate(),
                offence.tiers(), offence.decayDays(), offence.countsTowardsHistory(), offence.enabled(),
                offence.hidden(), offence.order());
    }

    private record ApplicationStripeKey(UUID targetUuid, String scope) {}

    /**
     * Serializes history resolution and every insert for one escalation scope.
     * The storage calls themselves stay asynchronous; only their continuation
     * order is coordinated here.
     */
    private <T> CompletableFuture<T> withApplicationStripe(UUID targetUuid, Offence offence,
                                                            Supplier<CompletableFuture<T>> action) {
        String scope = (plugin.getConfigManager().isEscalationCrossOffence()
                ? "category:" + offence.categoryId()
                : "offence:" + offence.id()).toLowerCase(Locale.ROOT);
        ApplicationStripeKey key = new ApplicationStripeKey(targetUuid, scope);
        CompletableFuture<T> result = new CompletableFuture<>();

        CompletableFuture<?> tail = applicationStripes.compute(key, (ignored, previous) -> {
            CompletableFuture<?> prior = previous != null ? previous : CompletableFuture.completedFuture(null);
            CompletableFuture<T> next = prior.handle((value, error) -> null).thenCompose(v -> {
                try {
                    return action.get();
                } catch (Throwable throwable) {
                    return CompletableFuture.failedFuture(throwable);
                }
            });
            next.whenComplete((value, throwable) -> {
                if (throwable != null) result.completeExceptionally(throwable);
                else result.complete(value);
            });
            return next;
        });
        tail.whenComplete((value, throwable) -> applicationStripes.remove(key, tail));
        return result;
    }

    /**
     * Applies one tier of an offence.
     *
     * <p>Actions run sequentially through the regular punishment methods, so
     * the duplicate-punishment guard, the cache invalidation and the
     * notifications all behave exactly like the commands do. Actions that
     * exceed the staff member's rank limit are skipped instead of being
     * silently shortened.</p>
     *
     * @param staff     the staff member
     * @param targetName the player being punished
     * @param offence   the offence to apply
     * @param tierIndex the tier the staff member picked; a negative value means
     *                   "use the tier that fits the player's history"
     * @param notes     optional notes from the staff member
     * @param silent    whether the punishment is silent
     */
    public CompletableFuture<OffenceApplyResult> applyOffence(CommandSender staff, String targetName, Offence offence,
                                                               int tierIndex, String notes, boolean silent) {
        if (offence == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No offence selected"));
        }
        if (targetName == null || targetName.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player not found"));
        }

        Optional<OffenceCategory> categoryOpt = enabledCategory(offence);
        if (categoryOpt.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    plugin.getLocaleManager().getRawMessage("gui.punish-theme.no-offences")));
        }
        OffenceCategory category = categoryOpt.get();
        String categoryPermission = effectiveCategoryPermission(category);
        String offencePermission = effectiveOffencePermission(offence);

        return captureAuthorization(staff, java.util.Arrays.asList(categoryPermission, offencePermission), actionsOf(offence))
                .thenCompose(authorization -> {
            if (!authorization.hasPermission(categoryPermission)
                    || !authorization.hasPermission(offencePermission)) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        plugin.getLocaleManager().getRawMessage("gui.punish.no-permission-action")));
            }

            return plugin.getPunishmentService().getPlayerResolver().getPlayerUuid(targetName).thenCompose(targetUuid -> {
                if (targetUuid == null) {
                    return CompletableFuture.failedFuture(new IllegalArgumentException("Player not found"));
                }
                return withApplicationStripe(targetUuid, offence, () -> resolveTier(targetUuid, offence).thenCompose(resolution -> {
                    int index = tierIndex < 0
                            ? resolution.tierIndex()
                            : Math.min(tierIndex, offence.maxTierIndex());
                    OffenceTier tier = offence.tierAt(index);

                    String reason = buildOffenceReason(offence, tier, index, resolution.historyCount(), notes);
                    OffenceContext context = OffenceContext.of(offence.id(), offence.categoryId(), index);

                    List<OffenceAction> allowed = new ArrayList<>();
                    int rankSkipped = 0;
                    int permissionSkipped = 0;
                    boolean permissionRequired = plugin.getConfigManager().isActionPermissionRequired();
                    for (OffenceAction action : tier.actions()) {
                        // The staff member must be allowed to issue this kind of
                        // punishment at all — the same node the command uses.
                        if (!authorization.actionPermitted(action, permissionRequired)) {
                            permissionSkipped++;
                            plugin.getLogger().info("[Escalation] Action " + describeOffenceAction(action)
                                    + " of offence '" + offence.id() + "' needs the permission '"
                                    + action.type().permissionNode() + "' which "
                                    + authorization.name() + " does not have — action skipped.");
                            continue;
                        }
                        if (!authorization.withinRankLimit(action)) {
                            rankSkipped++;
                            plugin.getLogger().info("[Escalation] Action " + describeOffenceAction(action)
                                    + " of offence '" + offence.id() + "' exceeds the rank limit of "
                                    + authorization.name() + " — action skipped.");
                            continue;
                        }
                        allowed.add(action);
                    }
                    final int skippedByRank = rankSkipped;
                    final int skippedByPermission = permissionSkipped;

                    if (allowed.isEmpty()) {
                        String error = skippedByPermission > 0
                                ? plugin.getLocaleManager().getRawMessage("escalation.no-permission-tier")
                                : "All actions of this tier exceed your rank limit.";
                        return CompletableFuture.completedFuture(new OffenceApplyResult(
                                0, skippedByRank + skippedByPermission, List.of(), reason, error));
                    }

                    AtomicInteger applied = new AtomicInteger();
                    List<String> appliedLabels = Collections.synchronizedList(new ArrayList<>());
                    final String[] lastError = { null };

                    CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                    for (OffenceAction action : allowed) {
                        chain = chain.thenCompose(v -> executeOffenceAction(targetName, action, reason, authorization, silent, context)
                                .whenComplete((result, throwable) -> {
                                    if (throwable == null) {
                                        applied.incrementAndGet();
                                        appliedLabels.add(describeOffenceAction(action));
                                    } else {
                                        Throwable cause = throwable instanceof java.util.concurrent.CompletionException
                                                && throwable.getCause() != null ? throwable.getCause() : throwable;
                                        lastError[0] = cause.getMessage();
                                        plugin.getLogger().warning("[Escalation] Action " + describeOffenceAction(action)
                                                + " of offence '" + offence.id() + "' for " + targetName
                                                + " was skipped: " + cause.getMessage());
                                    }
                                }).thenApply(x -> null));
                    }

                    return chain.thenApply(v -> new OffenceApplyResult(
                            applied.get(), skippedByRank + skippedByPermission + (allowed.size() - applied.get()),
                            List.copyOf(appliedLabels), reason, lastError[0]));
                }));
            });
        });
    }

    /** Whether the staff member's rank allows this action. */
    boolean isWithinRankLimit(CommandSender staff, OffenceAction action) {
        RankService rankService = plugin.getRankService();
        if (rankService == null) return true;
        if (!RankService.isDurationLimited(action.type())) return true;
        RankService.Limit limit = rankService.limitFor(staff, action.type());
        return limit.permits(action.effectiveDurationSeconds());
    }

    private CompletableFuture<?> executeOffenceAction(String targetName, OffenceAction action, String reason,
                                                       StaffAuthorization staff, boolean silent, OffenceContext context) {
        PunishmentService punishmentService = plugin.getPunishmentService();
        UUID staffUuid = staff.uuid();
        String staffName = staff.name();
        long duration = action.permanent() ? -1L : action.durationSeconds();
        return switch (action.type()) {
            case BAN -> punishmentService.banPlayer(targetName, reason, staffUuid, staffName, silent, false, offenceTemplate(context), context);
            case TEMPBAN -> punishmentService.tempBanPlayer(targetName, duration, reason, staffUuid, staffName, silent, false, offenceTemplate(context), context);
            case IPBAN -> punishmentService.ipBanPlayer(targetName, -1L, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case TEMPIPBAN -> punishmentService.ipBanPlayer(targetName, duration, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case MUTE -> punishmentService.mutePlayer(targetName, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case TEMPMUTE -> punishmentService.tempMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case IPMUTE -> punishmentService.ipMutePlayer(targetName, -1L, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case TEMPIPMUTE -> punishmentService.ipMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case WARN -> punishmentService.warnPlayer(targetName, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case KICK -> punishmentService.kickPlayer(targetName, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case VOICEMUTE -> punishmentService.voiceMutePlayer(targetName, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
            case TEMPVOICEMUTE -> punishmentService.tempVoiceMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, offenceTemplate(context), context);
        };
    }

    /** The legacy {@code template} column keeps the offence id for compatibility. */
    private static String offenceTemplate(OffenceContext context) {
        return context == null ? null : context.offenceId();
    }

    /**
     * Builds the stored reason from the configured template.
     *
     * <p>Placeholders: {@code {offence}}, {@code {category}}, {@code {tier}},
     * {@code {tier_label}}, {@code {count}}, {@code {reason}} and
     * {@code {notes}}.</p>
     */
    String buildOffenceReason(Offence offence, OffenceTier tier, int tierIndex, int historyCount, String notes) {
        String template = offence.reasonTemplate() != null && !offence.reasonTemplate().isBlank()
                ? offence.reasonTemplate()
                : plugin.getConfigManager().getEscalationReasonTemplate();
        if (template == null || template.isBlank()) {
            template = "{offence}: {reason}";
        }
        String cleanNotes = notes == null ? "" : notes.trim();
        String baseReason = offence.reason() != null && !offence.reason().isBlank()
                ? offence.reason().trim()
                : offence.plainName();
        String tierLabel = tier != null && tier.label() != null && !tier.label().isBlank()
                ? tier.label().replaceAll("<[^>]+>", "").trim()
                : String.valueOf(tierIndex);

        String result = template
                .replace("{offence}", offence.plainName())
                .replace("{category}", offence.categoryId())
                .replace("{tier}", String.valueOf(tierIndex))
                .replace("{tier_label}", tierLabel)
                .replace("{count}", String.valueOf(historyCount))
                .replace("{reason}", baseReason)
                .replace("{notes}", cleanNotes);

        // Tidy up the separators an empty {notes} may leave behind.
        result = result.replaceAll("\\s*[|\\-–—]\\s*\\|\\s*", " | ");
        result = result.replaceAll("\\s*[|\\-–—]\\s*$", "");
        result = result.replaceAll("\\s{2,}", " ").trim();
        return result.isEmpty() ? offence.plainName() : result;
    }

    /** A short description of an offence action, used in messages and logs. */
    public static String describeOffenceAction(OffenceAction action) {
        if (action.permanent()) {
            return action.type().getDisplayName();
        }
        return action.type().getDisplayName() + " (" + TimeUtil.formatDuration(action.durationSeconds()) + ")";
    }

    private synchronized boolean reload() {
        File file = new File(plugin.getDataFolder(), RESOURCE_NAME);
        if (!file.isFile()) {
            try {
                plugin.saveResource(RESOURCE_NAME, false);
            } catch (IllegalArgumentException e) {
                plugin.getLogger().severe("escalation.yml is missing from the plugin JAR: " + e.getMessage());
                return false;
            }
        }

        try {
            String userText = Files.readString(file.toPath(), StandardCharsets.UTF_8);

            String healthError = YamlHealth.validate(userText);
            if (healthError != null) {
                plugin.getLogger().warning("escalation.yml looks broken (usually a spacing or indentation mistake): " + healthError);
                plugin.getLogger().warning("The previous escalation presets stay active until the file is fixed.");
                return false;
            }

            // Merge missing preset keys from the bundled default without touching
            // the user's existing content (same text-level merge as config.yml).
            try (InputStream in = plugin.getResource(RESOURCE_NAME)) {
                if (in != null) {
                    String defaultText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    String merged = ConfigUpdater.mergeDefaultKeys(userText, defaultText);
                    if (merged != null) {
                        Files.writeString(file.toPath(), merged, StandardCharsets.UTF_8);
                        plugin.getLogger().info("escalation.yml updated with missing preset keys from the bundled default.");
                        userText = merged;
                    }
                }
            }

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(userText));
            List<String> warnings = new ArrayList<>();
            List<Preset> parsed = parsePresets(yaml.getConfigurationSection("presets"), warnings::add);
            for (String warning : warnings) {
                plugin.getLogger().warning(warning);
            }
            cachedPresets = parsed;
            catalogue = null;
            plugin.getLogger().info("Loaded " + parsed.size() + " escalation preset(s).");
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load escalation.yml"
                    + " — the previous escalation presets stay active.", e);
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Parsing (static + package-private so it is unit-testable)
    // ------------------------------------------------------------------

    static List<Preset> parsePresets(ConfigurationSection presetsSection, Consumer<String> warn) {
        List<Preset> presets = new ArrayList<>();
        if (presetsSection == null) {
            warn.accept("[Escalation] escalation.yml is missing the 'presets' section — no presets will be available.");
            return List.of();
        }
        for (String id : presetsSection.getKeys(false)) {
            ConfigurationSection section = presetsSection.getConfigurationSection(id);
            if (section == null) {
                warn.accept("[Escalation] Ignoring junk entry '" + id + "' under presets (expected a preset section).");
                continue;
            }

            String displayName = section.getString("display-name", capitalize(id));
            String description = section.getString("description", "");
            String iconName = section.getString("icon", "PAPER");
            Material icon = iconName == null ? null : Material.matchMaterial(iconName.trim());
            if (icon == null) {
                warn.accept("[Escalation] Preset '" + id + "': unknown icon material '" + iconName
                        + "' — using PAPER. Use a valid Bukkit Material name.");
                icon = Material.PAPER;
            }
            String permission = section.getString("permission", "");
            String reason = section.getString("reason", "");

            Set<Category> targets = EnumSet.noneOf(Category.class);
            for (String rawTarget : section.getStringList("targets")) {
                if (rawTarget == null || rawTarget.isBlank()) continue;
                String target = rawTarget.trim().toLowerCase(Locale.ROOT);
                switch (target) {
                    case "text" -> targets.add(Category.TEXT);
                    case "voice" -> targets.add(Category.VOICE);
                    case "both" -> { targets.add(Category.TEXT); targets.add(Category.VOICE); }
                    default -> warn.accept("[Escalation] Preset '" + id + "': unknown target '" + rawTarget
                            + "' — skipped. Use 'text', 'voice' or 'both'.");
                }
            }
            if (targets.isEmpty()) {
                warn.accept("[Escalation] Preset '" + id + "': no valid targets configured — preset will never show in the UI. Add 'targets: [text]' and/or '[voice]'.");
            }

            List<String> rawActions = section.getStringList("actions");
            if (rawActions.isEmpty()) {
                warn.accept("[Escalation] Preset '" + id + "': has no 'actions' — preset skipped. Add at least one action, e.g. '- \"MUTE\"'.");
                continue;
            }
            List<ActionSpec> actions = new ArrayList<>();
            for (String rawAction : rawActions) {
                ActionSpec spec = parseAction(id, rawAction, warn);
                if (spec != null) actions.add(spec);
            }
            if (actions.isEmpty()) {
                warn.accept("[Escalation] Preset '" + id + "': every action was invalid — preset skipped.");
                continue;
            }

            presets.add(new Preset(
                    id.trim().toLowerCase(Locale.ROOT),
                    displayName != null ? displayName : id,
                    description != null ? description : "",
                    icon,
                    permission == null ? "" : permission,
                    reason == null ? "" : reason,
                    Collections.unmodifiableSet(targets),
                    List.copyOf(actions)
            ));
        }
        return List.copyOf(presets);
    }

    static ActionSpec parseAction(String presetId, String raw, Consumer<String> warn) {
        if (raw == null || raw.isBlank()) {
            warn.accept("[Escalation] Preset '" + presetId + "': found a blank action — skipped.");
            return null;
        }
        String trimmed = raw.trim();
        String[] parts = trimmed.split("\\s+", 2);
        PunishmentType type;
        try {
            type = PunishmentType.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            warn.accept("[Escalation] Preset '" + presetId + "': unknown punishment type '" + parts[0]
                    + "' in action '" + trimmed + "' — action skipped. Valid types: BAN, TEMPBAN, IPBAN, MUTE, TEMPMUTE, IPMUTE, WARN, KICK, VOICEMUTE, TEMPVOICEMUTE.");
            return null;
        }

        boolean permanentType = !type.isTemporary();
        if (parts.length == 1) {
            if (permanentType) {
                return new ActionSpec(type, -1L, true);
            }
            warn.accept("[Escalation] Preset '" + presetId + "': action '" + trimmed
                    + "' is a temporary type without a duration — action skipped. Example fix: '" + parts[0] + " 7d'.");
            return null;
        }

        String durationPart = parts[1].trim();
        if (permanentType) {
            warn.accept("[Escalation] Preset '" + presetId + "': permanent type '" + parts[0]
                    + "' must not have a duration ('" + trimmed + "') — action skipped. Use just '" + parts[0] + "'.");
            return null;
        }
        long seconds;
        try {
            seconds = TimeUtil.parseDuration(durationPart);
        } catch (Exception e) {
            warn.accept("[Escalation] Preset '" + presetId + "': could not parse duration '" + durationPart
                    + "' in action '" + trimmed + "' — action skipped. Use formats like 30m, 1h, 7d, 30d.");
            return null;
        }
        return new ActionSpec(type, seconds, false);
    }

    /** VOICE category runs only voice actions; TEXT runs everything else; BOTH runs all. */
    static boolean matchesCategory(ActionSpec action, Category category) {
        boolean voiceAction = action.type() == PunishmentType.VOICEMUTE || action.type() == PunishmentType.TEMPVOICEMUTE;
        return switch (category) {
            case VOICE -> voiceAction;
            case TEXT -> !voiceAction;
            case BOTH -> true;
        };
    }

    private static String capitalize(String input) {
        if (input == null || input.isEmpty()) return input;
        return input.substring(0, 1).toUpperCase(Locale.ROOT) + input.substring(1).toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------
    // Applying presets
    // ------------------------------------------------------------------

    /**
     * Applies every action of the preset whose type matches the chosen
     * category. Actions run sequentially in configured order through the
     * regular {@link PunishmentService} punish methods; a failing action is
     * logged and skipped (e.g. duplicate-guard rejections from same-family
     * actions) without aborting the remaining ones. Each applied punishment
     * stores the preset id in the {@code template} DB column.
     */
    public CompletableFuture<Void> applyPreset(CommandSender staff, String targetName, Preset preset, Category category, String customNotes, boolean silent) {
        if (!plugin.getConfigManager().isEscalationEnabled()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    plugin.getDialogTheme().raw("gui.punish-theme.no-presets")));
        }
        if (targetName == null || targetName.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player not found"));
        }

        List<ActionSpec> actions = preset.actions().stream()
                .filter(action -> matchesCategory(action, category))
                .toList();
        if (actions.isEmpty()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Preset '" + preset.id() + "' has no actions for this chat category"));
        }

        return captureAuthorization(staff, Collections.singletonList(preset.permission()), actionsOf(actions)).thenCompose(authorization -> {
            if (!authorization.hasPermission(preset.permission())) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        plugin.getLocaleManager().getRawMessage("gui.punish.no-permission-action")));
            }

            String staffName = authorization.name();
            String reason = buildReason(preset, customNotes);
            AtomicInteger applied = new AtomicInteger();
            List<String> appliedLabels = Collections.synchronizedList(new ArrayList<>());
            final String[] lastError = { null };

            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (ActionSpec action : actions) {
                OffenceAction authorizationAction = action.permanent()
                        ? OffenceAction.permanent(action.type())
                        : OffenceAction.temporary(action.type(), action.durationSeconds());
                if (!authorization.actionPermitted(authorizationAction,
                        plugin.getConfigManager().isActionPermissionRequired())
                        || !authorization.withinRankLimit(authorizationAction)) {
                    plugin.getLogger().info("[Escalation] Preset '" + preset.id() + "': action "
                            + describeAction(action) + " was skipped because it is not available to "
                            + authorization.name() + ".");
                    continue;
                }
                chain = chain.thenCompose(v -> executeAction(targetName, action, reason, authorization, silent, preset.id())
                        .whenComplete((result, throwable) -> {
                            if (throwable == null) {
                                applied.incrementAndGet();
                                appliedLabels.add(describeAction(action));
                            } else {
                                Throwable cause = throwable instanceof java.util.concurrent.CompletionException && throwable.getCause() != null
                                        ? throwable.getCause() : throwable;
                                lastError[0] = cause.getMessage();
                                plugin.getLogger().warning("[Escalation] Preset '" + preset.id() + "': action "
                                        + describeAction(action) + " for " + targetName + " was skipped: " + cause.getMessage());
                            }
                        }).thenApply(x -> null));
            }

            return chain.thenRun(() -> {
                int count = applied.get();
                String presetLabel = preset.displayName() == null || preset.displayName().isEmpty()
                        ? preset.id() : preset.displayName().replaceAll("<[^>]+>", "").replaceAll("&[0-9a-fk-or]", "");
                String actionsSummary = String.join(", ", appliedLabels);
                Runnable feedback = () -> {
                    if (count == 0) {
                        String err = lastError[0] != null ? lastError[0] : "no action could be applied";
                        staffSend(authorization, plugin.getLocaleManager().getMessage("escalation.error",
                                Placeholder.unparsed("error", err)));
                        return;
                    }
                    staffSend(authorization, plugin.getLocaleManager().getMessage("escalation.applied",
                            Placeholder.unparsed("player", targetName),
                            Placeholder.unparsed("preset", presetLabel),
                            Placeholder.unparsed("count", String.valueOf(count))));
                    if (!actionsSummary.isEmpty()) {
                        staffSend(authorization, plugin.getLocaleManager().getMessage("escalation.applied-actions",
                                Placeholder.unparsed("actions", actionsSummary)));
                    }
                };
                if (authorization.console()) {
                    plugin.getSchedulerAdapter().runTask(feedback);
                } else {
                    plugin.getSchedulerAdapter().runTaskForPlayer(authorization.uuid(), feedback);
                }
                plugin.getLogger().info("[Escalation] " + staffName + " applied preset '" + preset.id()
                        + "' (" + category + ") to " + targetName + ": " + count + "/" + actions.size() + " action(s) applied"
                        + (actionsSummary.isEmpty() ? "" : " [" + actionsSummary + "]"));
            });
        });
    }

    private void staffSend(StaffAuthorization authorization, net.kyori.adventure.text.Component message) {
        if (authorization.console()) {
            plugin.getSchedulerAdapter().runTask(() -> plugin.getServer().getConsoleSender().sendMessage(message));
        } else {
            plugin.getSchedulerAdapter().runTaskForPlayer(authorization.uuid(), player -> {
                if (player.isOnline()) player.sendMessage(message);
            });
        }
    }

    private String buildReason(Preset preset, String customNotes) {
        String prefix = capitalize(preset.id());
        String reason = preset.reason() == null ? "" : preset.reason().trim();
        String notes = customNotes == null ? "" : customNotes.trim();
        if (!reason.isEmpty() && !notes.isEmpty()) return prefix + ": " + reason + " | " + notes;
        if (!reason.isEmpty()) return prefix + ": " + reason;
        if (!notes.isEmpty()) return prefix + ": " + notes;
        return prefix;
    }

    private CompletableFuture<?> executeAction(String targetName, ActionSpec action, String reason,
                                                StaffAuthorization staff, boolean silent, String presetId) {
        PunishmentService punishmentService = plugin.getPunishmentService();
        UUID staffUuid = staff.uuid();
        String staffName = staff.name();
        long duration = action.permanent() ? -1L : action.durationSeconds();
        // The legacy preset id doubles as the offence id, so legacy punishments
        // count towards the escalation ladder just like the new offences.
        OffenceContext context = OffenceContext.of(presetId, LEGACY_CATEGORY_ID, 0);
        return switch (action.type()) {
            case BAN -> punishmentService.banPlayer(targetName, reason, staffUuid, staffName, silent, false, presetId, context);
            case TEMPBAN -> punishmentService.tempBanPlayer(targetName, duration, reason, staffUuid, staffName, silent, false, presetId, context);
            case IPBAN -> punishmentService.ipBanPlayer(targetName, -1L, reason, staffUuid, staffName, silent, presetId, context);
            case TEMPIPBAN -> punishmentService.ipBanPlayer(targetName, duration, reason, staffUuid, staffName, silent, presetId, context);
            case MUTE -> punishmentService.mutePlayer(targetName, reason, staffUuid, staffName, silent, presetId, context);
            case TEMPMUTE -> punishmentService.tempMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, presetId, context);
            case IPMUTE -> punishmentService.ipMutePlayer(targetName, -1L, reason, staffUuid, staffName, silent, presetId, context);
            case TEMPIPMUTE -> punishmentService.ipMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, presetId, context);
            case WARN -> punishmentService.warnPlayer(targetName, reason, staffUuid, staffName, silent, presetId, context);
            case KICK -> punishmentService.kickPlayer(targetName, reason, staffUuid, staffName, silent, presetId, context);
            case VOICEMUTE -> punishmentService.voiceMutePlayer(targetName, reason, staffUuid, staffName, silent, presetId, context);
            case TEMPVOICEMUTE -> punishmentService.tempVoiceMutePlayer(targetName, duration, reason, staffUuid, staffName, silent, presetId, context);
        };
    }

    public static String describeAction(ActionSpec action) {
        if (action.permanent()) {
            return action.type().getDisplayName();
        }
        return action.type().getDisplayName() + " (" + TimeUtil.formatDuration(action.durationSeconds()) + ")";
    }
}
