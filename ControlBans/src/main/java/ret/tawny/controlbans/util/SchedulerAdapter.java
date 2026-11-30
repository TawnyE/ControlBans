package ret.tawny.controlbans.util;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import ret.tawny.controlbans.ControlBansPlugin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public class SchedulerAdapter {

    private final JavaPlugin plugin;
    private final boolean isFolia;
    private final Executor syncExecutor;

    public SchedulerAdapter(ControlBansPlugin plugin) {
        this.plugin = plugin;
        this.isFolia = isFolia();
        this.syncExecutor = command -> runTask(command);
    }

    private boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Whether this server is running Folia's regionized scheduler. */
    public boolean isFoliaServer() {
        return isFolia;
    }

    public void runTask(Runnable task) {
        if (!isFolia && Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }

        if (isFolia) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, task);
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public void runTaskLater(Runnable task, long delayTicks) {
        if (isFolia) {
            Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> task.run(), delayTicks);
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
        }
    }

    public void runTaskTimer(Runnable task, long delayTicks, long periodTicks) {
        if (isFolia) {
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> task.run(), delayTicks, periodTicks);
        } else {
            Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
        }
    }

    public void runTaskLaterAsync(Runnable task, long delayTicks) {
        if (isFolia) {
            // Elite: on Folia, GlobalRegionScheduler is NOT async — use AsyncScheduler for true async delay
            Bukkit.getAsyncScheduler().runDelayed(plugin, t -> task.run(), delayTicks * 50, TimeUnit.MILLISECONDS);
        } else {
            Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, task, delayTicks);
        }
    }

    public void runTaskForPlayer(Player player, Runnable task) {
        if (player == null) {
            runTask(task);
            return;
        }

        if (!isFolia && Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }

        if (isFolia) {
            player.getScheduler().execute(plugin, task, null, 1L);
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** Schedules work on {@code player}'s region and supplies the live player. */
    public void runTaskForPlayer(Player player, Consumer<Player> task) {
        if (player == null) {
            runTask(() -> task.accept(null));
            return;
        }
        runTaskForPlayer(player, () -> task.accept(player));
    }

    /**
     * Schedules work on the region that owns the currently online player with
     * {@code playerUuid}. The live player handle is looked up on the global
     * region and is not retained by database callbacks.
     */
    public CompletableFuture<Void> runTaskForPlayer(UUID playerUuid, Runnable task) {
        if (playerUuid == null || task == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID and task are required"));
        }

        return callSyncForPlayer(playerUuid, (Player ignored) -> {
            task.run();
            return null;
        });
    }

    /**
     * Variant of {@link #runTaskForPlayer(UUID, Runnable)} that supplies the
     * live player to work that must run in that player's entity region.
     */
    public CompletableFuture<Void> runTaskForPlayer(UUID playerUuid, Consumer<Player> task) {
        if (playerUuid == null || task == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID and task are required"));
        }

        return callSyncForPlayer(playerUuid, (Player player) -> {
            task.accept(player);
            return null;
        });
    }

    /**
     * Schedules work on the region that owns {@code player}.
     *
     * <p>Unlike {@link #callSync(Supplier)}, this method never falls back to
     * the global region on Folia. If the player retires before the task runs,
     * the returned future completes exceptionally instead of remaining
     * pending forever.</p>
     */
    public <T> CompletableFuture<T> callSyncForPlayer(Player player, Supplier<T> supplier) {
        if (player == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player is required"));
        }
        if (supplier == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Supplier is required"));
        }

        CompletableFuture<T> future = new CompletableFuture<>();
        if (!isFolia && Bukkit.isPrimaryThread()) {
            completeSync(future, supplier);
            return future;
        }

        if (isFolia) {
            try {
                boolean scheduled = player.getScheduler().execute(plugin,
                        () -> completeSync(future, supplier),
                        () -> future.completeExceptionally(
                                new IllegalStateException("Player left before the scheduled task could run")),
                        1L);
                if (!scheduled) {
                    future.completeExceptionally(
                            new IllegalStateException("Player scheduler was retired before the task could be scheduled"));
                }
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        } else {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> completeSync(future, supplier));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        }
        return future;
    }

    /**
     * Schedules work on the region that owns the currently online player with
     * {@code playerUuid}. If the player is offline, the returned future
     * completes with {@code null}; if the player retires before the task can
     * run, it completes exceptionally.
     */
    public <T> CompletableFuture<T> callSyncForPlayer(UUID playerUuid, Supplier<T> supplier) {
        if (playerUuid == null || supplier == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID and supplier are required"));
        }

        return callSync(() -> Bukkit.getPlayer(playerUuid)).thenCompose(player -> {
            if (player == null) {
                return CompletableFuture.completedFuture(null);
            }
            return callSyncForPlayer(player, supplier);
        });
    }

    /**
     * Variant of {@link #callSyncForPlayer(UUID, Supplier)} that supplies the
     * live player to work that must run in that player's entity region.
     */
    public <T> CompletableFuture<T> callSyncForPlayer(UUID playerUuid, Function<Player, T> task) {
        if (playerUuid == null || task == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Player UUID and task are required"));
        }

        return callSync(() -> Bukkit.getPlayer(playerUuid)).thenCompose(player -> {
            if (player == null) {
                return CompletableFuture.completedFuture(null);
            }
            return callSyncForPlayer(player, () -> task.apply(player));
        });
    }

    /** Schedules delayed work on the region that owns {@code player}. */
    public void runTaskLaterForPlayer(Player player, Runnable task, long delayTicks) {
        if (player == null) {
            runTaskLater(task, delayTicks);
            return;
        }

        if (isFolia) {
            player.getScheduler().runDelayed(plugin, scheduled -> task.run(), null, delayTicks);
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
        }
    }

    public void runTaskAsynchronously(Runnable task) {
        runTaskAsyncNow(task);
    }

    /**
     * Runs a bounded unit of work on the server's asynchronous scheduler and
     * exposes its result as a future. This is the only asynchronous entry
     * point used for runtime configuration/file I/O, so such work never runs
     * on a command, region, or global tick thread.
     */
    public <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        if (supplier == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Supplier is required"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            runTaskAsynchronously(() -> completeSync(future, supplier));
        } catch (Throwable throwable) {
            future.completeExceptionally(throwable);
        }
        return future;
    }

    public void runTaskAsyncNow(Runnable task) {
        if (isFolia) {
            Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run());
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }
    }

    public void runTaskTimerAsync(Runnable task, long delayTicks, long periodTicks) {
        if (isFolia) {
            Bukkit.getAsyncScheduler().runAtFixedRate(plugin, t -> task.run(), delayTicks * 50, periodTicks * 50, TimeUnit.MILLISECONDS);
        } else {
            Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, task, delayTicks, periodTicks);
        }
    }

    public <T> CompletableFuture<T> callSync(Supplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            runTask(() -> completeSync(future, supplier));
        } catch (Throwable t) {
            // Plugin disabled / scheduler shut down — runTask above threw before
            // scheduling, so complete exceptionally instead of hanging forever.
            future.completeExceptionally(t);
        }
        return future;
    }

    private static <T> void completeSync(CompletableFuture<T> future, Supplier<T> supplier) {
        try {
            future.complete(supplier.get());
        } catch (Throwable throwable) {
            future.completeExceptionally(throwable);
        }
    }

    public CompletableFuture<Void> runSync(Runnable runnable) {
        return callSync(() -> {
            runnable.run();
            return null;
        });
    }

    public Executor syncExecutor() {
        return syncExecutor;
    }
}