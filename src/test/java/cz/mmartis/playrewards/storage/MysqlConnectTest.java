package cz.mmartis.playrewards.storage;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs no MySQL server: what happens when there is none. */
class MysqlConnectTest {

    @Test
    void unreachableServerFailsFastWithAReadableMessage() { // edge 6: the plugin disables itself with this message
        SQLException error = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertThrows(SQLException.class,
                () -> Storage.mysql("jdbc:mysql://127.0.0.1:1/playrewards", "root", "hunter2", Logger.getLogger("test"))));
        assertTrue(error.getMessage().contains("127.0.0.1:1/playrewards"), error.getMessage());
        assertTrue(error.getMessage().contains("storage.mysql"), error.getMessage());
        assertFalse(error.getMessage().contains("hunter2"), error.getMessage());
    }
}
