package cz.mmartis.playrewards.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteStorageTest extends StorageContractTest {

    @TempDir
    Path dir;

    @Override
    protected Storage open() throws SQLException {
        return Storage.sqlite(dir.resolve("data.db"), LOGGER);
    }

    @Override
    protected void execute(String statement) throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data.db"));
             Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    private int schemaRows() throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data.db"));
             Statement st = c.createStatement();
             ResultSet row = st.executeQuery("SELECT COUNT(*), MAX(version) FROM schema_version")) {
            row.next();
            assertEquals(1, row.getInt(2));
            return row.getInt(1);
        }
    }

    @Test
    void schemaVersionIsRecordedOnce() throws SQLException {
        assertEquals(1, schemaRows());
        second(); // opening again migrates nothing
        assertEquals(1, schemaRows());
    }

    @Test
    void newerSchemaIsRefusedWithAReadableMessage() throws SQLException {
        execute("INSERT INTO schema_version (version) VALUES (99)");
        SQLException error = assertThrows(SQLException.class, this::second);
        assertTrue(error.getMessage().contains("Update the plugin"), error.getMessage());
    }

    @Test
    void unusableFileFailsToOpen() throws Exception { // edge 6 for SQLite: the plugin disables itself with this message
        Path folderInTheWay = Files.createDirectory(dir.resolve("blocked.db"));
        assertThrows(SQLException.class, () -> Storage.sqlite(folderInTheWay, LOGGER));
    }

    @Test
    void loadIncludesPlaytimeThatIsStillWaitingForARetry() throws SQLException {
        load(alice, "Alice");
        storage.addPlaytime(alice, 40).join();
        execute("CREATE TRIGGER no_updates BEFORE UPDATE OF playtime_seconds ON players BEGIN SELECT RAISE(ABORT, 'test'); END");
        assertThrows(CompletionException.class, () -> storage.addPlaytime(alice, 20).join());
        assertEquals(60, load(alice, "Alice").playtime()); // the player must not lose those 20 s on rejoin
        execute("DROP TRIGGER no_updates");
        storage.top(1).join(); // any query retries first
        storage.close();
        storage = open();
        assertEquals(60, load(alice, "Alice").playtime());
    }
}
