package ret.tawny.controlbans.services;

import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.model.PunishmentType;
import ret.tawny.controlbans.util.TimeUtil;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Optional;

/**
 * Staff rank limits — how long a staff member is allowed to punish for.
 *
 * <p>The limits are expressed as <b>permission nodes</b> so they work with any
 * permission plugin (LuckPerms, PEX, the built-in permission system) without
 * needing an API dependency:</p>
 *
 * <pre>
 *   controlbans.rank.unlimited              → no limit at all
 *   controlbans.rank.duration.ban.7d         → bans up to 7 days
 *   controlbans.rank.duration.ban.30d        → bans up to 30 days
 *   controlbans.rank.duration.ban.permanent  → permanent bans allowed
 *   controlbans.rank.duration.mute.12h
 *   controlbans.rank.duration.voicemute.1d
 * </pre>
 *
 * <p>The node is split into a <b>family</b> ({@code ban}, {@code mute},
 * {@code voicemute}, {@code warn}, {@code kick}) and a <b>bucket</b> (a duration
 * such as {@code 7d}, or the literal {@code permanent}). All buckets a staff
 * member holds are collected and the <b>largest</b> one wins, so a senior rank
 * is never limited by a junior one.</p>
 *
 * <p>Permanent punishments are only allowed when the {@code permanent} bucket
 * is present — a rank that may ban for up to 30 days may not issue a permanent
 * ban.</p>
 */
public class RankService {

    /** Prefix of every duration-bucket permission node. */
    public static final String RANK_DURATION_PREFIX = "controlbans.rank.duration.";

    /** Grants unlimited punishment power (and permanent punishments). */
    public static final String UNLIMITED_PERMISSION = "controlbans.rank.unlimited";

    private static final String PERMANENT_BUCKET = "permanent";

    private final ControlBansPlugin plugin;

