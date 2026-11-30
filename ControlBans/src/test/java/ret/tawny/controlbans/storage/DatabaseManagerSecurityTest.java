package ret.tawny.controlbans.storage;

import com.zaxxer.hikari.HikariConfig;
import org.junit.jupiter.api.Test;
import ret.tawny.controlbans.ControlBansPlugin;
import ret.tawny.controlbans.config.ConfigManager;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatabaseManagerSecurityTest {

    @Test
    void mysqlJdbcUrlHonoursSslConfiguration() throws Exception {
        ControlBansPlugin plugin = mock(ControlBansPlugin.class);
        ConfigManager config = mock(ConfigManager.class);
        when(config.getDatabaseHost()).thenReturn("db.example");
        when(config.getDatabasePort()).thenReturn(3306);
        when(config.getDatabaseName()).thenReturn("moderation");
        when(config.getDatabaseUsername()).thenReturn("staff");
        when(config.getDatabasePassword()).thenReturn("secret");
        when(config.isDatabaseSslEnabled()).thenReturn(true);
        when(config.isDatabaseCertificateVerificationEnabled()).thenReturn(false);
        DatabaseManager manager = new DatabaseManager(plugin, config);
        HikariConfig hikari = new HikariConfig();

        Method method = DatabaseManager.class.getDeclaredMethod("setupMysqlDataSource", HikariConfig.class);
        method.setAccessible(true);
        method.invoke(manager, hikari);

        String url = hikari.getJdbcUrl();
        assertTrue(url.contains("useSSL=true"));
        assertTrue(url.contains("requireSSL=true"));
        assertTrue(url.contains("verifyServerCertificate=false"));
    }
}
