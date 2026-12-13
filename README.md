# Stats Explorer (Fabric mod)

A server-side Fabric mod for Minecraft 26.3 that shows the statistics of every player who ever joined the server on
a web page, served on its own port (like dynmap). It is the web version of the desktop Minecraft Statistics Explorer.

- One tab per statistic category (custom, mined, broken, dropped, used, crafted, picked_up, killed, killed_by), each
  with the server record, record holder and server total of every statistic.
- Click a statistic to see every player's value; time and distance statistics also get a readable formatted value.
- Online players' stats are live: they are copied from the server's memory at most every 10 seconds, and only while
  someone has the page open.
- Player names come from the server itself (online players, then `usercache.json`), then from the mod's own cache,
  and only then from the Mojang API, at most one request per second.
- Bots (Carpet fake players) are recognised, shown grayed out with a "bot" tag, and can be hidden. With bots hidden,
  records and totals count real players only. Bots from before the mod was installed can be marked by hand.
- Optional password, with HTTPS.

Clients do not need the mod. It also runs in singleplayer.

## Requirements

- Minecraft 26.3 server with Fabric Loader 0.20.1+ and Fabric API
- Java 25

## Usage

Put the jar from `build/libs/` in the server's `mods` folder and start the server. Then open
`http://<server-address>:8124/`.

### Commands

Need operator level 4, or the server console.

| Command | What it does |
|---|---|
| `/mse setpassword <password>` | Sets the page password. Everyone logged in is logged out. |
| `/mse setpassword` | Removes the password: the page becomes public. |
| `/mse reloadcache` | Looks up every player's name from the Mojang API again, one per second (offline-mode UUIDs are skipped). |
| `/mse markbot <player>` | Marks a player (name or UUID) as a bot. If they ever join as a real player, they become a player again. |
| `/mse markplayer <player>` | Marks a player as a real player, e.g. one wrongly counted as a bot. |
| `/mse bots` | Lists everyone currently counted as a bot. |

## Files

Everything lives in `<server>/config/stats-explorer/`:

| File | Contents |
|---|---|
| `stats-explorer.properties` | Settings (port, HTTPS, refresh interval, ...). Created with comments on first start; changes need a restart. |
| `auth.properties` | Password hash (PBKDF2-HMAC-SHA256, 600 000 iterations, random salt). Written by `/mse setpassword`. |
| `cache/profiles.json` | Cached player names and when each was last confirmed. |
| `cache/sessions.json` | Login sessions (only SHA-256 hashes of the tokens). They expire after 90 days. |
| `https/` | Self-signed certificate, if HTTPS is on without a certificate of your own. |

## Bots

The mod records, for every UUID, whether it has joined as a Carpet bot or as a real player
(`seenAsBot` / `seenAsPlayer` in `cache/profiles.json`), and decides:

1. **Joined as a real player at least once** (or `/mse markplayer`): a player, even if it is also spawned as a bot,
   which happens to most players (e.g. to AFK at a farm).
2. **Only ever joined as a bot** (or `/mse markbot`): a bot. A later real join turns it into a player.
3. **Never seen joining** (stats from before the mod was installed): a bot if it has an offline-mode UUID and the
   server is in online mode, where real players always have Mojang UUIDs (`bots.offline-uuids-are-bots`); otherwise a
   player. Mark old bots that used a real player's name with `/mse markbot`.

Details:

- A bot with a made-up name (`/player 1 spawn`) gets an offline-mode UUID, made from its name. Its name comes from the
  server's `usercache.json` and then the mod's cache, never from Mojang, so it is kept forever.
- A bot with a real player's name (`/player ilmango spawn`) gets that player's real UUID, so the game counts its stats
  in the same file as the real player's. They cannot be separated.
- Carpet shadows (`/player <name> shadow`) are real players and do not change anything.

## Security

- Without a password the page is public, like dynmap.
- With a password, after 3 wrong passwords in a row from one IP, each further wrong password locks that IP out for
  10 s, doubling each time, up to 1 hour.
- The browser keeps only a session cookie (`HttpOnly`, `SameSite=Strict`, and `Secure` over HTTPS), never the password.
- Turn on HTTPS (`https.enabled=true`) so the password and cookie are encrypted. Point `https.certificate` and
  `https.private-key` at PEM files (e.g. Let's Encrypt's `fullchain.pem` and `privkey.pem`), or leave them empty for a
  self-signed certificate, which makes browsers show a warning the first time. A renewed certificate is picked up on
  the next restart.
- Behind a reverse proxy that handles HTTPS, set `web.bind-address=127.0.0.1` and `web.trust-proxy=true`.

## Building

```bash
./gradlew build
```

Runs the unit tests and puts the mod jar in `build/libs/`. To try it in a development server, run `./gradlew runServer`
(the server folder is `run/`; accept the Minecraft EULA in `run/eula.txt` first).

## Project structure

- `com.wt.mse.services`: parsing and presentation logic carried over from the desktop app
- `com.wt.mse.stats`: live stats snapshots (files on disk plus online players' in-memory stats)
- `com.wt.mse.profile`: player name resolution and cache
- `com.wt.mse.auth`: password, sessions, login lockout
- `com.wt.mse.web`: the HTTP(S) server and JSON API; the page itself is in `src/main/resources/web/`
- `com.wt.mse.mixin`: exposes the game's `ServerStatsCounter.toJson()`
