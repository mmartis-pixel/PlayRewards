package cz.mmartis.playrewards.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What every database behind {@link Storage} must do. SQLite runs it always; a MySQL subclass can run the same
 * tests against a test database.
 */
public abstract class StorageContractTest {

    protected static final Logger LOGGER = Logger.getLogger("PlayRewardsTest");
    protected static final Instant T0 = Instant.parse("2026-11-20T12:00:00Z");
    protected static final LocalDate DAY = LocalDate.of(2026, 11, 20);

    protected final UUID alice = UUID.randomUUID();
    protected final UUID bob = UUID.randomUUID();
    protected Storage storage;
    private final List<Storage> extra = new ArrayList<>();

    /** A new storage on the same database each call (like a second server on one MySQL). */
    protected abstract Storage open() throws SQLException;

    /** Runs SQL on the test database through a connection of its own. */
    protected abstract void execute(String sql) throws SQLException;

    @BeforeEach
    void openStorage() throws SQLException {
        storage = open();
    }

    @AfterEach
    void closeAll() {
        if (storage != null) { // null when open() skipped the test
            storage.close();
        }
        extra.forEach(Storage::close);
    }

    protected Storage second() throws SQLException {
        Storage other = open();
        extra.add(other);
        return other;
    }

    protected Storage.PlayerData load(UUID uuid, String name) {
        return storage.load(uuid, name, T0).join();
    }

    @Test
    void newPlayerStartsEmpty() {
        Storage.PlayerData data = load(alice, "Alice");
        assertEquals(0, data.playtime());
        assertEquals(0, data.streak());
        assertNull(data.lastDaily());
        assertEquals(Set.of(), data.milestones());
    }

    @Test
    void playtimeIsAddedAsIncrements() {
        load(alice, "Alice");
        storage.addPlaytime(alice, 10);
        storage.addPlaytime(alice, 5);
        assertEquals(15, load(alice, "Alice").playtime());
    }

    @Test
    void loadUpdatesTheNameAndKeepsTheData() { // edge 10
        load(alice, "Alice");
        storage.addPlaytime(alice, 30);
        assertEquals(30, storage.load(alice, "Alicia", T0.plusSeconds(60)).join().playtime());
        assertEquals("Alicia", storage.find("alicia").join().orElseThrow().name());
        assertTrue(storage.find("Alice").join().isEmpty());
    }

    @Test
    void twoStoragesOnOneDatabaseDoNotOverwriteEachOther() throws SQLException { // edge 5
        Storage other = second();
        load(alice, "Alice");
        other.load(alice, "Alice", T0).join();
        List<CompletableFuture<Void>> writes = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            writes.add(storage.addPlaytime(alice, 1));
            writes.add(other.addPlaytime(alice, 2));
        }
        writes.forEach(CompletableFuture::join);
        assertEquals(150, load(alice, "Alice").playtime());
    }

    @Test
    void dailyRewardOnlyOncePerDay() {
        load(alice, "Alice");
        assertTrue(storage.claimDaily(alice, DAY, 1).join());
        assertFalse(storage.claimDaily(alice, DAY, 1).join());
        assertTrue(storage.claimDaily(alice, DAY.plusDays(1), 2).join());
        Storage.PlayerData data = load(alice, "Alice");
        assertEquals(2, data.streak());
        assertEquals(DAY.plusDays(1), data.lastDaily());
    }

    @Test
    void dailyRewardFromTwoStoragesOnlyOnce() throws SQLException { // edge 4 across servers
        Storage other = second();
        load(alice, "Alice");
        CompletableFuture<Boolean> first = storage.claimDaily(alice, DAY, 1);
        CompletableFuture<Boolean> again = other.claimDaily(alice, DAY, 1);
        assertTrue(first.join() ^ again.join());
    }

    @Test
    void milestoneOnlyOnce() throws SQLException {
        load(alice, "Alice");
        assertTrue(storage.claimMilestone(alice, "first-hour", T0).join());
        assertFalse(storage.claimMilestone(alice, "first-hour", T0).join());
        assertFalse(second().claimMilestone(alice, "first-hour", T0).join());
        assertTrue(storage.claimMilestone(alice, "ten-hours", T0).join());
        assertEquals(Set.of("first-hour", "ten-hours"), load(alice, "Alice").milestones());
    }

    @Test
    void findIgnoresCaseAndPicksTheMostRecentlySeen() { // edge 9
        storage.load(alice, "Steve", T0).join();
        storage.addPlaytime(alice, 100);
        storage.load(bob, "steve", T0.plus(Duration.ofDays(30))).join(); // Alice renamed, Bob took the name
        Storage.Found found = storage.find("STEVE").join().orElseThrow();
        assertEquals(bob, found.uuid());
        assertEquals(0, found.playtime());
        assertTrue(storage.find("nobody").join().isEmpty());
    }

    @Test
    void topIsSortedAndSkipsPlayersWithoutPlaytime() {
        UUID carol = UUID.randomUUID();
        load(alice, "Alice");
        load(bob, "Bob");
        load(carol, "Carol");
        storage.addPlaytime(alice, 100);
        storage.addPlaytime(bob, 300);
        assertEquals(List.of(new Storage.TopEntry(bob, "Bob", 300), new Storage.TopEntry(alice, "Alice", 100)),
                storage.top(10).join());
        assertEquals(List.of(new Storage.TopEntry(bob, "Bob", 300)), storage.top(1).join());
    }

    @Test
    void setAndReset() {
        load(alice, "Alice");
        storage.addPlaytime(alice, 50);
        storage.setPlaytime(alice, 500).join();
        assertEquals(500, load(alice, "Alice").playtime());

        storage.claimDaily(alice, DAY, 1);
        storage.claimMilestone(alice, "first-hour", T0);
        storage.reset(alice).join();
        Storage.PlayerData data = load(alice, "Alice");
        assertEquals(0, data.playtime());
        assertEquals(0, data.streak());
        assertNull(data.lastDaily());
        assertEquals(Set.of(), data.milestones());
    }

    @Test
    void closeFinishesQueuedWrites() throws SQLException { // edge 2 at the storage level
        load(alice, "Alice");
        for (int i = 0; i < 100; i++) {
            storage.addPlaytime(alice, 1); // not waited for
        }
        storage.close();
        storage = open();
        assertEquals(100, load(alice, "Alice").playtime());
    }

    @Test
    void failedWriteIsKeptAndRetriedBeforeTheNextQuery() throws SQLException { // edge 6: database errors at runtime
        load(alice, "Alice");
        execute("ALTER TABLE players RENAME TO players_away");
        CompletionException failed = assertThrows(CompletionException.class, () -> storage.addPlaytime(alice, 10).join());
        assertTrue(failed.getCause() instanceof SQLException);
        execute("ALTER TABLE players_away RENAME TO players");
        storage.addPlaytime(alice, 5).join();
        assertEquals(15, load(alice, "Alice").playtime());
    }

    @Test
    void closedStorageFailsInsteadOfHanging() {
        storage.close();
        assertTrue(storage.top(1).isCompletedExceptionally());
    }
}
