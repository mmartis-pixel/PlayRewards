# Modrinth page: PlayRewards

Copy the parts below into the Modrinth project form.

**Name:** PlayRewards (working name: check on Modrinth that it is free before publishing)
**Summary (max 256 chars):** Active playtime for Paper with AFK detection, rewards for playtime milestones, a 7-day daily reward streak in a menu, a live top list and PlaceholderAPI. SQLite or MySQL, all queries off the main thread.
**Categories:** Management, Utility
**Environment:** Server only
**Loaders / versions:** Paper, 26.3
**Dependencies:** PlaceholderAPI (optional)

## Description (paste as the project body)

PlayRewards rewards players for the time they actually play, and comes back for more every day.

**For players**
- `/playtime` shows your active playtime; AFK time is not counted.
- Reach a milestone (1 hour, 10 hours, anything you set) and get a reward right away.
- `/daily` opens a menu with a 7-day streak: claim once a day, keep the streak going for the best rewards.
- `/playtime top` shows the top 10, with online players live.

**For admins**
- SQLite works out of the box; switch to MySQL with a few lines in `config.yml`.
- Rewards are console commands with `%player%`, so any economy, crates or rank plugin works.
- Commented `config.yml`, every text and menu item in `messages.yml` with MiniMessage colours, `/playrewards reload` without a restart.
- `/playrewards set` and `reset` to fix a player's data.

**Safe with your data**
- Every database query runs off the main thread; a slow database never lags the server.
- Nothing is lost on a restart, at most 5 minutes (configurable) on a crash.
- If MySQL goes away, playtime is kept in memory and saved when it is back, with one warning instead of a flood.
- A double click can never claim a reward twice: claims are atomic in the database.
- Milestones are stored by name, so changing their time later never gives one twice.

**Placeholders** (with PlaceholderAPI): `%playrewards_playtime%`, `%playrewards_hours%`, `%playrewards_streak%`, `%playrewards_daily_available%`, `%playrewards_next_milestone%`, `%playrewards_top_<1-10>_name%`, `%playrewards_top_<1-10>_time%`.

**Requirements:** Paper 26.3, Java 25. PlaceholderAPI and MySQL are optional.

**Permissions:** `playrewards.playtime`, `playrewards.top`, `playrewards.daily` (everyone), `playrewards.playtime.others` and `playrewards.admin` (operators).

**Experimental:** several servers sharing one MySQL database are designed for, but not tested on a live network.

**Not included (yet):** repeating milestones, import from other playtime plugins, PostgreSQL, Folia, AFK kick.

Source code, issues and full documentation: see the GitHub link on this page.
