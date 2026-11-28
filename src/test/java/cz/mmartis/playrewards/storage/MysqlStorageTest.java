package cz.mmartis.playrewards.storage;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The storage contract against a real MySQL. Runs only when PLAYREWARDS_TEST_MYSQL holds a JDBC URL of a database
 * it may wipe, e.g. jdbc:mysql://127.0.0.1:3306/playrewards_test?createDatabaseIfNotExist=true (user from
 * PLAYREWARDS_TEST_MYSQL_USER, default root; password from PLAYREWARDS_TEST_MYSQL_PASSWORD, default empty).
 * Without it every test here is reported as skipped.
 */
class MysqlStorageTest extends StorageContractTest {

    private static final String URL = System.getenv("PLAYREWARDS_TEST_MYSQL");
    private static final String USER = System.getenv().getOrDefault("PLAYREWARDS_TEST_MYSQL_USER", "root");
    private static final String PASSWORD = System.getenv().getOrDefault("PLAYREWARDS_TEST_MYSQL_PASSWORD", "");

    private boolean wiped; // JUnit makes a new instance per test: every test starts on empty tables

    @Override
    protected Storage open() throws SQLException {
        Assumptions.assumeTrue(URL != null, "PLAYREWARDS_TEST_MYSQL not set");
        if (!wiped) {
            execute("DROP TABLE IF EXISTS players, players_away, claimed_milestones, schema_version");
            wiped = true;
        }
        return Storage.mysql(URL, USER, PASSWORD, LOGGER);
    }

    @Override
    protected void execute(String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    void newerSchemaIsRefusedWithAReadableMessage() throws SQLException {
        execute("INSERT INTO schema_version (version) VALUES (99)");
        SQLException error = assertThrows(SQLException.class, this::second);
        assertTrue(error.getMessage().contains("Update the plugin"), error.getMessage());
    }
}
