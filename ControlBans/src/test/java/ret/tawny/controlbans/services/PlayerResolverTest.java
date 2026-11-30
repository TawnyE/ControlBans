package ret.tawny.controlbans.services;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.storage.StorageInterface;
import ret.tawny.controlbans.util.SchedulerAdapter;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlayerResolverTest {

    private StorageInterface storage;
    private CacheService cacheService;
    private SchedulerAdapter scheduler;
    private PlayerResolver resolver;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        storage = mock(StorageInterface.class);
        cacheService = mock(CacheService.class);
        scheduler = mock(SchedulerAdapter.class);
        ConfigManager configManager = mock(ConfigManager.class);

        when(plugin.getSchedulerAdapter()).thenReturn(scheduler);
        when(plugin.getConfigManager()).thenReturn(configManager);
        when(configManager.getPlayerLookupTTL()).thenReturn(60L);
        when(scheduler.callSync(any())).thenReturn(CompletableFuture.completedFuture(null));
        when(cacheService.getOrCache(anyString(), any(), anyLong())).thenAnswer(invocation -> {
            CacheService.CacheLoader<?> loader = invocation.getArgument(1);
            @SuppressWarnings("unchecked")
            CompletableFuture<Object> result = (CompletableFuture<Object>) loader.load();
            return result;
        });

        resolver = new PlayerResolver(plugin, storage, cacheService);
    }

    @Test
    void mojangLookupPoolHasBoundedWorkersAndQueue() throws Exception {
        Field field = PlayerResolver.class.getDeclaredField("MOJANG_LOOKUP");
        field.setAccessible(true);
        ThreadPoolExecutor executor = (ThreadPoolExecutor) field.get(null);

        assertEquals(4, executor.getMaximumPoolSize());
        assertEquals(4, executor.getCorePoolSize());
        assertEquals(64, executor.getQueue().remainingCapacity());
        assertEquals(64, ((ArrayBlockingQueue<?>) executor.getQueue()).remainingCapacity());
    }

    @Test
    void storedPlayerLookupIsCaseInsensitive() {
        UUID expected = UUID.randomUUID();
        when(storage.getUuidByNameIgnoreCase("nOtCh")).thenReturn(CompletableFuture.completedFuture(expected));

        UUID resolved = resolver.getPlayerUuid("nOtCh").join();

        assertEquals(expected, resolved);
        verify(storage).getUuidByNameIgnoreCase("nOtCh");
        verify(storage, never()).getUuidByName(anyString());
    }

    @Test
    void onlineAddressIsReadInsideThePlayersEntityRegion() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getAddress()).thenReturn(new InetSocketAddress("203.0.113.25", 51234));
        when(scheduler.callSync(any())).thenReturn(CompletableFuture.completedFuture(player));
        when(scheduler.callSyncForPlayer(eq(player), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            Supplier<String> supplier = (Supplier<String>) invocation.getArgument(1);
            return CompletableFuture.completedFuture(supplier.get());
        });

        String address = resolver.getPlayerIp(uuid).join();

        assertEquals("203.0.113.25", address);
        verify(scheduler).callSyncForPlayer(eq(player), any());
    }
}
