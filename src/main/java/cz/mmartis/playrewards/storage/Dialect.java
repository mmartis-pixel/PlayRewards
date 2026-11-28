package cz.mmartis.playrewards.storage;

/** The SQL that differs between databases; everything else in {@link Storage} is shared. */
enum Dialect {

    SQLITE(
            "INSERT INTO players (uuid, name, last_seen) VALUES (?, ?, ?)"
                    + " ON CONFLICT (uuid) DO UPDATE SET name = excluded.name, last_seen = excluded.last_seen",
            "INSERT OR IGNORE INTO claimed_milestones (uuid, milestone_id, claimed_at) VALUES (?, ?, ?)"),

    // VALUES(col) is deprecated in MySQL 8 but still works, and unlike the newer row alias also on MariaDB
    MYSQL(
            "INSERT INTO players (uuid, name, last_seen) VALUES (?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE name = VALUES(name), last_seen = VALUES(last_seen)",
            "INSERT IGNORE INTO claimed_milestones (uuid, milestone_id, claimed_at) VALUES (?, ?, ?)");

    /** Parameters: uuid, name, last_seen. Creates the row or updates only name and last_seen. */
    final String upsertPlayer;
    /** Parameters: uuid, milestone_id, claimed_at. Inserts nothing (0 rows) when already claimed. */
    final String insertMilestone;

    Dialect(String upsertPlayer, String insertMilestone) {
        this.upsertPlayer = upsertPlayer;
        this.insertMilestone = insertMilestone;
    }
}
