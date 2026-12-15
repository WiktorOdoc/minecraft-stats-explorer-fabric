# Stats Explorer (Fabric mod)

A server-side Fabric mod for Minecraft 26.1 and newer that shows the statistics of every player who ever joined the server on
a web page, served on its own port (like dynmap). It is the web version of the desktop Minecraft Statistics Explorer.

- One tab per statistic category (custom, mined, broken, dropped, used, crafted, picked_up, killed, killed_by), each
  with the server record, record holder and server total of every statistic.
- Click a statistic to see every player's value; time and distance statistics also get a readable formatted value.
- Online players' stats are live: they are copied from the server's memory at most every 10 seconds, and only while
  someone has the page open.
- Player names come from online players, then from the mod's own cache, and only then from the Mojang API, at most
  one request per second. `usercache.json` is read once at server start, just to fill in names the mod does not know.
  Bot names of up to 3 characters can also be worked out from the bot's UUID.
- Stats files from 1.13 and newer are converted to current stat names (grass to short_grass, ...) in memory at server
  start, with Minecraft's DataFixer. The files are not changed. Files from before 1.13 are not supported.
- Each player's head (face and hat layer of their skin) is shown left of their name. Skins come from online players'
  profiles, then the mod's cache, then the Mojang API (the same request as the name). Bots without a Mojang account
  show a bot icon, players without a skin (e.g. deleted accounts) the classic beardless Steve.
- Bots (Carpet fake players) are recognised, shown grayed out with a "bot" tag, and can be hidden. With bots hidden,
  records and totals count real players only. Bots from before the mod was installed can be marked by hand.
- Optional password, with HTTPS.

Clients do not need the mod. It also runs in singleplayer.

## Requirements

- Minecraft 26.1 or newer (tested on 26.3; built against 26.1, 26.3 and 26.4) with Fabric Loader 0.20.1+ and Fabric API. Newer versions are not blocked, so the mod keeps loading after game updates.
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
| `/mse reloadcache` | Looks up every player's name and skin from the Mojang API again, one per second (offline-mode UUIDs are skipped). |
| `/mse markbot <player>` | Marks a player (name or UUID) as a bot. If they ever join as a real player, they become a player again. |
| `/mse markplayer <player>` | Marks a player as a real player, e.g. one wrongly counted as a bot. |
| `/mse bots` | Lists everyone currently counted as a bot. |

## Files

Everything lives in `<server>/config/stats-explorer/`:

| File | Contents |
|---|---|
| `stats-explorer.properties` | Settings (port, HTTPS, refresh interval, ...). Created with comments on first start; settings from newer versions are appended to it on start. Changes need a restart. On Windows write paths with `/`. |
| `auth.properties` | Password hash (PBKDF2-HMAC-SHA256, 600 000 iterations, random salt). Written by `/mse setpassword`. |
| `cache/profiles.json` | Cached player names and skins (texture hashes), and when each was last confirmed. Saved every 5 minutes when changed, within seconds when who is a bot changes, and on shutdown. A damaged file is renamed to `profiles.json.damaged-<time>`, never overwritten. |
| `cache/skins/` | Downloaded skin images, named by texture hash. Never downloaded twice; safe to delete. |
| `cache/sessions.json` | Login sessions (only SHA-256 hashes of the tokens). They expire after 90 days. |
| `https/` | Self-signed certificate, if HTTPS is on without a certificate of your own. |

## Skins

A skin is looked up the same way as a name, minus `usercache.json`, which has no skins: an online player's profile
carries their current skin; otherwise the mod's cache is used, and a skin not confirmed for `profiles.recheck-days` is
looked up from the Mojang API again. The skin image itself is downloaded once from `textures.minecraft.net` and kept in
`cache/skins/`. Opening a `/heads/` URL never downloads anything, it only serves heads the mod already has.

Every Mojang account has a skin in its profile, including players who picked Steve, Alex or another default skin in
the launcher, so those show like any other skin. Bots without a Mojang account show a bot icon. The classic beardless
Steve means there is no skin to get: Mojang no longer has the account, or it is a real player with an offline-mode UUID.
That skin is downloaded from `textures.minecraft.net` like the others. A deleted account whose skin the mod already knows
keeps it. A gray square means the skin is still waiting to be looked up or downloaded,
or that this failed and will be tried again.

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
  join and the mod's cache (or `usercache.json`, if the mod never saw it join), never from Mojang, so it is kept forever.
- If nothing knows the name of an offline-mode UUID, the mod once tries every name of up to 3 characters against it,
  when it loads the stats, and saves the result in `cache/profiles.json`. Longer names stay unknown until the bot joins.
  Carpet sometimes lowercases a name before hashing it, so T1 can show as t1 until it joins, and one bot can have two
  UUIDs with separate stats (`t1` and `T1`).
- A bot with a real player's name (`/player ilmango spawn`) gets that player's real UUID, so the game counts its stats
  in the same file as the real player's. They cannot be separated.
- Carpet shadows (`/player <name> shadow`) are real players and do not change anything.

## Security

- Without a password the page is public, like dynmap.
- A request is cut off after `web.request-timeout-seconds` (3 by default), so slow connections cannot block the page.
- With a password, after 3 wrong passwords in a row from one IP, each further wrong password locks that IP out for
  10 s, doubling each time, up to 1 hour.
- The browser keeps only a session cookie (`HttpOnly`, `SameSite=Strict`, and `Secure` over HTTPS), never the password.
- Turn on HTTPS (`https.enabled=true`) so the password and cookie are encrypted. Point `https.certificate` and
  `https.private-key` at PEM files (e.g. Let's Encrypt's `fullchain.pem` and `privkey.pem`), or leave them empty for a
  self-signed certificate, which makes browsers show a warning the first time. A renewed certificate is picked up on
  the next restart.
- Behind a reverse proxy that handles HTTPS, set `web.bind-address=127.0.0.1` and `web.trust-proxy=true`. The proxy
  must add the visitor's IP to the end of `X-Forwarded-For` (or replace it). If the port can also be reached directly,
  that header can be forged and the login lockout avoided.
- If you knowingly use plain HTTP with a password, `web.http-warnings=false` hides the warnings about it (server log,
  `/mse setpassword`, login page).

## Building

```bash
./gradlew build
```

Runs the unit tests and puts the mod jar in `build/libs/`. To try it in a development server, run `./gradlew runServer`
(the server folder is `run/`; accept the Minecraft EULA in `run/eula.txt` first).

## Project structure

- `com.wt.mse.services`: parsing and presentation logic carried over from the desktop app
- `com.wt.mse.stats`: live stats snapshots (files on disk plus online players' in-memory stats)
- `com.wt.mse.profile`: player names and skins, their cache, and skin downloads
- `com.wt.mse.auth`: password, sessions, login lockout
- `com.wt.mse.web`: the HTTP(S) server and JSON API; the page itself is in `src/main/resources/web/`
- `com.wt.mse.mixin`: reports joins, and exposes players' stat maps and the location of `usercache.json`

## License

[MIT](LICENSE). The Steve skin and players' skins are not part of the mod and not covered by its license: the mod
downloads them from Mojang's texture server at runtime. The Steve skin belongs to Mojang.
