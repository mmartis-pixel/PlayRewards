package cz.mmartis.playrewards.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A database that cannot be reached at all (like a stopped MySQL): one warning, nothing lost, one note when back. */
class StorageOutageTest {

    @TempDir
    Path dir;

    private final List<LogRecord> logged = new ArrayList<>();
    private final Logger logger = Logger.getAnonymousLogger();
    private volatile boolean down;
    private int borrows;
    private Storage storage;

    @AfterEach
    void close() {
        storage.close();
    }

    @Test
    void outageIsReportedOnceAndTheTimeIsSavedWhenTheDatabaseIsBack() throws SQLException {
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logged.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data.db"));
        storage = Storage.open(Dialect.SQLITE, logger, () -> new Storage.Source() {
            @Override
            public Connection borrow() throws SQLException {
                borrows++;
                if (down) {
                    throw new SQLException("Connection refused");
                }
                return connection;
            }

            @Override
            public void giveBack(Connection c) {
            }

            @Override
            public void close() throws SQLException {
                connection.close();
            }
        });
        UUID alice = UUID.randomUUID();
        storage.load(alice, "Alice", Instant.EPOCH).join();
        logged.clear();

        down = true;
        storage.probeIntervalNanos = Long.MAX_VALUE / 2; // no second attempt during this test's outage
        int before = borrows;
        for (int i = 0; i < 3; i++) {
            assertThrows(CompletionException.class, () -> storage.addPlaytime(alice, 10).join());
            assertThrows(CompletionException.class, () -> storage.top(10).join());
        }
        assertTrue(storage.unavailable());
        assertEquals(1, borrows - before, "during an outage the database is asked once per probe interval");
        assertEquals(1, logged.size(), logged.stream().map(LogRecord::getMessage).toList().toString());
        assertEquals(Level.WARNING, logged.getFirst().getLevel());
        assertTrue(logged.getFirst().getMessage().contains("Connection refused"), logged.getFirst().getMessage());

        down = false;
        storage.probeIntervalNanos = 0;
        assertEquals(30, storage.load(alice, "Alice", Instant.EPOCH).join().playtime());
        assertFalse(storage.unavailable());
        assertEquals(2, logged.size());
        assertEquals(Level.INFO, logged.get(1).getLevel());
        storage.close();
        try (Connection check = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data.db"));
             var row = check.createStatement().executeQuery("SELECT playtime_seconds FROM players")) {
            row.next();
            assertEquals(30, row.getLong(1)); // written, not only remembered
        }
    }
}
