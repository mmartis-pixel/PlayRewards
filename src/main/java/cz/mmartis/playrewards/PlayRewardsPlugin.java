package cz.mmartis.playrewards;

import cz.mmartis.playrewards.config.Messages;
import cz.mmartis.playrewards.config.PluginConfig;
import cz.mmartis.playrewards.config.TimeFormat;
import cz.mmartis.playrewards.logic.Activity;
import cz.mmartis.playrewards.logic.DailyStreak;
import cz.mmartis.playrewards.papi.PlayRewardsExpansion;
import cz.mmartis.playrewards.storage.Storage;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.logging.Logger;

public class PlayRewardsPlugin extends JavaPlugin implements Listener {

    /** What placeholders read: copied from the session every sample, safe on any thread. */
    public record View(long playtime, int streak, LocalDate lastDaily, long nextMilestoneIn) {
    }

    private static final String MESSAGES_FILE = "messages.yml";
    static final long SAMPLE_TICKS = 100; // 5 seconds
    private static final long LOAD_WAIT_SECONDS = 5;
    static final int TOP_SIZE = 10;

    /** A load started at pre-login. Stale when the same player quit after it was queued (a duplicate login). */
    private static final class Preload {
        final Instant created;
        volatile CompletableFuture<Storage.PlayerData> future;
        volatile boolean stale;

        Preload(Instant created) {
            this.created = created;
        }
    }

