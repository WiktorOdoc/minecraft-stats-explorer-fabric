# Stats Explorer (Fabric mod)

A server-side Fabric mod that shows your players' statistics on a web page, served on its own port (like dynmap).
It is the web version of the desktop Minecraft Statistics Explorer.

- Records, record holders and server totals for every statistic
- A ranking of all players for each statistic, including players who are offline
- Live stats of online players
- Player names and heads
- Carpet bots are tagged and can be hidden
- Optional password and HTTPS

## Installation

Requires Minecraft 26.1+, Java 25, Fabric Loader 0.20.1+ and Fabric API. Clients do not need the mod, and it also works
in singleplayer.

1. Put the jar in the `mods` folder and start the server.
2. Open port 8124 (TCP) in your firewall or hosting panel.
3. Go to `http://<server-address>:8124/`.

## Using the page

- Pick a category, then click a statistic to see its ranking. Click a column header to sort.
- **Players** lists everyone, online players first, with how many statistics they have, how many records they hold (shared ones included) and their dominant statistic:
  the one where they hold the largest share of the server total.
- Click a player's name or head to open their profile: their skin in 3D, play time, number of records held, all of the player's statistics,
  their most dominant statistics (**Show more** adds more), links to their NameMC and laby.net pages.
- **Totals** combines statistics: the distance moved by every means, everything mined, dropped, crafted, etc. Totals do not count towards
  records, total stats or dominant stats.
- **Averages** has average life duration, average session duration,
  player K/D, and overall K/D. In both K/D. Instead of a total there is the server average (quotient of total server values, not average of ratios), and instead of % of total there is rank.
- **Bots** shows or hides bots. While they are hidden, records and totals only count real players.
- **Zeros**, shown on a statistic's ranking, shows or hides players with a value of 0.
- **Live** keeps the page updated.
- A gray square instead of a head means the skin is still loading (can take a while when first loading the mod on a large server).

## Bots

Carpet bots are detected when they join. Someone who has also joined as a real player counts as a player.

For stats from before the mod was installed, bots with made-up names are detected on online-mode servers. You can mark
the others with `/mse markbot`, or on the page:

1. Set `web.allow-editing=true` and restart the server. Set a password first, otherwise any visitor can edit.
2. Open a ranking (`play_time` has practically everyone) with **Bots** ticked.
3. Hold **left Shift**, point at a player and click **Mark as bot** or **Mark as player**.
4. When you are done, set it back to `false` and restart.

A player marked as a bot becomes a player again when they really join. A player's profile also has a button to mark
them.

## OG nicks

Someone who changed their name after they stopped playing shows up under the new one. With `web.allow-editing=true`,
**Add OG nick** on their profile saves the name they were known by; `/mse setognick` does the same without it. It shows on the profile and when pointing at their
name in the tables, and the player filters find it. Save an empty one to remove it. It is kept in `profiles.json`.

For a player with no name and an offline-mode UUID, the mod checks whether what you enter is the name that UUID was
made from (capitals matter). If it is, it becomes their name instead of an OG nick.

## Stats near the game's limit

Minecraft cannot count a statistic past 2,147,483,647; it stays there. If you lower such a value in a player's stats
file so it can keep counting, add what you took off with `/mse add`, and records, totals and rankings stay right:

```
/mse add Steve custom:aviate_one_cm 2000000000
```

Only the pages' displayed value changes, not the stats file or the game's statistics screen. The amounts are kept in
`config/stats-explorer/cache/stat-adjustments.json`.

## Commands

These need operator level 4 or the server console.

| Command | What it does |
|---|---|
| `/mse setpassword <password>` | Sets or changes the page's password and logs everyone out |
| `/mse setpassword` | Removes the password |
| `/mse markbot <player>` | Marks a player (name or UUID) as a bot |
| `/mse markplayer <player>` | Marks a bot as a real player |
| `/mse bots` | Lists all bots |
| `/mse setognick <player> <ognick>` | Sets a player's OG nick; without `<ognick>` it removes it |
| `/mse reloadcache` | Updates all names and skins from Mojang |
| `/mse add <player> <category:stat> <amount>` | Adds an amount to a statistic on the page (negative takes it back) |
| `/mse adjustments` | Lists everything added with `/mse add` |

## Configuration

The settings are in `config/stats-explorer/stats-explorer.properties`, each with an explanation. Restart the server
after changing them.

- **Port:** `web.port`
- **HTTPS:** set `https.enabled=true`, then open the page with `https://`. Without your own certificate a self-signed
  one is created, which browsers warn about.
- **Reverse proxy:** set `web.bind-address=127.0.0.1` and `web.trust-proxy=true`, and have the proxy send
  `X-Forwarded-For`.
- **Velocity or BungeeCord in online mode:** set `bots.offline-uuids-are-bots=true`.

When moving the server, keep `config/stats-explorer/`: it also stores the known names and who is a bot.

## Limitations

- Stats files from before Minecraft 1.13 are not supported.
- A bot with a real player's name shares that player's stats, so they cannot be separated.
- Old bots may show a UUID instead of a name until they join again.

## Building

Run `./gradlew build`. The jar is created in `build/libs/`.

## Utilities

Console scripts for finding the nicks behind UUIDs, mainly offline-mode ones, are described in
[scripts/SCRIPTS.md](scripts/SCRIPTS.md).

## License

[MIT](LICENSE). Skins, including the default Steve skin, are downloaded from Mojang and are not covered by this license.