    public RankService(ControlBansPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * The limit that applies to a punishment type.
     *
     * @param maxSeconds      the longest duration in seconds; {@code -1} means unlimited
     * @param allowsPermanent whether permanent punishments may be issued
     */
    public record Limit(long maxSeconds, boolean allowsPermanent) {

        public static Limit unlimited() {
            return new Limit(-1L, true);
        }

        /**
         * Whether a punishment of the given length may be issued.
         * A duration of {@code 0} or less means "permanent".
         */
        public boolean permits(long seconds) {
            if (seconds <= 0) {
                return allowsPermanent;
            }
            return maxSeconds < 0 || seconds <= maxSeconds;
        }

        /** {@code true} when nothing is restricted at all. */
        public boolean isUnlimited() {
            return maxSeconds < 0 && allowsPermanent;
        }
    }

    /**
     * The permission family a punishment type belongs to.
     * {@code TEMPBAN} and {@code IPBAN} all share the {@code ban} family, so
     * one limit covers every flavour of the same punishment.
     */
    public static String family(PunishmentType type) {
        if (type == null) return "unknown";
        if (type.isBan()) return "ban";
        if (type.isVoiceMute()) return "voicemute";
        if (type.isAnyMute()) return "mute";
        if (type == PunishmentType.WARN) return "warn";
        if (type == PunishmentType.KICK) return "kick";
        return "unknown";
    }

    /**
     * Whether a punishment type is bound by a duration limit at all.
     * Warnings and kicks are instantaneous, so a rank limit never applies
     * to them.
     */
    public static boolean isDurationLimited(PunishmentType type) {
        if (type == null) return false;
        return type != PunishmentType.WARN && type != PunishmentType.KICK;
    }

    /**
     * Resolves the limit for the given staff member and punishment type.
     *
     * <p>Console and command blocks are never limited — they are the server
     * operator. Staff members with {@code controlbans.admin} or
     * {@code controlbans.rank.unlimited} are never limited either.</p>
     */
    public Limit limitFor(CommandSender staff, PunishmentType type) {
        if (staff == null) return Limit.unlimited();
        if (!(staff instanceof Player)) return Limit.unlimited();
        if (!plugin.getConfigManager().isRankEnabled()) return Limit.unlimited();
        if (staff.hasPermission("controlbans.admin") || staff.hasPermission(UNLIMITED_PERMISSION)) {
            return Limit.unlimited();
        }

        String family = family(type);
        long maxSeconds = -1L;
        boolean allowsPermanent = false;
        boolean foundBucket = false;

        String prefix = RANK_DURATION_PREFIX + family + ".";
        for (PermissionAttachmentInfo info : staff.getEffectivePermissions()) {
            if (!info.getValue()) continue;
            String node = info.getPermission();
            if (node == null || !node.startsWith(prefix)) continue;
            String bucket = node.substring(prefix.length()).trim().toLowerCase(Locale.ROOT);
            if (bucket.isEmpty()) continue;
            if (PERMANENT_BUCKET.equals(bucket)) {
                // The permanent bucket is the largest one: it allows permanent
                // punishments and, because a permanent ban outranks every
                // temporary one, it leaves the duration unbounded as well.
                allowsPermanent = true;
                maxSeconds = -1L;
                foundBucket = true;
                continue;
            }
            long seconds;
            try {
                seconds = TimeUtil.parseDuration(bucket);
            } catch (Exception ignored) {
                // A bucket that cannot be parsed is ignored completely — it
                // must NOT count as "a bucket was found", otherwise a typo
                // would silently lift the limit instead of lowering it.
                plugin.getLogger().fine("[Rank] Ignoring unknown duration bucket '" + bucket + "' in permission " + node);
                continue;
            }
            foundBucket = true;
            // The permanent bucket always wins: the result must not depend on
            // the order in which the permission nodes happen to be listed.
            if (!allowsPermanent && (maxSeconds < 0 || seconds > maxSeconds)) {
                maxSeconds = seconds;
            }
        }

        if (!foundBucket) {
            // No usable rank node at all — fall back to the configured default.
            int defaultDays = plugin.getConfigManager().getRankDefaultCapDays();
            if (defaultDays <= 0) {
                // 0 = no cap, which keeps existing installations working.
                return Limit.unlimited();
            }
            long defaultSeconds = defaultDays * 24L * 60L * 60L;
            return new Limit(defaultSeconds, false);
        }

        return new Limit(maxSeconds, allowsPermanent);
    }

    /**
     * A short, human readable description of the limit, used in tooltips.
     * Returns {@code null} when the limit does not restrict anything.
     */
    public String describeLimit(Limit limit) {
        if (limit == null || limit.isUnlimited()) return null;
        if (limit.maxSeconds() < 0) {
            return limit.allowsPermanent() ? null : "permanent punishments only";
        }
        String duration = TimeUtil.formatDuration(limit.maxSeconds());
        return limit.allowsPermanent() ? duration + " / permanent" : duration;
    }

    /**
     * The staff member's primary group from LuckPerms, when LuckPerms is
     * installed. Purely cosmetic — used as a label in the punish menu.
     *
     * @return the group name, or an empty string when it cannot be resolved
     */
    public String rankName(CommandSender staff) {
        if (staff == null) return "";
        if (!plugin.getConfigManager().isRankDisplayEnabled()) return "";
        if (!(staff instanceof Player player)) return "";

        try {
            Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider");
            Object api = providerClass.getMethod("get").invoke(null);
            if (api == null) return "";
            Object userManager = api.getClass().getMethod("getUserManager").invoke(api);
            Object user = userManager.getClass()
                    .getMethod("getUser", java.util.UUID.class)
                    .invoke(userManager, player.getUniqueId());
            if (user == null) return "";
            Method getPrimaryGroup = user.getClass().getMethod("getPrimaryGroup");
            Object group = getPrimaryGroup.invoke(user);
            return group != null ? String.valueOf(group) : "";
        } catch (ClassNotFoundException ignored) {
            // LuckPerms is not installed — that is fine.
            return "";
        } catch (Throwable t) {
            plugin.getLogger().fine("[Rank] Could not resolve the LuckPerms rank: " + t);
            return "";
        }
    }

    /** The rank name rendered with the theme's muted colour, or an empty component. */
    public Optional<Component> rankLabel(CommandSender staff) {
        String rank = rankName(staff);
        if (rank.isBlank()) return Optional.empty();
        return Optional.of(Component.text(rank));
    }
}
