package cz.mmartis.playrewards;

import cz.mmartis.playrewards.logic.Activity;
import cz.mmartis.playrewards.storage.Storage;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** One online player's data. Main thread only, except {@link #activity} (async chat marks activity). */
final class Session {

    final UUID uuid;
    final String name;

    /** False until the database answered: no time is counted or saved, so the stored record is never overwritten. */
    boolean loaded;
    /** The load in progress, or null. */
    CompletableFuture<Storage.PlayerData> loading;

    long playtime;
    /** Playtime not handed to the storage yet. */
    long unsaved;
    int streak;
    LocalDate lastDaily;
    /** Claimed milestones, including claims still waiting for the database. */
    final Set<String> milestones = new HashSet<>();
    volatile Activity activity;
    /** A daily claim is waiting for the database: further clicks are ignored. */
    boolean claiming;

    Session(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    void load(Storage.PlayerData data, Activity newActivity) {
        playtime = data.playtime();
        unsaved = 0;
        streak = data.streak();
        lastDaily = data.lastDaily();
        milestones.clear();
        milestones.addAll(data.milestones());
        activity = newActivity;
        loaded = true;
    }
}