    private YamlConfiguration bundledMessages;
    private volatile PluginConfig config = PluginConfig.DEFAULT;
    private Messages messages;
    private volatile Clock clock = Clock.systemUTC();
    private volatile Storage storage;
    /** Concurrent because async chat reads it; changed on the main thread only. */
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Preload> preloads = new ConcurrentHashMap<>();
    private final Map<UUID, View> views = new ConcurrentHashMap<>();
    /** Database answers waiting for the main thread, see {@link #then}. */
    private final Queue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
    /** The database's top list; main thread. */
    private List<Storage.TopEntry> storedTop = List.of();
    /** storedTop with the live playtime of online players, rebuilt every sample; read on any thread. */
    private volatile List<Storage.TopEntry> top = List.of();
    private Instant lastFlush;
    private Instant lastTopRefresh;
    private PlayRewardsExpansion expansion;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!new File(getDataFolder(), MESSAGES_FILE).exists()) {
            saveResource(MESSAGES_FILE, false);
        }
        bundledMessages = YamlConfiguration.loadConfiguration(new InputStreamReader(
                Objects.requireNonNull(getResource(MESSAGES_FILE)), StandardCharsets.UTF_8));
        messages = new Messages(bundledMessages);
        String error = reloadFiles();
        if (error != null) {
            // not the defaults: they would switch a MySQL server to a local SQLite file and split its data
            getLogger().severe("Could not load " + error + ". Fix the file and restart; PlayRewards is disabled.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        try {
            storage = switch (config.storageType()) {
                case "sqlite" -> Storage.sqlite(new File(getDataFolder(), "data.db").toPath(), getLogger());
                case "mysql" -> Storage.mysql(config.mysql().url(), config.mysql().username(), config.mysql().password(),
                        getLogger());
                default -> throw new SQLException("storage.type '" + config.storageType()
                        + "' is not supported (use sqlite or mysql)");
            };
        } catch (SQLException e) {
            getLogger().severe("Could not open the database: " + e.getMessage() + ". PlayRewards is disabled.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info(config.storageType().equals("mysql") ? "Storage: MySQL " + config.mysql() : "Storage: SQLite data.db");

        getServer().getPluginManager().registerEvents(this, this);
        PlayRewardsCommand command = new PlayRewardsCommand(this);
        // Paper way: Brigadier commands registered in the lifecycle event, no commands: section in plugin.yml
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, commands -> {
            commands.registrar().register(command.playtime(), "Your playtime and the top list");
            commands.registrar().register(command.daily(), "Daily reward");
            commands.registrar().register(command.admin(), "PlayRewards administration");
        });

        lastFlush = clock.instant();
        lastTopRefresh = lastFlush;
        refreshTop();
        getServer().getScheduler().runTaskTimer(this, this::tick, SAMPLE_TICKS, SAMPLE_TICKS);
        for (Player player : getServer().getOnlinePlayers()) { // enabled while players are online
            startSession(player);
        }

        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            expansion = new PlayRewardsExpansion(this);
            expansion.register();
        }
    }

    @Override
    public void onDisable() {
        if (expansion != null) {
            expansion.unregister();
            expansion = null;
        }
        if (storage == null) {
            return;
        }
        for (Player player : getServer().getOnlinePlayers()) {
            if (DailyMenu.openMenu(player) != null) {
                player.closeInventory(); // without our listener, items could be taken out of it
            }
        }
        // saved from the sessions, not relying on quit events arriving before onDisable
        for (Session session : sessions.values()) {
            save(session, getServer().getPlayer(session.uuid));
        }
        sessions.clear();
        preloads.clear();
        views.clear();
        storage.close(); // waits for the queued saves
        storage = null;
        runCallbacks(); // answers that came in while stopping, e.g. a daily reward claimed just before
    }

    // --- state for commands and placeholders ---

    PluginConfig config() {
        return config;
    }

    Messages messages() {
        return messages;
    }

    Storage storage() {
        return storage;
    }

    Session session(UUID uuid) {
        return sessions.get(uuid);
    }

    /** Any thread. */
    public View view(UUID uuid) {
        return views.get(uuid);
    }

    /** Any thread. */
    public List<Storage.TopEntry> top() {
        return top;
    }

    /** Today in the configured zone. Any thread. */
    public LocalDate today() {
        return DailyStreak.today(clock, config.timezone());
    }

    /** Tests only: a clock the test controls. */
    void useClock(Clock testClock) {
        clock = testClock;
        lastFlush = testClock.instant();
        lastTopRefresh = lastFlush;
    }

    /**
     * Runs the callback on the main thread when the future completes (right away if already done there).
     * Callbacks wait in a queue of their own, not only in the scheduler, so the ones that arrive while the server
     * stops still run in onDisable: a reward the database already recorded as claimed is never dropped.
     */
    <T> void then(CompletableFuture<T> future, BiConsumer<T, Throwable> callback) {
        future.whenComplete((value, error) -> {
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (getServer().isPrimaryThread()) {
                callback.accept(value, cause);
                return;
            }
            callbacks.add(() -> callback.accept(value, cause));
            if (isEnabled()) {
                try {
                    getServer().getScheduler().runTask(this, this::runCallbacks);
                } catch (IllegalPluginAccessException disabledMeanwhile) {
                    // onDisable runs the queue
                }
            }
        });
    }

    /** Main thread. */
    private void runCallbacks() {
        for (Runnable callback = callbacks.poll(); callback != null; callback = callbacks.poll()) {
            callback.run();
        }
    }

    // --- player data lifecycle ---

    /** Loads the data before the player joins. This thread may wait; the main thread never does. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        Preload preload = new Preload(clock.instant());
        preloads.put(event.getUniqueId(), preload); // before queuing the load, see onQuit
        preload.future = storage.load(event.getUniqueId(), event.getName(), clock.instant());
        try {
            preload.future.get(LOAD_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            // the player joins anyway, without data (edge 13): the join keeps waiting for this load or retries it
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        startSession(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        Session session = sessions.remove(player.getUniqueId());
        if (session != null) {
            save(session, player);
            if (session.loaded) {
                storedTop = merge(storedTop, List.of(session)); // saved just now: the list must not drop back
            }
        }
        // A new login of this player (kicking this one) may have queued its load before this save. Its data
        // would be old, so the join loads again. Marked after queuing the save, the pre-login puts before queuing.
        Preload newer = preloads.get(player.getUniqueId());
        if (newer != null) {
            newer.stale = true;
        }
        views.remove(player.getUniqueId());
    }

    private void startSession(Player player) {
        Session session = new Session(player.getUniqueId(), player.getName());
        sessions.put(session.uuid, session);
        Preload preload = preloads.remove(session.uuid);
        startLoad(session, preload != null && !preload.stale && preload.future != null
                ? preload.future
                : storage.load(session.uuid, session.name, clock.instant()));
    }

    private void startLoad(Session session, CompletableFuture<Storage.PlayerData> load) {
        session.loading = load;
        then(load, (data, error) -> {
            if (sessions.get(session.uuid) != session || session.loading != load) {
                return; // left meanwhile, or a newer load replaced this one
            }
            session.loading = null;
            if (error != null) {
                storageWarning("Could not load the data of " + session.name + " (" + error.getMessage()
                        + "). Their playtime is not counted until it loads; retried every save-interval.");
                return;
            }
            session.load(data, new Activity(clock));
            publish(session);
        });
    }

    /** Hands the unsaved playtime to the storage, which keeps and retries it if the database fails. */
    private void save(Session session, Player online) {
        if (!session.loaded) {
            return; // never loaded: nothing counted, and the stored record must not be touched
        }
        if (online != null) {
            collect(session, online);
        }
        if (session.unsaved > 0) {
            storage.addPlaytime(session.uuid, session.unsaved);
            session.unsaved = 0;
        }
    }

    /** A background database error; quiet while the storage has already reported an outage. */
    private void storageWarning(String message) {
        Storage current = storage;
        if (current == null || !current.unavailable()) {
            getLogger().warning(message);
        }
    }

    // --- every 5 seconds ---

    private void tick() {
        for (Player player : getServer().getOnlinePlayers()) {
            Session session = sessions.get(player.getUniqueId());
            if (session != null && session.loaded) {
                collect(session, player);
                checkMilestones(session);
                publish(session);
            }
        }
        top = merge(storedTop, sessions.values());
        Instant now = clock.instant();
        if (!now.isBefore(lastFlush.plus(config.saveInterval()))) {
            lastFlush = now;
            flush();
        }
        if (!now.isBefore(lastTopRefresh.plus(config.topRefresh()))) {
            lastTopRefresh = now;
            refreshTop();
        }
    }

    private void collect(Session session, Player player) {
        long seconds = session.activity.sample(player.getLocation(), config.afkTimeout(), config.countAfk());
        session.playtime += seconds;
        session.unsaved += seconds;
    }

    private void flush() {
        for (Session session : sessions.values()) {
            save(session, null);
            if (!session.loaded && session.loading == null) {
                startLoad(session, storage.load(session.uuid, session.name, clock.instant())); // edge 13: retry
            }
        }
        Instant old = clock.instant().minusSeconds(60);
        preloads.values().removeIf(preload -> preload.created.isBefore(old)); // logins refused after pre-login
    }

    private void refreshTop() {
        then(storage.top(TOP_SIZE), (entries, error) -> {
            if (error != null) {
                storageWarning("Could not refresh the top list: " + error.getMessage());
            } else {
                storedTop = entries;
                top = merge(entries, sessions.values());
            }
        });
    }

    /** The database entries with the in-memory playtime of the given loaded sessions in place of theirs. */
    private static List<Storage.TopEntry> merge(List<Storage.TopEntry> stored, Collection<Session> live) {
        Map<UUID, Storage.TopEntry> entries = new HashMap<>();
        stored.forEach(entry -> entries.put(entry.uuid(), entry));
        for (Session session : live) {
            if (session.loaded) {
                entries.put(session.uuid, new Storage.TopEntry(session.uuid, session.name, session.playtime));
            }
        }
        return entries.values().stream()
                .filter(entry -> entry.playtime() > 0)
                .sorted(Comparator.comparingLong(Storage.TopEntry::playtime).reversed()
                        .thenComparing(Storage.TopEntry::name))
                .limit(TOP_SIZE)
                .toList();
    }

    private void publish(Session session) {
        long next = config.milestones().stream()
                .filter(milestone -> !session.milestones.contains(milestone.id()))
                .mapToLong(milestone -> milestone.after().toSeconds() - session.playtime)
                .filter(left -> left > 0)
                .min().orElse(-1);
        views.put(session.uuid, new View(session.playtime, session.streak, session.lastDaily, next));
    }

    // --- activity (any thread) ---

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChat(AsyncChatEvent event) {
        active(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        active(event.getPlayer());
    }

    private void active(Player player) {
        Session session = sessions.get(player.getUniqueId());
        Activity activity = session == null ? null : session.activity;
        if (activity != null) {
            activity.active();
        }
    }

    // --- milestones ---

    private void checkMilestones(Session session) {
        for (PluginConfig.Milestone milestone : config.milestones()) {
            if (session.playtime < milestone.after().toSeconds() || !session.milestones.add(milestone.id())) {
                continue;
            }
            // claimed in SQL: only the call that inserts the row gives the reward (also across servers)
            then(storage.claimMilestone(session.uuid, milestone.id(), clock.instant()), (claimed, error) -> {
                if (error != null) {
                    session.milestones.remove(milestone.id()); // tried again on a later sample
                    storageWarning("Could not save milestone '" + milestone.id() + "' of " + session.name
                            + ": " + error.getMessage());
                } else if (claimed) {
                    runRewards(milestone.commands(), session.name);
                    Player player = getServer().getPlayer(session.uuid);
                    if (player != null) {
                        player.sendMessage(messages.get("milestone-reached",
                                Map.of("time", TimeFormat.format(milestone.after().toSeconds()))));
                    }
                }
            });
        }
    }

    /** Runs every command from the console; a failing one is logged and the rest still run. Main thread. */
    void runRewards(List<String> commands, String playerName) {
        runRewards(commands, playerName,
                command -> getServer().dispatchCommand(getServer().getConsoleSender(), command), getLogger());
    }

    static void runRewards(List<String> commands, String player, Predicate<String> dispatch, Logger log) {
        for (String command : commands) {
            String line = command.replace("%player%", player);
            line = line.startsWith("/") ? line.substring(1) : line;
            try {
                if (!dispatch.test(line)) {
                    log.warning("Reward command failed or does not exist: " + line);
                }
            } catch (RuntimeException e) {
                log.warning("Reward command threw an error: " + line + " (" + e + ")");
            }
        }
    }

    // --- daily reward ---

    /** /daily */
    void openDaily(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.loaded) {
            player.sendMessage(messages.get("not-loaded"));
            return;
        }
        DailyMenu menu = new DailyMenu(messages.get("gui-title"));
        render(menu, session);
        player.openInventory(menu.getInventory());
    }

    private void render(DailyMenu menu, Session session) {
        int next = DailyStreak.next(session.lastDaily, session.streak, today());
        int claimed = next == 0 ? session.streak : next - 1;
        menu.render(messages, config.dailyRewards(), claimed, next);
    }

    // LOWEST runs first, so other plugins already see the event as cancelled
    @EventHandler(priority = EventPriority.LOWEST)
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof DailyMenu menu)) {
            return;
        }
        event.setCancelled(true); // every click in the view, including the player's own inventory
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.loaded) {
            return;
        }
        int clicked = event.getRawSlot() < event.getInventory().getSize() ? DailyMenu.day(event.getRawSlot()) : 0;
        int next = DailyStreak.next(session.lastDaily, session.streak, today());
        if (clicked != 0 && clicked == next && !session.claiming) {
            claimDaily(player, session, next); // re-renders when the database answers
        } else {
            render(menu, session); // refreshes a menu left open over midnight
            player.updateInventory(); // javadoc of InventoryClickEvent: after changing the inventory in the handler
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMenuDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder(false) instanceof DailyMenu) {
            event.setCancelled(true);
        }
    }

    private void claimDaily(Player player, Session session, int day) {
        session.claiming = true; // a double click or a second open menu claims nothing more (edge 4)
        LocalDate today = today();
        then(storage.claimDaily(session.uuid, today, day), (claimed, error) -> {
            session.claiming = false;
            if (error != null) {
                getLogger().warning("Could not save the daily reward of " + session.name + ": " + error.getMessage());
                player.sendMessage(messages.get("daily-failed"));
                return;
            }
            session.lastDaily = today;
            if (!claimed) {
                player.sendMessage(messages.get("daily-already")); // claimed meanwhile, e.g. on another server
            } else {
                session.streak = day;
                if (!player.isOnline()) { // edge 14: the database already counts it as claimed
                    getLogger().info(session.name + " left before the daily reward was saved; giving it anyway.");
                }
                runRewards(config.dailyRewards().get(day - 1).commands(), session.name);
                player.sendMessage(messages.get("daily-claimed", Map.of("day", day)));
            }
            if (sessions.get(session.uuid) == session) {
                publish(session);
                DailyMenu open = DailyMenu.openMenu(player);
                if (open != null) {
                    render(open, session);
                }
            }
        });
    }

    // --- commands ---

    void showOwnPlaytime(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.loaded) {
            player.sendMessage(messages.get("not-loaded"));
            return;
        }
        player.sendMessage(messages.get("playtime-self", timePlaceholders(session.playtime)));
    }

    /** Online players from memory, everyone else from the database (case-insensitive, the last one seen). */
    void showPlaytime(CommandSender sender, String name) {
        Player online = getServer().getPlayerExact(name);
        Session session = online == null ? null : sessions.get(online.getUniqueId());
        if (session != null && session.loaded) {
            sender.sendMessage(messages.get("playtime-other", withPlayer(session.name, session.playtime)));
            return;
        }
        then(storage.find(name), (found, error) -> {
            if (error != null) {
                sender.sendMessage(messages.get("lookup-failed"));
            } else if (found.isEmpty()) {
                sender.sendMessage(messages.get("player-unknown", Map.of("player", name)));
            } else {
                sender.sendMessage(messages.get("playtime-other", withPlayer(found.get().name(), found.get().playtime())));
            }
        });
    }

    void showTop(CommandSender sender) {
        List<Storage.TopEntry> entries = top;
        if (entries.isEmpty()) {
            sender.sendMessage(messages.get("top-empty"));
            return;
        }
        sender.sendMessage(messages.get("top-header"));
        for (int i = 0; i < entries.size(); i++) {
            sender.sendMessage(messages.get("top-line", Map.of("rank", i + 1, "player", entries.get(i).name(),
                    "time", TimeFormat.format(entries.get(i).playtime()))));
        }
    }

    /**
     * /playrewards set and reset. For an online player the cached data changes together with the database (edge 11).
     *
     * @param seconds the new playtime, or null to reset everything
     */
    void adminChange(CommandSender sender, String name, Long seconds) {
        Player online = getServer().getPlayerExact(name);
        Session session = online == null ? null : sessions.get(online.getUniqueId());
        if (session != null) {
            applyChange(sender, session.uuid, session.name, seconds);
            return;
        }
        then(storage.find(name), (found, error) -> {
            if (error != null) {
                sender.sendMessage(messages.get("admin-failed", Map.of("error", String.valueOf(error.getMessage()))));
            } else if (found.isEmpty()) {
                sender.sendMessage(messages.get("player-unknown", Map.of("player", name)));
            } else {
                applyChange(sender, found.get().uuid(), found.get().name(), seconds);
            }
        });
    }

    private void applyChange(CommandSender sender, UUID uuid, String name, Long seconds) {
        // queued after every save sent so far, so the database ends up with exactly this value
        CompletableFuture<Void> write = seconds == null ? storage.reset(uuid) : storage.setPlaytime(uuid, seconds);
        Session session = sessions.get(uuid); // also a player who joined while the name was looked up
        if (session != null) {
            session.playtime = seconds == null ? 0 : seconds;
            session.unsaved = 0;
            if (seconds == null) {
                session.streak = 0;
                session.lastDaily = null;
                session.milestones.clear();
            }
            if (!session.loaded && session.loading != null) {
                startLoad(session, storage.load(uuid, name, clock.instant())); // the running load returns old data
            }
            if (session.loaded) {
                publish(session);
            }
        }
        then(write, (ignored, error) -> {
            if (error != null) {
                sender.sendMessage(messages.get("admin-failed", Map.of("error", String.valueOf(error.getMessage()))));
                return;
            }
            refreshTop(); // an offline player's change shows at once, not after top-refresh
            if (seconds == null) {
                sender.sendMessage(messages.get("reset-done", Map.of("player", name)));
            } else {
                sender.sendMessage(messages.get("set-done", withPlayer(name, seconds)));
            }
        });
    }

    private static Map<String, Object> timePlaceholders(long seconds) {
        return Map.of("time", TimeFormat.format(seconds), "hours", seconds / 3600);
    }

    private static Map<String, Object> withPlayer(String name, long seconds) {
        return Map.of("player", name, "time", TimeFormat.format(seconds), "hours", seconds / 3600);
    }

    // --- files ---

    /**
     * Loads config.yml and messages.yml. All or nothing: if either file is broken YAML, everything stays as it was.
     *
     * @return null on success, otherwise a short "file: reason" description
     */
    String reloadFiles() {
        YamlConfiguration configYaml;
        YamlConfiguration messagesYaml;
        try {
            configYaml = loadYaml("config.yml");
            messagesYaml = loadYaml(MESSAGES_FILE);
        } catch (InvalidConfigurationException e) {
            getLogger().warning(e.getMessage() + System.lineSeparator() + e.getCause().getMessage());
            return e.getMessage();
        }
        messagesYaml.setDefaults(bundledMessages);
        PluginConfig parsed = PluginConfig.parse(configYaml, getLogger()::warning);
        if (storage != null && !parsed.storageType().equals(config.storageType())) {
            getLogger().warning("storage.type changed: restart the server to apply it.");
        }
        config = parsed;
        messages = new Messages(messagesYaml);
        return null;
    }

    /** Unlike YamlConfiguration.loadConfiguration, this fails on broken YAML instead of returning an empty config. */
    private YamlConfiguration loadYaml(String name) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(new File(getDataFolder(), name));
        } catch (IOException | InvalidConfigurationException e) {
            String reason = String.valueOf(e.getMessage()).lines().findFirst().orElse("");
            throw new InvalidConfigurationException(name + ": " + reason, e);
        }
        return yaml;
    }
}
