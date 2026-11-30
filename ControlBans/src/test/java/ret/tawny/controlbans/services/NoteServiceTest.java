package ret.tawny.controlbans.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;
import ret.tawny.controlbans.storage.StorageInterface;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NoteServiceTest {

    @TempDir
    Path dataFolder;

    private ConfigManager config;
    private StorageInterface storage;
    private NoteService service;

    @BeforeEach
    void setUp() {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        config = mock(ConfigManager.class);
        storage = mock(StorageInterface.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getConfigManager()).thenReturn(config);
        when(plugin.getStorage()).thenReturn(storage);
        when(config.isNotesEnabled()).thenReturn(true);
        when(config.getNotesMaxPerPlayer()).thenReturn(50);
        service = new NoteService(plugin);
    }

    @Test
    void disabledNotesAreRejectedBeforeStorageAccess() {
        when(config.isNotesEnabled()).thenReturn(false);

        CompletableFuture<Void> result = service.addNote(UUID.randomUUID(), "Staff", "note");

        CompletionException error = assertThrows(CompletionException.class, result::join);
        assertTrue(error.getMessage().contains("notes-disabled"));
        verify(storage, never()).getNotes(any());
        verify(storage, never()).addNote(any(), anyString(), anyString(), anyLong());
    }

    @Test
    void configuredLimitIsEnforced() {
        UUID target = UUID.randomUUID();
        when(config.getNotesMaxPerPlayer()).thenReturn(1);
        when(storage.getNotes(target)).thenReturn(CompletableFuture.completedFuture(
                List.of(new NoteService.PlayerNote("Staff", "existing", 1L))));

        CompletableFuture<Void> result = service.addNote(target, "Staff", "new");

        CompletionException error = assertThrows(CompletionException.class, result::join);
        assertTrue(error.getMessage().contains("notes-limit"));
        verify(storage, never()).addNote(any(), anyString(), anyString(), anyLong());
    }
}
