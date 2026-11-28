package cz.mmartis.playrewards.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Player data in SQL. Every query runs on one storage thread, in the order the calls were made: a quit's save
 * always runs before the next join's load, and nothing ever blocks the server thread. Results are futures completed
 * on the storage thread; callers hop back to the main thread themselves.
 * <p>
 * Playtime is only ever written as an increment and claims are atomic in SQL, so a double click (or a second server
 * on the same database) can never claim twice or overwrite another server's time.
 */
public final class Storage {

    public record PlayerData(long playtime, int streak, LocalDate lastDaily, Set<String> milestones) {
    }

    public record Found(UUID uuid, String name, long playtime) {
    }

    public record TopEntry(UUID uuid, String name, long playtime) {
    }

    /** Index i upgrades the schema from version i to i + 1. Never edit a released step: add a new one. */
    private static final List<List<String>> MIGRATIONS = List.of(List.of(
            """
            CREATE TABLE players (
                uuid CHAR(36) NOT NULL PRIMARY KEY,
                name VARCHAR(32) NOT NULL,
                playtime_seconds BIGINT NOT NULL DEFAULT 0,
                streak INT NOT NULL DEFAULT 0,
                last_daily_date CHAR(10),
                last_seen BIGINT NOT NULL)""",
            """
            CREATE TABLE claimed_milestones (
                uuid CHAR(36) NOT NULL,
                milestone_id VARCHAR(64) NOT NULL,
                claimed_at BIGINT NOT NULL,
                PRIMARY KEY (uuid, milestone_id))"""));

    private static final long CLOSE_WAIT_SECONDS = 10;
    private static final long MYSQL_CONNECT_TIMEOUT_MS = 5000;

    @FunctionalInterface
    private interface Query<T> {
        T run(Connection connection) throws SQLException;
    }

    /** Where the connection for one query comes from: SQLite's single connection, or the MySQL pool. */
    interface Source {
        Connection borrow() throws SQLException;

        /** Gives the connection back after the query; never throws. */
        void giveBack(Connection connection);

        /** During an outage: whether the database answers again, checked without the pool (which warns loudly). */
        default void probe() throws SQLException {
        }

        void close() throws SQLException;
    }

    /** Thrown into the futures of calls made after {@link #close()}. */
    private static final class ClosedException extends SQLException {
        ClosedException() {
            super("storage is closed");
        }
    }

