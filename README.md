# PlayRewards

Active playtime tracking for Paper servers, with AFK detection, rewards for playtime milestones, a 7-day daily reward streak in a menu, a top list and PlaceholderAPI placeholders. Data in SQLite (no setup) or MySQL.

<!-- TODO before release: record docs/demo.gif (/daily menu, claim day 1, /playtime, under 15 s) and uncomment the next line -->
<!-- ![demo](docs/demo.gif) -->

## Features
- Counts only active time: a player who does not move, turn, chat or use a command for 5 minutes (configurable) is AFK, and AFK time is not counted.
- Milestones: console commands run once when a player reaches 1h, 10h or any time you set.
- `/daily` opens a menu with a 7-day streak: claim once per calendar day in your time zone; missing a day starts again at day 1.
- `/playtime top` and placeholders show the top 10; online players are shown live, not only what was saved.
- Every database query runs off the main thread, so a slow database never lags the server.
- No lost playtime on a restart, and at most `save-interval` (default 5 min) on a crash. If the database goes away, playtime is kept in memory and saved when it is back.
- A double click, or two menus open at once, can never claim a reward twice: claims are atomic in the database.

## Requirements
- Paper 26.3 (not tested on other versions or server software)
- Java 25
- Optional: [PlaceholderAPI](https://modrinth.com/plugin/placeholderapi) for the placeholders
- Optional: a MySQL server (MySQL 8 tested). SQLite needs nothing.

## Installation
1. Stop the server.
2. Put `PlayRewards-0.1.0.jar` into the `plugins` folder.
3. Start the server. The config files and the SQLite database `data.db` are created in `plugins/PlayRewards/`.
4. Edit the milestones and daily rewards in `config.yml`, then run `/playrewards reload`.

**MySQL:** create an empty database, set `storage.type: mysql` and the `storage.mysql` settings in `config.yml`, then restart. The tables are created on the first start. The database user needs CREATE, ALTER, SELECT, INSERT, UPDATE and DELETE on that database. Data is not copied when you switch between SQLite and MySQL.

## Commands and permissions
| Command | What it does | Permission | Default |
|---|---|---|---|
| `/playtime` | Your playtime | `playrewards.playtime` | everyone |
| `/playtime <player>` | Another player's playtime, also offline | `playrewards.playtime.others` | operators |
| `/playtime top` | Top 10 by playtime | `playrewards.top` | everyone |
| `/daily` | Daily reward menu | `playrewards.daily` | everyone |
| `/playrewards set <player> <time>` | Sets a player's playtime, e.g. `10h30m` | `playrewards.admin` | operators |
| `/playrewards reset <player>` | Playtime 0, no streak, milestones can be earned again | `playrewards.admin` | operators |
| `/playrewards reload` | Reloads `config.yml` and `messages.yml` | `playrewards.admin` | operators |

## Configuration
Every option has a comment in `config.yml` itself. Times are a number with a unit, combined without spaces: `30m`, `10h`, `1h30m`, `2d`.

| Option | What it does | Default |
|---|---|---|
| `storage.type` | `sqlite` or `mysql` (needs a restart) | `sqlite` |
| `storage.mysql.*` | `host`, `port`, `database`, `username`, `password` | `localhost`, `3306`, `playrewards`, `root`, empty |
| `save-interval` | How often playtime is written; the most a crash can lose | `5m` |
| `afk.timeout` | Inactivity before a player counts as AFK | `5m` |
| `afk.count-afk` | `true` = AFK time counts too | `false` |
| `timezone` | When a new day starts for `/daily`, e.g. `Europe/Prague`; empty = the server's | `Europe/Prague` |
| `top-refresh` | How often offline players in the top list are reloaded | `5m` |
| `milestones.<name>` | `after` (a time) and `commands` (`%player%` = name) | `first-hour`, `ten-hours` |
| `daily-rewards.1` ... `7` | `description` (shown in the menu, MiniMessage) and `commands` | bread, torches, ... diamonds |

All texts, including the menu item names and lore, are in `messages.yml` in [MiniMessage](https://docs.advntr.dev/minimessage/format.html) format.

Milestones are remembered by their name, so changing `after` later never gives one twice; renaming a milestone makes it a new one. A wrong value falls back to its default and the console says which and why. A broken YAML file keeps the previous configuration on `/playrewards reload`; at startup it disables the plugin, so a typo can never switch a MySQL server to a local SQLite file.

## Placeholders
Requires PlaceholderAPI. Without it the plugin works the same, just without placeholders. Player placeholders are empty for players who are not online.

| Placeholder | Value |
|---|---|
| `%playrewards_playtime%` | Active playtime, e.g. `5h 3m` |
| `%playrewards_hours%` | Whole hours of playtime |
| `%playrewards_streak%` | Current daily streak, 0 once a day was missed |
| `%playrewards_daily_available%` | `true` when today's reward can be claimed |
| `%playrewards_next_milestone%` | Time left to the next milestone; empty when all are reached |
| `%playrewards_top_<n>_name%` | Name at rank n (1-10) |
| `%playrewards_top_<n>_time%` | Playtime at rank n (1-10) |

## Data
Tables `players` (UUID, name, playtime, streak, last daily claim, last seen) and `claimed_milestones`, plus `schema_version` for future updates. Playtime is written as an increment, never overwritten, and the data is keyed by UUID, so a name change keeps everything.

When the player joins, the data is loaded before the join finishes. If the database does not answer within 5 seconds, the player joins anyway; their time is not counted until the data loads, and their record is never overwritten.

## Known limits
- Several servers on one MySQL database: designed for it (increments, atomic claims), but **experimental**, not tested on a live network.
- If the connection breaks exactly while a milestone is being saved, the database may record it while the server never hears back; that milestone's reward is then not given.
- Players who join while the database is down are counted once it is back.
- No migration between SQLite and MySQL, no import from other plugins.
- Paper 26.3 only, no Folia.

## Planned
Repeating milestones, admin `add`/`remove`, clicks as activity, import from other playtime plugins, PostgreSQL/MariaDB drivers, a web page, Folia, AFK kick, an in-game reward editor.

## Support
Found a bug? [Open an issue](../../issues). Need a custom plugin? Contact me through my GitHub profile.

## Licence
MIT. See `LICENSE`. The jar includes [HikariCP](https://github.com/brettwooldridge/HikariCP) under the Apache License 2.0; its licence text is in `src/main/resources/META-INF/licenses/HikariCP-LICENSE.txt` and in the jar under `META-INF/licenses/`.
