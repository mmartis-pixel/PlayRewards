package cz.mmartis.playrewards;

import cz.mmartis.playrewards.papi.PlayRewardsExpansion;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.simulate.entity.PlayerSimulation;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayRewardsPluginTest {

    /** Reward commands write into {@link #rewards} through the test command "rewardlog". */
    private static final String TEST_CONFIG = """
            save-interval: 5m
            afk:
              timeout: 5m
            timezone: UTC
            top-refresh: 1m
            milestones:
              quick:
                after: 1m
                commands: ["rewardlog %player% quick"]
              hour:
                after: 1h
                commands: ["rewardlog %player% hour"]
            daily-rewards:
              1: {description: "<gray>one", commands: ["thiscommanddoesnotexist", "rewardlog %player% day1"]}
              2: {description: "two", commands: ["rewardlog %player% day2"]}
              3: {description: "three", commands: []}
              4: {description: "four", commands: []}
              5: {description: "five", commands: []}
              6: {description: "six", commands: []}
              7: {description: "seven", commands: []}
            """;

    private ServerMock server;
    private PlayRewardsPlugin plugin;
    private final TestClock clock = new TestClock();
    private final List<String> rewards = new ArrayList<>();
    private PlayerMock alice;

    @BeforeEach
    void setUp() throws IOException {
        server = MockBukkit.mock(new HolderServerMock());
        server.addSimpleWorld("world"); // MockBukkit starts with no world
        server.getCommandMap().register("test", new Command("rewardlog") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                rewards.add(String.join(" ", args));
                return true;
            }
        });
        plugin = MockBukkit.load(PlayRewardsPlugin.class);
        plugin.useClock(clock);
        useConfig(TEST_CONFIG);
        alice = server.addPlayer("Alice");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    // --- helpers ---

    private void useConfig(String yaml) throws IOException {
        Files.writeString(new File(plugin.getDataFolder(), "config.yml").toPath(), yaml);
        assertNull(plugin.reloadFiles());
    }

    /** Waits for the storage thread, then runs what it scheduled on the main thread (a few rounds for chains). */
    private void settle() {
        for (int i = 0; i < 3; i++) {
            plugin.storage().top(1).join();
            server.getScheduler().performOneTick();
        }
    }

    /** Samples 5 seconds apart; the given players move before each one. */
    private void play(int samples, PlayerMock... movers) {
        for (int i = 0; i < samples; i++) {
            for (PlayerMock mover : movers) {
                mover.setLocation(mover.getLocation().add(1, 0, 0));
            }
            clock.advanceSeconds(5);
            server.getScheduler().performTicks(PlayRewardsPlugin.SAMPLE_TICKS);
        }
    }

    private long playtime(PlayerMock player) {
        return plugin.session(player.getUniqueId()).playtime;
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    /** All chat messages the player got since the last call. */
    private static List<String> chat(PlayerMock player) {
        List<String> lines = new ArrayList<>();
        for (Component c = player.nextComponentMessage(); c != null; c = player.nextComponentMessage()) {
            lines.add(plain(c));
        }
        return lines;
    }

    private Connection database() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + new File(plugin.getDataFolder(), "data.db"));
    }

    /** Playtime in the database, -1 without a row. */
    private long stored(UUID uuid) throws SQLException {
        try (Connection c = database();
             PreparedStatement select = c.prepareStatement("SELECT playtime_seconds FROM players WHERE uuid = ?")) {
            select.setString(1, uuid.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getLong(1) : -1;
            }
        }
    }

    private void sql(String statement) throws SQLException {
        try (Connection c = database(); Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    private void click(PlayerMock player, int rawSlot) {
        new PlayerSimulation(player).simulateInventoryClick(player.getOpenInventory(), ClickType.LEFT, rawSlot);
    }

    private Material slot(PlayerMock player, int rawSlot) {
        return player.getOpenInventory().getTopInventory().getItem(rawSlot).getType();
    }

    // --- counting (module 4) ---

    @Test
    void activePlaytimeIsCountedAndShown() {
        play(12, alice);
        assertEquals(60, playtime(alice));
        chat(alice);
        alice.performCommand("playtime");
        assertEquals(List.of("[PlayRewards] Your playtime: 1m"), chat(alice));
    }

    @Test
    void afkTimeIsNotCountedUntilThePlayerIsActiveAgain() {
        play(70); // nobody moves
        assertEquals(295, playtime(alice));
        alice.chat("back");
        server.getScheduler().waitAsyncEventsFinished();
        play(1);
        assertEquals(300, playtime(alice));
        play(70);
        long afkAgain = playtime(alice);
        play(3);
        assertEquals(afkAgain, playtime(alice));
        alice.performCommand("playtime"); // a command is activity too
        play(1);
        assertEquals(afkAgain + 5, playtime(alice));
    }

    // --- data lifecycle (module 3) ---

    @Test
    void quitSavesAndAQuickRejoinLoadsTheNewValue() throws SQLException { // edge 3
        play(6, alice);
        alice.disconnect();
        alice.reconnect();
        assertEquals(30, playtime(alice));
        settle();
        assertEquals(30, stored(alice.getUniqueId()));
    }

    @Test
    void loginThatOvertakesTheQuitLoadsAgain() throws InterruptedException { // edge 3, "logged in from another location"
        play(6, alice);
        CountDownLatch preLogin = new CountDownLatch(1);
        server.getPluginManager().callEventAsynchronously(
                new AsyncPlayerPreLoginEvent("Alice", InetAddress.getLoopbackAddress(), alice.getUniqueId()),
                event -> preLogin.countDown());
        assertTrue(preLogin.await(10, TimeUnit.SECONDS)); // its load ran before the old session saved
        alice.disconnect();
        server.getPluginManager().callEvent(new PlayerJoinEvent(alice, Component.empty()));
        settle();
        assertEquals(30, playtime(alice));
    }

    @Test
    void failedLoadLetsThePlayerJoinWithoutCountingOrOverwriting() throws SQLException { // edge 13
        play(6, alice);
        alice.disconnect();
        settle();
        sql("ALTER TABLE players RENAME TO players_away");
        alice.reconnect();
        assertFalse(plugin.session(alice.getUniqueId()).loaded);
        chat(alice);
        alice.performCommand("playtime");
        assertEquals(List.of("[PlayRewards] Your data is still loading. Try again in a moment."), chat(alice));
        play(6, alice); // not counted
        sql("ALTER TABLE players_away RENAME TO players");
        play(47, alice);
        assertFalse(plugin.session(alice.getUniqueId()).loaded);
        play(1, alice); // 5 minutes: the save-interval retries the load
        settle();
        assertTrue(plugin.session(alice.getUniqueId()).loaded);
        play(12, alice);
        assertEquals(30 + 60, playtime(alice)); // the stored 30 s kept, the unloaded time not counted
        assertEquals(30, stored(alice.getUniqueId()));
    }

    @Test
    void savedEverySaveInterval() throws SQLException { // edge 1: a crash loses at most this much
        play(59, alice);
        settle();
        assertEquals(0, stored(alice.getUniqueId()));
        play(1, alice);
        settle();
        assertEquals(300, stored(alice.getUniqueId()));
    }

    @Test
    void disableSavesEveryoneWithoutQuitEvents() throws SQLException { // edge 2
        play(6, alice);
        server.getPluginManager().disablePlugin(plugin);
        assertEquals(30, stored(alice.getUniqueId()));
    }

    @Test
    void nameChangeKeepsTheData() { // edge 10
        play(24, alice);
        alice.disconnect();
        PlayerMock renamed = new PlayerMock(server, "Alicia", alice.getUniqueId());
        server.addPlayer(renamed);
        assertEquals(120, playtime(renamed));
        assertEquals("Alicia", plugin.storage().find("alicia").join().orElseThrow().name());
        assertTrue(plugin.storage().find("Alice").join().isEmpty());
    }

    // --- milestones (module 5) ---

    @Test
    void milestoneIsGivenOnceWhenReached() {
        play(11, alice);
        settle();
        assertEquals(List.of(), rewards);
        play(1, alice);
        settle();
        assertEquals(List.of("Alice quick"), rewards);
        assertTrue(chat(alice).contains("[PlayRewards] You have played 1m! Here is your reward."));
        play(5, alice);
        alice.disconnect();
        alice.reconnect();
        play(5, alice);
        settle();
        assertEquals(List.of("Alice quick"), rewards);
    }

    @Test
    void changedOrDeletedMilestonesNeverGiveTwice() throws IOException { // edge 8
        play(12, alice);
        settle();
        assertEquals(List.of("Alice quick"), rewards);
        useConfig("""
                milestones:
                  quick:
                    after: 30s
                    commands: ["rewardlog %player% quick"]
                  early:
                    after: 10s
                    commands: ["rewardlog %player% early"]
                """);
        play(2, alice);
        settle();
        assertEquals(List.of("Alice quick", "Alice early"), rewards);
    }

    // --- daily reward (module 6) ---

    @Test
    void dailyRewardOnceEvenWithADoubleClick() { // edge 4
        alice.performCommand("daily");
        assertNotNull(DailyMenu.openMenu(alice));
        assertEquals(Material.CHEST, slot(alice, 1));
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, slot(alice, 2));
        chat(alice);
        click(alice, 1);
        click(alice, 1); // before the database answered
        settle();
        click(alice, 1);
        settle();
        assertEquals(List.of("Alice day1"), rewards);
        assertEquals(List.of("[PlayRewards] Daily reward claimed: day 1 of 7."), chat(alice));
        assertEquals(Material.LIME_STAINED_GLASS_PANE, slot(alice, 1));

        alice.closeInventory();
        alice.performCommand("daily");
        click(alice, 2); // tomorrow's day is not claimable today
        settle();
        assertEquals(List.of("Alice day1"), rewards);
    }

    @Test
    void streakGrowsDayByDayAndStartsOverAfterAMissedDay() {
        alice.performCommand("daily");
        click(alice, 1);
        settle();
        clock.advance(Duration.ofDays(1));
        alice.performCommand("daily");
        assertEquals(Material.CHEST, slot(alice, 2));
        click(alice, 2);
        settle();
        assertEquals(List.of("Alice day1", "Alice day2"), rewards);

        clock.advance(Duration.ofDays(2));
        alice.performCommand("daily");
        assertEquals(Material.CHEST, slot(alice, 1));
        click(alice, 1);
        settle();
        assertEquals(List.of("Alice day1", "Alice day2", "Alice day1"), rewards);
    }

    @Test
    void menuLeftOpenOverMidnightRefreshesOnClick() {
        alice.performCommand("daily");
        click(alice, 1);
        settle();
        clock.advance(Duration.ofDays(1));
        click(alice, 5); // any click re-renders
        assertEquals(Material.CHEST, slot(alice, 2));
    }

    @Test
    void dailyRewardIsGivenEvenIfThePlayerLeavesBeforeTheDatabaseAnswers() { // edge 14
        alice.performCommand("daily");
        click(alice, 1);
        alice.disconnect();
        settle();
        assertEquals(List.of("Alice day1"), rewards);
        alice.reconnect();
        alice.performCommand("daily");
        assertEquals(Material.LIME_STAINED_GLASS_PANE, slot(alice, 1));
    }

    @Test
    void menuItemsCannotBeTaken() {
        alice.performCommand("daily");
        assertTrue(new PlayerSimulation(alice)
                .simulateInventoryClick(alice.getOpenInventory(), ClickType.SHIFT_LEFT, 3).isCancelled());
    }

    // --- commands and placeholders (module 7) ---

    @Test
    void playtimeOfOfflineUnknownAndRenamedPlayers() { // edge 9
        PlayerMock admin = server.addPlayer("Admin");
        admin.setOp(true);
        UUID oldSteve = UUID.randomUUID();
        UUID newSteve = UUID.randomUUID();
        plugin.storage().load(oldSteve, "Steve", clock.instant().minus(Duration.ofDays(30)));
        plugin.storage().addPlaytime(oldSteve, 3600);
        plugin.storage().load(newSteve, "steve", clock.instant());
        plugin.storage().addPlaytime(newSteve, 7200);
        chat(admin);

        admin.performCommand("playtime STEVE");
        admin.performCommand("playtime Nobody");
        settle();
        assertEquals(List.of("[PlayRewards] steve has played 2h 0m", "[PlayRewards] Nobody has never played here."),
                chat(admin));
    }

    @Test
    void adminSetAndResetKeepTheOnlineCacheAndTheDatabaseTogether() throws SQLException { // edge 11
        PlayerMock admin = server.addPlayer("Admin");
        admin.setOp(true);
        play(6, alice);
        admin.performCommand("playrewards set Alice 2h");
        settle();
        assertEquals(7200, playtime(alice));
        assertEquals(7200, stored(alice.getUniqueId()));
        play(2, alice);
        alice.disconnect();
        settle();
        assertEquals(7210, stored(alice.getUniqueId()));

        alice.reconnect();
        alice.performCommand("daily");
        click(alice, 1);
        settle();
        admin.performCommand("playrewards reset Alice");
        settle();
        assertEquals(0, playtime(alice));
        assertTrue(plugin.session(alice.getUniqueId()).milestones.isEmpty());
        assertEquals(0, stored(alice.getUniqueId()));
        alice.performCommand("daily");
        assertEquals(Material.CHEST, slot(alice, 1)); // can claim again

        chat(admin);
        admin.performCommand("playrewards set Alice 10x");
        admin.performCommand("playrewards set Nobody 1h");
        settle();
        assertEquals(List.of("[PlayRewards] Invalid time '10x'. Use for example 10h, 30m or 1h30m.",
                "[PlayRewards] Nobody has never played here."), chat(admin));
    }

    @Test
    void topListComesFromTheCachedRefresh() {
        UUID bob = UUID.randomUUID();
        UUID carol = UUID.randomUUID();
        plugin.storage().load(bob, "Bob", clock.instant());
        plugin.storage().addPlaytime(bob, 7200);
        plugin.storage().load(carol, "Carol", clock.instant());
        plugin.storage().addPlaytime(carol, 3600);
        chat(alice);
        alice.performCommand("playtime top");
        assertEquals(List.of("[PlayRewards] Nobody is on the list yet."), chat(alice)); // not refreshed yet
        play(12, alice); // top-refresh: 1m
        settle();
        chat(alice); // the 1m milestone message
        alice.performCommand("playtime top");
        assertEquals(List.of("[PlayRewards] Top playtime", "1. Bob 2h 0m", "2. Carol 1h 0m", "3. Alice 1m"), chat(alice));
    }

    @Test
    void topListShowsOnlinePlayersLiveBetweenSaves() { // no complaints about a list that lags by save-interval
        UUID bob = UUID.randomUUID();
        plugin.storage().load(bob, "Bob", clock.instant());
        plugin.storage().addPlaytime(bob, 90);
        play(12, alice); // top-refresh 1m, save-interval 5m: Alice's 60 s are not in the database yet
        settle();
        chat(alice); // the 1m milestone message
        alice.performCommand("playtime top");
        assertEquals(List.of("[PlayRewards] Top playtime", "1. Bob 1m", "2. Alice 1m"), chat(alice));
        play(12, alice); // passes Bob in memory only, still before the next save
        settle();
        chat(alice);
        alice.performCommand("playtime top");
        assertEquals(List.of("[PlayRewards] Top playtime", "1. Alice 2m", "2. Bob 1m"), chat(alice));
    }

    @Test
    void playersWithoutPermissionCannotSeeOthersOrAdminCommands() {
        PlayerMock bob = server.addPlayer("Bob");
        play(6, alice);
        chat(bob);
        bob.performCommand("playtime Alice");
        bob.performCommand("playrewards set Alice 5h");
        settle();
        assertTrue(chat(bob).stream().noneMatch(line -> line.contains("has played") || line.contains("set to")));
        assertEquals(30, playtime(alice));
        bob.performCommand("playtime");
        assertEquals(List.of("[PlayRewards] Your playtime: 0m"), chat(bob));
    }

    @Test
    void placeholdersReadTheCache() {
        PlayRewardsExpansion expansion = new PlayRewardsExpansion(plugin);
        play(12, alice); // 1m: milestone "quick" reached, "hour" next
        settle();
        assertEquals("1m", expansion.onRequest(alice, "playtime"));
        assertEquals("0", expansion.onRequest(alice, "hours"));
        assertEquals("0", expansion.onRequest(alice, "streak"));
        assertEquals("true", expansion.onRequest(alice, "daily_available"));
        assertEquals("59m", expansion.onRequest(alice, "next_milestone"));

        alice.performCommand("daily");
        click(alice, 1);
        settle();
        play(1, alice);
        assertEquals("1", expansion.onRequest(alice, "streak"));
        assertEquals("false", expansion.onRequest(alice, "daily_available"));

        assertEquals("", expansion.onRequest(null, "playtime"));
        assertEquals("", expansion.onRequest(server.getOfflinePlayer(UUID.randomUUID()), "playtime"));
        assertEquals("Alice", expansion.onRequest(alice, "top_1_name")); // live, nothing saved yet
        assertEquals("", expansion.onRequest(alice, "top_11_time"));
        assertNull(expansion.onRequest(alice, "nonsense"));
    }

    @Test
    void topPlaceholders() {
        UUID bob = UUID.randomUUID();
        plugin.storage().load(bob, "Bob", clock.instant());
        plugin.storage().addPlaytime(bob, 7200);
        play(12, alice);
        settle();
        PlayRewardsExpansion expansion = new PlayRewardsExpansion(plugin);
        assertEquals("Bob", expansion.onRequest(null, "top_1_name"));
        assertEquals("2h 0m", expansion.onRequest(null, "TOP_1_TIME"));
        assertEquals("Alice", expansion.onRequest(null, "top_2_name")); // online, live
        assertEquals("", expansion.onRequest(null, "top_3_name"));
    }

    // --- startup and configuration (modules 1, 2) ---

    @Test
    void unusableDatabaseDisablesThePlugin() throws IOException { // edge 6 with SQLite
        server.getPluginManager().disablePlugin(plugin);
        File database = new File(plugin.getDataFolder(), "data.db");
        assertTrue(database.delete());
        assertTrue(database.mkdir());
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
    }

    @Test
    void rewardClaimedRightBeforeShutdownIsStillGiven() {
        alice.performCommand("daily");
        click(alice, 1); // the database records the claim; the server stops before the main thread hears back
        server.getPluginManager().disablePlugin(plugin);
        assertEquals(List.of("Alice day1"), rewards);
    }

    @Test
    void brokenFileAtStartupDisablesThePlugin() throws IOException { // never fall back to SQLite while MySQL is set
        server.getPluginManager().disablePlugin(plugin);
        Files.writeString(new File(plugin.getDataFolder(), "config.yml").toPath(), "storage: [broken\n");
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
    }

    @Test
    void unreachableMysqlDisablesThePlugin() throws IOException { // edge 6 with MySQL
        useConfig("storage:\n  type: mysql\n  mysql: {host: 127.0.0.1, port: 1}\n");
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
    }

    @Test
    void unsupportedStorageTypeDisablesThePlugin() throws IOException {
        useConfig("storage:\n  type: postgres\n");
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        assertFalse(plugin.isEnabled());
    }

    @Test
    void brokenConfigKeepsTheOldOne() throws IOException {
        PlayerMock admin = server.addPlayer("Admin");
        admin.setOp(true);
        Files.writeString(new File(plugin.getDataFolder(), "config.yml").toPath(), "milestones: [unclosed");
        chat(admin);
        admin.performCommand("playrewards reload");
        assertTrue(chat(admin).getFirst().startsWith("[PlayRewards] Reload failed, nothing was changed: config.yml"));
        assertEquals(2, plugin.config().milestones().size());
    }

    @Test
    void rewardCommandsContinueAfterAFailure() {
        List<String> run = new ArrayList<>();
        List<String> logged = new ArrayList<>();
        Logger log = Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        log.addHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logged.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        PlayRewardsPlugin.runRewards(List.of("/bad %player%", "boom", "good %player%"), "Alice", command -> {
            run.add(command);
            if (command.equals("boom")) {
                throw new IllegalStateException("x");
            }
            return !command.startsWith("bad");
        }, log);
        assertEquals(List.of("bad Alice", "boom", "good Alice"), run);
        assertEquals(2, logged.size());
    }
}