    private final Dialect dialect;
    private final Logger logger;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "PlayRewards-Storage");
        thread.setDaemon(true); // a hung query must not keep the server from stopping
        return thread;
    });

    // storage thread only (and close() once that thread has ended)
    private Source source;
    /** No connection could be had: reported once, the next successful connection reports the end. */
    private volatile boolean unavailable;
    /** During an outage the database is asked at most this often; queries in between fail at once. */
    volatile long probeIntervalNanos = TimeUnit.SECONDS.toNanos(10);
    private long lastAttempt;
    private long lastReport;
    private static final long OUTAGE_REMINDER_NANOS = TimeUnit.MINUTES.toNanos(5);
    private String outage;
    /** Playtime increments not written yet: kept here until a write succeeds, retried before every query. */
    private final Map<UUID, Long> unsaved = new LinkedHashMap<>();

    private Storage(Dialect dialect, Logger logger) {
        this.dialect = dialect;
        this.logger = logger;
    }

    /**
     * Opens the SQLite file (created if missing) and brings its schema up to date. Blocks until done, for onEnable.
     *
     * @throws SQLException with a message an admin can act on
     */
    public static Storage sqlite(Path file, Logger logger) throws SQLException {
        return open(Dialect.SQLITE, logger, () -> {
            try {
                Class.forName("org.sqlite.JDBC"); // the driver is bundled with Paper; loading registers it
            } catch (ClassNotFoundException e) {
                throw new SQLException("SQLite driver not found", e);
            }
            Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA busy_timeout = 5000"); // wait for another connection's write
            } catch (SQLException e) {
                connection.close();
                throw e;
            }
            return new Source() { // one connection for everything: SQLite allows one writer anyway
                @Override
                public Connection borrow() {
                    return connection;
                }

                @Override
                public void giveBack(Connection c) {
                }

                @Override
                public void close() throws SQLException {
                    connection.close();
                }
            };
        });
    }

    /**
     * Connects to MySQL through a small HikariCP pool and brings the schema up to date. Blocks until done (at most a
     * few seconds when the server does not answer), for onEnable. The password never appears in a message.
     *
     * @param url jdbc:mysql://host:port/database
     * @throws SQLException with a message an admin can act on
     */
    public static Storage mysql(String url, String username, String password, Logger logger) throws SQLException {
        return open(Dialect.MYSQL, logger, () -> {
            HikariConfig config = new HikariConfig();
            config.setPoolName("PlayRewards");
            config.setDriverClassName("com.mysql.cj.jdbc.Driver"); // bundled with Paper
            config.setJdbcUrl(url);
            config.setUsername(username);
            config.setPassword(password);
            config.setMaximumPoolSize(2); // one storage thread; the second covers a connection being replaced
            // no idle connections kept ready: while MySQL is down the pool does not retry (and warn) every minute
            config.setMinimumIdle(0);
            config.setConnectionTimeout(MYSQL_CONNECT_TIMEOUT_MS); // a dead server fails a query, not the queue for 30 s
            HikariDataSource pool;
            try {
                pool = new HikariDataSource(config); // connects once now: a wrong address fails here
            } catch (RuntimeException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                throw new SQLException("Could not connect to MySQL at " + url.replaceFirst("^jdbc:mysql://", "")
                        + " as " + username + " (check storage.mysql in config.yml): " + cause.getMessage(), e);
            }
            return new Source() {
                @Override
                public Connection borrow() throws SQLException {
                    return pool.getConnection();
                }

                @Override
                public void giveBack(Connection c) {
                    try {
                        c.close(); // back into the pool
                    } catch (SQLException ignored) {
                        // the pool replaces a broken connection by itself
                    }
                }

                @Override
                public void probe() throws SQLException {
                    Properties login = new Properties();
                    login.setProperty("user", username);
                    login.setProperty("password", password);
                    login.setProperty("connectTimeout", String.valueOf(MYSQL_CONNECT_TIMEOUT_MS));
                    DriverManager.getConnection(url, login).close();
                }

                @Override
                public void close() {
                    pool.close();
                }
            };
        });
    }

    @FunctionalInterface
    interface Opener {
        Source open() throws SQLException;
    }

    static Storage open(Dialect dialect, Logger logger, Opener opener) throws SQLException {
        Storage storage = new Storage(dialect, logger);
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    storage.source = opener.open();
                    Connection c = storage.source.borrow();
                    try {
                        storage.migrate(c);
                    } finally {
                        storage.source.giveBack(c);
                    }
                } catch (SQLException e) {
                    throw new CompletionException(e);
                }
            }, storage.executor).join();
        } catch (CompletionException e) {
            storage.close();
            throw e.getCause() instanceof SQLException sql ? sql : new SQLException(e.getCause());
        }
        return storage;
    }

    // --- queries ---

    /** Creates the row of a new player, updates name and last seen of a known one, and returns the stored data. */
    public CompletableFuture<PlayerData> load(UUID uuid, String name, Instant now) {
        return submit(c -> {
            update(c, dialect.upsertPlayer, uuid.toString(), name, now.toEpochMilli());
            long playtime;
            int streak;
            String lastDaily;
            try (PreparedStatement select = prepare(c,
                    "SELECT playtime_seconds, streak, last_daily_date FROM players WHERE uuid = ?", uuid.toString());
                 ResultSet row = select.executeQuery()) {
                row.next();
                playtime = row.getLong(1);
                streak = row.getInt(2);
                lastDaily = row.getString(3);
            }
            Set<String> milestones = new HashSet<>();
            try (PreparedStatement select = prepare(c,
                    "SELECT milestone_id FROM claimed_milestones WHERE uuid = ?", uuid.toString());
                 ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    milestones.add(rows.getString(1));
                }
            }
            // time still waiting for a retry belongs to the player, or a rejoin would show (and later save) too little
            return new PlayerData(playtime + unsaved.getOrDefault(uuid, 0L), streak,
                    lastDaily == null ? null : LocalDate.parse(lastDaily), Set.copyOf(milestones));
        });
    }

    /**
     * Adds to the stored playtime. The time is kept in memory first, so a failed write, or a database that does not
     * answer at all, loses nothing: it is retried before the next query (and at close).
     */
    public CompletableFuture<Void> addPlaytime(UUID uuid, long seconds) {
        if (seconds == 0) {
            return this.<Void>submit(c -> null);
        }
        return this.<Void>submit(() -> unsaved.merge(uuid, seconds, Long::sum), c -> {
            SQLException failed = retryUnsaved(c); // the queue's retry ran just before; this reports its outcome
            if (failed != null) {
                throw failed;
            }
            return null;
        }).whenComplete((ignored, error) -> {
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause != null && !(cause instanceof ClosedException) && !unavailable) { // an outage is reported once
                logger.warning("Could not save " + seconds + " s of playtime for " + uuid + ", will retry: "
                        + cause.getMessage());
            }
        });
    }

    /** @return true when this call claimed today's reward; false when it was already claimed today (or later) */
    public CompletableFuture<Boolean> claimDaily(UUID uuid, LocalDate today, int streak) {
        String day = today.toString(); // YYYY-MM-DD sorts like the dates
        return submit(c -> update(c, "UPDATE players SET last_daily_date = ?, streak = ?"
                + " WHERE uuid = ? AND (last_daily_date IS NULL OR last_daily_date < ?)", day, streak, uuid.toString(), day) == 1);
    }

    /** @return true when this call claimed the milestone; false when it was claimed before */
    public CompletableFuture<Boolean> claimMilestone(UUID uuid, String milestoneId, Instant now) {
        return submit(c -> update(c, dialect.insertMilestone, uuid.toString(), milestoneId, now.toEpochMilli()) == 1);
    }

    /** A player by name, case-insensitive; when two players had the name, the one seen last. */
    public CompletableFuture<Optional<Found>> find(String name) {
        return submit(c -> {
            try (PreparedStatement select = prepare(c, "SELECT uuid, name, playtime_seconds FROM players"
                    + " WHERE LOWER(name) = LOWER(?) ORDER BY last_seen DESC LIMIT 1", name);
                 ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    return Optional.empty();
                }
                UUID uuid = UUID.fromString(row.getString(1));
                return Optional.of(new Found(uuid, row.getString(2), row.getLong(3) + unsaved.getOrDefault(uuid, 0L)));
            }
        });
    }

    /** Most playtime first; players with no playtime are left out. */
    public CompletableFuture<List<TopEntry>> top(int limit) {
        return submit(c -> {
            // ponytail: full scan without an index, fine for tens of thousands of players every few minutes
            try (PreparedStatement select = prepare(c, "SELECT uuid, name, playtime_seconds FROM players"
                    + " WHERE playtime_seconds > 0 ORDER BY playtime_seconds DESC, name LIMIT ?", limit);
                 ResultSet rows = select.executeQuery()) {
                List<TopEntry> top = new ArrayList<>();
                while (rows.next()) {
                    top.add(new TopEntry(UUID.fromString(rows.getString(1)), rows.getString(2), rows.getLong(3)));
                }
                return List.copyOf(top);
            }
        });
    }

    /** Replaces the playtime, including increments still waiting for a retry. */
    public CompletableFuture<Void> setPlaytime(UUID uuid, long seconds) {
        return submit(c -> {
            update(c, "UPDATE players SET playtime_seconds = ? WHERE uuid = ?", seconds, uuid.toString());
            unsaved.remove(uuid);
            return null;
        });
    }

    /** Playtime 0, no streak, no daily claim, no claimed milestones. */
    public CompletableFuture<Void> reset(UUID uuid) {
        return submit(c -> {
            transaction(c, () -> {
                update(c, "UPDATE players SET playtime_seconds = 0, streak = 0, last_daily_date = NULL WHERE uuid = ?",
                        uuid.toString());
                update(c, "DELETE FROM claimed_milestones WHERE uuid = ?", uuid.toString());
            });
            unsaved.remove(uuid);
            return null;
        });
    }

    /**
     * Runs the queued queries (the final saves) for up to 10 seconds, then closes the database.
     * Blocks: for onDisable only. Later calls fail with "storage is closed".
     */
    public void close() {
        executor.shutdown();
        boolean finished;
        try {
            finished = executor.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finished = false;
        }
        if (!finished) {
            logger.severe("Database queries still running after " + CLOSE_WAIT_SECONDS + " s at shutdown: the rest is dropped.");
            executor.shutdownNow();
        }
        if (source == null) {
            return;
        }
        if (finished && !unsaved.isEmpty()) { // the storage thread has ended, so this thread may use the source
            try {
                Connection c = source.borrow();
                try {
                    retryUnsaved(c);
                } finally {
                    source.giveBack(c);
                }
            } catch (SQLException e) {
                // reported just below
            }
        }
        if (!unsaved.isEmpty()) {
            logger.severe("Database unavailable: playtime not saved (seconds by player UUID): " + unsaved);
        }
        try {
            source.close();
        } catch (SQLException e) {
            logger.warning("Could not close the database: " + e.getMessage());
        }
    }

    // --- plumbing ---

    private <T> CompletableFuture<T> submit(Query<T> query) {
        return submit(() -> { }, query);
    }

    /** @param before runs on the storage thread first, even when no connection can be had */
    private <T> CompletableFuture<T> submit(Runnable before, Query<T> query) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                before.run();
                Connection c = null;
                try {
                    c = borrow();
                    retryUnsaved(c);
                    result.complete(query.run(c));
                } catch (SQLException | RuntimeException e) {
                    result.completeExceptionally(e);
                } finally {
                    if (c != null) {
                        source.giveBack(c);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(new ClosedException());
        }
        return result;
    }

    /** True while the database cannot be reached; callers then keep quiet about their own failures. */
    public boolean unavailable() {
        return unavailable;
    }

    /** A connection from the source; reports the start and the end of an outage once each. Storage thread. */
    private Connection borrow() throws SQLException {
        if (unavailable && System.nanoTime() - lastAttempt < probeIntervalNanos) {
            throw new SQLException("the database cannot be reached: " + outage);
        }
        Connection c;
        try {
            if (unavailable) {
                source.probe();
            }
            c = source.borrow();
        } catch (SQLException e) {
            lastAttempt = System.nanoTime();
            if (unavailable) {
                if (lastAttempt - lastReport >= OUTAGE_REMINDER_NANOS) { // quiet, but never silent for long
                    lastReport = lastAttempt;
                    logger.warning("The database still cannot be reached (" + e.getMessage()
                            + "). Playtime is kept in memory.");
                }
            } else {
                outage = e.getMessage();
                lastReport = lastAttempt;
                unavailable = true;
                logger.warning("The database cannot be reached (" + e.getMessage() + "). Playtime is kept in memory"
                        + " and saved when it is back; players who join meanwhile are counted once it is back."
                        + " Retrying quietly, with a reminder every 5 minutes.");
            }
            throw e;
        }
        if (unavailable) {
            unavailable = false;
            logger.info("The database is reachable again; the playtime kept in memory is being saved.");
        }
        return c;
    }

    /** @return the error that stopped the retry, or null when nothing is left unsaved */
    private SQLException retryUnsaved(Connection c) {
        for (Iterator<Map.Entry<UUID, Long>> it = unsaved.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Long> entry = it.next();
            try {
                addNow(c, entry.getKey(), entry.getValue());
                it.remove();
            } catch (SQLException e) {
                return e; // still failing: keep everything for the next query
            }
        }
        return null;
    }

    private static void addNow(Connection c, UUID uuid, long seconds) throws SQLException {
        update(c, "UPDATE players SET playtime_seconds = playtime_seconds + ? WHERE uuid = ?", seconds, uuid.toString());
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... parameters) throws SQLException {
        PreparedStatement statement = c.prepareStatement(sql);
        try {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
        } catch (SQLException e) {
            statement.close();
            throw e;
        }
        return statement;
    }

    private static int update(Connection c, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = prepare(c, sql, parameters)) {
            return statement.executeUpdate();
        }
    }

    @FunctionalInterface
    private interface Work {
        void run() throws SQLException;
    }

    private static void transaction(Connection c, Work work) throws SQLException {
        c.setAutoCommit(false);
        try {
            work.run();
            c.commit();
        } catch (SQLException | RuntimeException e) {
            c.rollback();
            throw e;
        } finally {
            c.setAutoCommit(true);
        }
    }

    private void migrate(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // primary key: some MySQL hosts refuse tables without one (sql_require_primary_key)
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS schema_version (version INT NOT NULL PRIMARY KEY)");
            int version;
            try (ResultSet row = statement.executeQuery("SELECT MAX(version) FROM schema_version")) {
                row.next();
                version = row.getInt(1); // NULL (new database) reads as 0
            }
            if (version > MIGRATIONS.size()) {
                throw new SQLException("The database has schema version " + version + " but this plugin only knows up to "
                        + MIGRATIONS.size() + ". Update the plugin.");
            }
            for (int from = version; from < MIGRATIONS.size(); from++) {
                List<String> steps = MIGRATIONS.get(from);
                int to = from + 1;
                transaction(connection, () -> {
                    for (String sql : steps) {
                        statement.executeUpdate(sql);
                    }
                    statement.executeUpdate("INSERT INTO schema_version (version) VALUES (" + to + ")");
                });
                logger.info("Database schema updated to version " + to);
            }
        }
    }
}
