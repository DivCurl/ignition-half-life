# Deployment

[← Back to the README](../README.md)

Running the module on a gateway: the game data and game code, installing, settings, multiplayer,
stats and game events as tags, what the module keeps on disk, and the Docker test gateway.

- [Game data](#game-data)
- [Game code](#game-code)
- [Installing](#installing)
- [Admin Settings](#admin-settings)
- [Diagnostics and metrics](#diagnostics-and-metrics)
- [Multiplayer](#multiplayer)
- [Stats and the leaderboard](#stats-and-the-leaderboard)
- [Game events as tags](#game-events-as-tags)
- [The demo](#the-demo)
- [On the gateway](#on-the-gateway)
- [Test gateway in Docker](#test-gateway-in-docker)

---

## Game data

The module needs the `valve` folder of your Half-Life install in the gateway's
`user-lib/halflife/valve/` (`/usr/local/bin/ignition/user-lib/halflife/valve` in the Docker image).

```
scripts/import-game-data.ps1 "C:\Program Files (x86)\Steam\steamapps\common\Half-Life"
```

This writes `assets/halflife-data/valve` (about 480 MB, with lower-case names and without the
game's own Windows, Linux and macOS libraries), and `assets/halflife-data/valve_hd` when the install
has it. Copy both folders to the gateway's `user-lib/halflife/`. `import-game-data.sh` does the
same, but the PowerShell one is much faster: seconds rather than minutes.

**HD models.** `valve_hd` is Gearbox's High Definition pack (115 files, 9 MB), and a default Steam
install of Half-Life includes it. With it on the gateway, the start page's Player bar offers
**Models: HD** or **Original**, kept per browser. HD is the default, so a first visit downloads a
6.4 MB pack more (about 22 MB rather than 16 before play); a player who picks Original keeps that
choice and skips the pack. Without `valve_hd` the setting shows Original and HD can't be picked.
There's no admin switch: to keep HD off a gateway, leave `valve_hd` out. Matches don't care: their
server keeps the original models, and HD and Original players can play together.

The module notices data copied in later, waits for the copy to finish, and builds its packs. New or
changed data gets new packs without a restart.

---

## Game code

Half-Life's game code (hlsdk-portable) isn't in the module. It's under Valve's Half Life 1 SDK
License, which isn't compatible with the GPL the module is under, so it isn't released: you build
it from the same release's source ([Install](install.md#3-build-the-game-code),
[Building](building.md#the-game-code)) and copy `build/gamecode/` to `user-lib/halflife/gamecode/`:

| File (in `user-lib/halflife/gamecode/`) | What |
|---|---|
| `hl_emscripten_wasm32.wasm`, `client_emscripten_wasm32.wasm` | The game's server and client libraries, served to the browsers (single player runs the server in the browser) |
| `hl.so` | The multiplayer server's game code, run on the gateway |
| `gamecode.properties` | Its own list: each file's size and SHA-256, and the hash of the source it was built from |
| `README.txt`, `licenses/` | What it is, its terms, and its license texts |

The module knows each file's size and SHA-256 from its own build and uses the game code when every
file matches. Game code you built yourself from the same version's source differs in its bytes, so
the module takes that too, when its own list carries the same source hash and its files match that
list. Another release's game code may not even load in this engine. Until it matches,
the start page shows **Game Data: No game code**, with what's wrong (missing, incomplete, or from
another version), and `/health` says `"status":"no game code"`. The packs build meanwhile, and the
game code is picked up within 10 seconds of arriving, without a restart.

Once the module has checked the game code, it keeps those bytes until it restarts, so the
browsers and the multiplayer server always run the same version. Replacing the files takes effect at
the next restart, which an upgrade does anyway.

**Terms.** The game code is for personal, non-commercial use only (the README's
[License](../README.md#license) section). Personal use means your own gateway, not your employer's
or a customer's, on a private network, not open to the internet, and no demos to clients. Don't
pass the game code on: whoever wants it builds their own. The gateway sends the engine and the game
code to each player's browser, so its admin is passing both on to their players. Do that only among
your own players, and at your own responsibility.

---

## Installing

Install the `-signed.modl` in the gateway (Config > Modules): the plain one on Ignition 8.3, the
`-ign2027-signed.modl` on 2027.x. It's signed with the project's own self-signed certificate, so
the gateway asks you to accept it. The release notes have its SHA-256 fingerprint to compare.

An unsigned build needs `-Dignition.allowunsignedmodules=true` on the gateway. Build the same
release's game code and copy it to `user-lib/halflife/gamecode/` ([Game code](#game-code)). Then open
`http://<gateway>:8088/system/halflife`.

For multiplayer, give the gateway a heap of 2 GB or more (`wrapper.java.maxmemory` in
`data/ignition.conf`). All testing was done with 3 GB.

---

## Admin Settings

The start page's **[Admin Settings]**:

| Setting | Default | What it does |
|---|---|---|
| Master password | None until set | Opens Admin Settings. The first visit asks for one, with the **setup code** from the gateway log (`setup code for the master password`; in Docker: `docker logs <container> \| grep "setup code"`). The code is new at every module start, so only someone who can read the log can take charge or reset a forgotten password. Stored as a salted PBKDF2 hash |
| Play password | Off | Needed to open the play page, download the game data, use the store and join matches. Players enter it once per browser; the pass lasts 30 days, across restarts and upgrades, or until the password changes. Case, spaces and dashes are ignored, and **Generate** makes an easy-to-read one. The logged-in admin never needs it |
| Storage per player | 256 MB (16 to 4096) | Saves and settings kept for each signed-in player or anonymous game, at most 300 files |
| Storage for all players | 4096 MB (64 to 1,048,576) | The most the gateway keeps for everyone together, so its disk can't fill up. A save over either limit is refused and the play page says so. When it's full, new players are refused too |
| Saves kept | 7 days (1 to 365, or Forever) | A signed-in player's saves are deleted this many days after their last game. The player and their settings stay, and their next sign-in says the saves were deleted. Anonymous games' saves go when the game ends |
| Game events as tags | Off | The matches' kills, suicides, frag limits and players as tags in `[GameHalfLife]`, and a second box for signed-in players' names in event texts (off). See [Game events as tags](#game-events-as-tags) |
| Trusted proxies | None | Reverse proxies in front of the gateway, by address or range (`10.20.0.0/24`). Their `X-Forwarded-For` and `X-Forwarded-Host` are believed, so lockouts and the per-address limits count each player rather than the proxy. A range of every address (`0.0.0.0/0`, `::/0`) is refused. The dialog shows the address the gateway sees for your own browser. See [Behind a reverse proxy](#behind-a-reverse-proxy) |

Settings live in `user-lib/halflife-settings.properties` and apply at once. That file also holds
the secret that signs play passes, the key players' ids are derived with, and the play password
itself in plain text (so the admin can see and share it). It's readable by the gateway's user only,
where the file system allows. Five wrong passwords from one address within 5 minutes lock that
address out for the rest of the window.

### Behind a reverse proxy

Two things need the proxy's help: knowing who each player is, and accepting the pages' own writes.

**Addresses.** Password lockouts, new players and the matches' per-address limits (under
[Multiplayer](#multiplayer)) count by the player's address. Without Trusted Proxies, everyone behind
the proxy has the proxy's address, so one player's five wrong guesses lock out the lot, and the
whole building gets two hosted matches. List the proxy and the gateway reads the player's address
from its `X-Forwarded-For`, from the right, stopping at the first address that isn't a listed proxy,
so an entry a client made up never counts. From anyone else the header is ignored.

Don't list addresses you don't control. A trusted proxy's word is believed, so a client inside a
range listed by mistake could pick its own address and slip the lockouts. That's why a range of
every address (`0.0.0.0/0` or `::/0`) is refused outright.

**Writes.** The pages' POSTs (starting and joining matches, sign-in, saves, settings) must carry an
`Origin` matching the host and port the browser asked for, or they get 403. This nginx setup works,
listed or not (tested with nginx 1.27: the HTTP checks with and without the proxy listed, a
single-player game, and a two-player deathmatch through it):

```nginx
map $http_upgrade $connection_upgrade {
    default upgrade;
    ''      close;
}
server {
    listen 80;
    location / {
        proxy_pass http://gateway-host:8088;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection $connection_upgrade;
        proxy_set_header Host $http_host;
        proxy_set_header X-Forwarded-Host $http_host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_read_timeout 300s;
        client_max_body_size 16m;
    }
}
```

The `Upgrade` lines are for the matches' WebSocket (`/system/halflife-ws`), and the body size is
for saves, which can reach 8 MB (nginx's default stops at 1 MB). The usual trap is the Host header:

| nginx's Host | Same-origin POSTs |
|---|---|
| `$http_host` (above) | Work, listed or not |
| `$host` | `$host` drops the port: works when the browser uses the default port (tested on 80). On another port, only with the proxy listed and an `X-Forwarded-Port` header with the port the browser uses, since a page on another port of the same host is another site |
| Left alone (nginx rewrites it to the gateway's address) | 403, unless the proxy is listed and sends `X-Forwarded-Host` |

Have the proxy set `X-Forwarded-Host` itself, as above, rather than pass on one a client sent.
Cookies get the `Secure` flag only when the gateway itself sees HTTPS.

---

## Diagnostics and metrics

Every play page sends the gateway a report of its session: download times, the time to the first
frame, level loads, waits for data, the frame rate, stalls and, in a match, the time to join and
any reconnects. A **stall** is a freeze of 250 ms or more while a map is on screen. The Players
table shows each page's stall count.

**Diagnostics** (the start page's Player bar, kept per browser) is for play testing, or for a
player reporting stutters. Nothing extra is recorded while it's off.

| Where | What |
|---|---|
| Play page bar | The stall count, and **F8: mark** |
| **F8** in the game | Marks a moment ("that felt wrong") with the time, map and frame rate |
| The metrics log | Each stall (up to 100 a page) with its length, the map and what the page was doing at the time |
| Gateway log | `Half-Life: PLAYER stall: N ms on MAP (...)`, at most 20 a minute |

The log is `user-lib/halflife/metrics/metrics.jsonl` (JSON lines, at most two files of 16 MB): the
reports, stalls and marks, each with the time and the browser's id, but no names or addresses.
`/system/halflife/health`, for the logged-in admin, adds a snapshot of what the gateway has served
and its CPU, heap and garbage collections.

---

## Multiplayer

A deathmatch's server runs on the gateway, inside the gateway's own Java process. Each player's
game runs in their browser and reaches the server through a WebSocket on the gateway's web port
(`/system/halflife-ws`). No other port is opened, and the play password, when set, applies to
matches too.

- **The first match** compiles the game server, which takes a few seconds (the start page says so).
  A gateway nobody plays multiplayer on never does this. Then the gateway warms the server up for
  up to 20 s, with a throwaway server and players of its own, so the Java runtime compiles its code
  before real players need it. It stops as soon as a match has a player. Until the Java runtime has
  run the server for a minute or so, a joining player holds the match up a little longer.
  `-Dhalflife.warmupSeconds=N` (in `ignition.conf`, `wrapper.java.additional`) changes the time;
  0 turns it off.
- **Each match** is one server thread at 100 frames a second: about a seventh of a core and 80 to
  120 MB of memory with six players moving and firing. Each player sends about 7 KB/s and receives
  about 9 KB/s.
- **Limits.** At most 4 matches run at once (a match counts until its server has stopped), and a
  browser can host one running match at a time (the admin may start more). A match ends when its
  host or the admin ends it, or after 10 minutes with nobody in it. The admin can keep one running
  when empty (Keep Running When Empty, on the start page while signed in as the admin).
- **Limits per address.** A browser is known by a cookie, which a script can make up by the
  hundred, so the matches also count per network address as the gateway sees it:

  | Limit | Per browser | Per address |
  |---|---|---|
  | Running matches it hosts (not the admin's) | 1 | 2 |
  | Join tickets waiting (each is used within a second or two) | 10 | 32 |
  | Browsers in matches at once, all matches together | (one) | 32 |

  Players behind one NAT share an address, so they share these too: two hosted matches and 32
  players at a time. So do players behind a reverse proxy, unless it's in Trusted Proxies (see
  [Behind a reverse proxy](#behind-a-reverse-proxy)). On a LAN where each player has their own
  address, they never come up. An IPv6 address counts by its /64 (one home or machine often has a
  whole /64), here and in the password and sign-in lockouts.
- **Names and links.** A signed-in player plays under their player name; an anonymous player gives
  one before joining. A match's Link (`/system/halflife/join?match=ID`) opens the start page, which
  asks for the name and joins. The Matches card (map, players' names, host) is shown to anyone who
  can open the start page, like the Players table; joining needs the play password when it's set.
- **Over the internet.** A steady link plays well, even a slow one: the game predicts the player's
  own moves, and shots land a round trip late. A lossy link (Wi-Fi, a congested uplink) makes other
  players and monsters stutter. Either way, a slow player doesn't slow the others down.
- **A match stays on its map.** At its frag or time limit the game starts the map again, so the
  players never need another map's data.
- **Files.** A joining page fetches every file the match's server uses that it doesn't have yet
  (from the gateway's packs, one file at a time) before its game goes on, so the server doesn't need
  to send files. With the gateway's own data the packs hold every one of them, so the server's
  downloads are only a fallback, for a file no pack holds (up to 16 MB waiting per player).
  `-Dhalflife.matchDownloads=false` (in `ignition.conf`, `wrapper.java.additional`) turns them off.
- **The gateway log** says when the server is compiled and warmed up, when each match starts and
  ends, and each stall (more than 100 ms between two of a match's frames). Each match's console is
  logged at debug level (`HalfLife.Module`), the game's own log lines (kills, players coming and
  going) with it. The match's log is never written to a file.

---

## Stats and the leaderboard

Signed-in players keep stats from their matches: kills, deaths and K/D against other players,
suicides apart (falls and your own grenades included), their best weapon, matches and time played.
They show as one line in the start page's Player bar, with a [Leaderboard] button. Anonymous
players keep nothing, and single player keeps nothing either: its saves are its record.

| What | Details |
|---|---|
| Where | `user-lib/halflife/players/<folder>/stats.properties`, a couple of KB per player with the last 20 matches. Deleting a player's folder deletes the stats with it; the saves sweep leaves them alone |
| When it's written | When the player leaves, at each new round of the map (after a frag or time limit) and when the match ends. A match that fails loses a round at most |
| Who counts | Only matches on the gateway, and only players who were signed in when they joined. A player is known by their browser's connection, never by the name typed in the game's console |
| What counts | A kill of another player is a kill, and their death. A suicide or a death to the world is a suicide, and doesn't touch K/D. In teamplay (if a `server.cfg` turns it on) a teammate's kill counts as neither |
| Leaderboard | Off for everyone until each player turns it on in the Leaderboard dialog. It lists the top 10 by kills, under the sign-in name. Like the Matches card, it's readable by anyone who can open the start page, with or without the play password |

Nothing to set up. The numbers are only as honest as the match: the server decides every hit, but
two accounts of one person can farm each other in a private match. They're casual numbers.

---

## Game events as tags

The matches' events can show up as Ignition tags, in a tag provider of the module's own,
`[GameHalfLife]`, for a project's own alarms, scripts and screens. A scoreboard in the break room, a
message when someone hits the frag limit, that sort of thing. Matches only: single player runs in
the browser, out of the gateway's sight. Off by default.

**Turning it on.** Admin Settings > Game Events as Tags > "Publish match events as tags in
[GameHalfLife]", then Save Changes. The provider shows up among the gateway's tag providers (and so
in the Designer's Tag Browser) at once. A second box, "Include signed-in players' names in event
texts", is off by default: without it, events say "a player". With it on, anyone who can read the
gateway's tags can see who played and when. Anonymous players are never named. The settings live
in `user-lib/halflife/game-tags.properties`.

**Turning it off** keeps the provider: every tag goes to Bad quality (`_Info/Enabled` false), and
anything a project put on the tags (alarms, tag event scripts) is kept. Off before it was ever on,
there's no provider at all.

**The tags.** Written at most once a second, each only when it changed, with the event's own time
as the timestamp. Counters start at 0 at each gateway start.

| Tag | Type | What |
|---|---|---|
| `_Info/About` | String | "Game data, not plant data", and what the provider is |
| `_Info/Enabled`, `_Info/PlayerNames` | Boolean | The two settings |
| `_Info/EventsLastSecond`, `_Info/DroppedEvents` | Int4, Int8 | Events in the last flush, events dropped past the queue's 2,000 |
| `Totals/MatchesRunning`, `PlayersOnline` | Int4 | Right now |
| `Totals/MatchesStarted`, `MatchesEnded`, `Kills`, `Deaths`, `Suicides` | Int8 | Counters across all matches. `Deaths` is every death: kills, suicides and deaths to the world |
| `Totals/KillsLast10s` | Int4 | Kills in the last 10 seconds, all matches |
| `Totals/FragLimitReached` | Boolean | Some match's leader has reached its frag limit, until that map starts again |
| `Totals/LastEvent`, `LastEventTime`, `EventSeq` | String, DateTime, Int8 | The newest event, and a number that goes up with each one |
| `Totals/RecentEvents` | DataSet | The last 20 events: Time, Match, Type, Text |
| `Matches/<id>/...` | | One folder per running match (its id as on the start page): `Map`, `Mode`, `Players`, `MaxPlayers`, `Kills`, `Deaths`, `Suicides`, `KillsLast10s`, `FragLeader` (the top score on this round of the map, as the game counts frags), `FragLimit`, `FragLimitReached`, `MatchStarted`, `MatchEnded`, `LastEvent`, `LastEventTime`, `EventSeq`, `RecentEvents`. It goes a minute after the match ends |

Event types in `RecentEvents`: `kill`, `teamkill`, `suicide`, `joined`, `left`, `frag_limit`,
`map_started` (a new round of the map after a limit), `match_started`, `match_ended`.

**Alarms.** Put them on `Totals/` (a match's folder changes name with every match), on states and
rates rather than counters: an alarm on `Kills` above 100 fires once and stays active until the
gateway restarts. Game alarms are real alarms: they count in `[System]Gateway/Alarming` and show in
any alarm table that doesn't filter them out. So:

- priority **Diagnostic**, ack mode **Auto**, a display path starting "Game (not plant):", no
  notification pipeline;
- filter the provider out of operators' alarm tables (a source filter excluding
  `prov:GameHalfLife:*`), or keep game alarms on a screen of their own;
- nothing High or Critical, and no AnyChange alarm on `LastEvent` (it floods the journal and still
  misses events).

[`docs/game-tags-example.json`](game-tags-example.json) has two such alarms ("Game Frag Limit
Reached" on `Totals/FragLimitReached`, "Game Kill Streak" on `Totals/KillsLast10s` above 5) and a
tag event script on `Totals/FragLimitReached` that logs who got there. The Designer's Import Tags
doesn't work on a module's own provider; add them in the Designer's tag editor, or from the Script
Console:

```python
system.tag.configure("[GameHalfLife]", system.file.readFileAsString("C:/path/game-tags-example.json"), "m")
```

(The tags were tested through the same gateway call the Designer's tag editor saves with; the
Script Console line itself is untested.)

**A gateway tag change script** (a project's Gateway Events > Tag Change, on
`[GameHalfLife]Totals/MatchesEnded`), for "once per match" work such as a row in your own database
or a chat message:

```python
if not initialChange:
    last = system.tag.readBlocking(["[GameHalfLife]Totals/RecentEvents"])[0].value
    system.util.getLogger("GameHalfLife").info("Match over: %d recent events" % last.getRowCount())
```

Tag event scripts and tag change scripts can miss changes in a burst (Ignition coalesces them), so
read the counters and `RecentEvents` rather than counting changes.

**Uninstalling the module.** The gateway keeps the provider for two more gateway starts, then
deletes it on the third, and the alarms and tag event scripts on its tags go with it; installing the
module again doesn't bring them back. Keep an export of what you added. Project scripts (gateway tag
change scripts, message handlers) aren't affected.

**Who can see it.** Anyone the gateway lets browse tags (Designer users, Perspective sessions). The
module writes nothing but its own provider and registers no write handler on it, so the tags are
meant to be read only (a write from outside wasn't tried). The demo build is the exception: its
`DemoLink/` command tags take writes ([The demo](#the-demo)).

---

## The demo

A separate build of the module for showing Ignition and the game side by side: a make-believe
plant that follows the player's game, with real Ignition alarms, a Perspective dashboard showing the
plant and the match, and buttons in Perspective that reach back into the game. Each of the plant's
devices is named for what it really measures: the Blood Bank is your health, the Ammo Vat your
magazine. It's a demo, not a feature: the release module has none of it, and demo modules aren't
published.

**Building it.** `cd ignition-module && mvn -Pdemo clean package`, then
`package-halflife-modl.ps1 -Demo` (or `.sh --demo`) makes
`halflife-perspective-v<version>-showcase.modl`, named "Ignition Half-Life Showcase" with the release's
module id, so installing one replaces the other. `-All` builds every module there is.
[Building](building.md#the-demo-build) has the details.

**Running it.** `scripts/setup-ignition-container.sh demo-gw --demo` (or `.ps1 -Demo`) makes a
Docker gateway with the demo module and the demo's Perspective project (`demo/project/HalfLifeShowcase`,
copied in before the gateway's first start), waits for the demo deathmatch, and prints the two
pages to open:

| Window | Page |
|---|---|
| Left | `http://<gateway>:8088/data/perspective/client/HalfLifeShowcase/overview`: the dashboard (a wide layout from 1200 px, a compact one below, for half a 1920x1080 screen) |
| Right | `http://<gateway>:8088/system/halflife`: the start page, where the demo deathmatch on crossfire is already running. Join it |

Two windows side by side, not two tabs: a browser stops drawing a hidden tab, and the game with it.
No login is needed for the dashboard. A second player makes it a proper deathmatch. The demo, about
four minutes:

| Step | In Perspective | In the game |
|---|---|---|
| Before anyone plays | The line says "Waiting for a player": the Stride Pump and Cardio Fans stopped, levels steady | The start page with the demo match |
| Join and move | The line starts up (pump, then fans, then heat). The Stride Pump runs while you move, the Cardio Fans spin and run down 3 s after you stop, Footwork Flow is your speed. The Featured Player tiles show your health, suit, weapon and ammo, frags, the map and its time, a compass and a radar | The plant mirror panel in the corner: TIC-101 (PV against SP on a bar, OUT, the PID's figure, WINDUP, your score) and the line's state, read live |
| Fire | Your fire is TIC-101's output. Each shot heats the Lead Smelter by its weapon's damage (a 9mm round counts one, a .357 five, the crossbow fifteen), and about one pistol round a second holds 72 °C. Keep PV within ±2 °C of SP: the faceplate shows OUT (your rate of fire) beside what a PID would do, and IAE and In Tolerance score you against it over 2 minutes. The setpoint steps on its own every 45 s, or the audience moves it with the faceplate's − and +. A reload lights WINDUP. Empty a magazine in a few seconds and PV passes 76.0: "Lead Smelter Overheat", a real High alarm. The Ammo Vat is your magazine, TV-101 opens while you fire, the Pain Valve while you take damage. Damage you take winds up the Windup Furnace (too much at once raises "Integral Windup", a High alarm), and the Blood Bank is your health (Blood Bank Low, a Low alarm, below 25) | A faint red pulse (once every 2 s) and a "HIGH ALARM" banner while a High plant alarm is active |
| A frag | A toast, "Kill 3: ...", from an ordinary gateway tag change script on `Totals/Kills` | |
| **Send** a chat line | Game Link's log line: `OK ... DemoLink/Chat` | "PLANT-GW-01: ..." in everyone's chat |
| Die | The line trips: "Tripped: man down" (Man Down, a Medium alarm, with how you died in its notes) until you respawn, then the start-up again. A "MAN DOWN" toast from a second tag change script, on `Line/ManDown` | The mirror panel says the line tripped |
| **Acknowledge**, then **Trip: Integral Windup** | The manual trip, whatever the player does: the Windup Furnace's Zone 3 to 78.6 over 20 s, held 2 minutes. **Clear** ends it | The pulse and banner |
| **Restart Map** | The line idles for the map change (no Man Down: the module sees the level's clock start over), then starts up again | The map starts over, frags from 0 |

**What's in the provider.** The demo adds three folders to `[GameHalfLife]` and turns the game event
tags on:

| Folder | What |
|---|---|
| `DemoPlant/` | The plant: `AmmoVat/Level` (the magazine, %), `BloodBank/Level` (health, %), `FootworkFlow/Rate` (speed, u/s), `StridePump/Running`; the Lead Smelter, heated by the shots fired, with its loop in `LeadSmelter/TIC101/` (`PV`, `SP`, `HiLimit` 76.0, `Band` 2.0, `Out`, `PidOut`, `PidRate`, `Mode`, `Windup`, `NextStepIn`, the scores `Iae`, `IaePid`, `InTol`, `InTolPid`, and `History`, its last two minutes) and `LeadSmelter/TriggerValve/Open`; the Windup Furnace, heated by the damage taken, four zones (`WindupFurnace/Zone1/Temp` ... `Zone4/Temp`, Zone 3 with `SP` 72.0 and `HiLimit` 76.0) and `WindupFurnace/PainValve/Open`; a Cardio Fan on each (`CardioFan/Running`, `Speed`, `Amps`, `Load`); the line (`Line/State`, `ManDown`, `DownCause`); `Kpi/` (the game's counts under plant names: `FragsShipped` frags, `ManDowns` deaths); ten minutes of history for the trend and the tiles (`.../History` datasets, so no historian is needed); and `Trip/Active` and `Trip/Ends` for the manual trip. Each tag's documentation says what in the game drives it, and the dashboard's tooltips show it |
| `DemoLink/` | The commands, the only tags anyone may write: `TripFurnace`, `ClearTrip`, `TIC101SP` (TIC-101's setpoint, 64 to 74 °C), `Chat` (text), `RestartLevel`, and the read-only `LastCommand`, `LastResult`, `LastTime`, `Refused` |
| `Featured/` | The player on the presenter's screen (the first play page open, else the first person in the match): `Health`, `Armor` (the HEV suit), `Weapon`, `AmmoClip`, `AmmoReserve`, `Alive`, `Frags`, `Deaths`, `KD`, `Rank`, `Players`, `FragLeader`, `FragLimit`, `Map`, `LevelName`, `LevelTime`, `TimeLeft`, and for the compass and radar `Yaw` (a compass heading: 0 is the map's north, +Y, 90 east, clockwise), `YawSmooth` (the same, not wrapped at 360, for a needle that turns smoothly), `Pitch` (up is positive), `Speed`, `PosX`, `PosY` and `Radar` (the others' offsets and whether they're alive). `Label` is "Player 1": never a name |

The alarms are real Ignition alarms, saved on the tags by the module at each start: Lead
Smelter Overheat, on TIC-101's PV, and Integral Windup, on the Windup Furnace's Zone 3 (High, manual
acknowledge, above 76.0), Man Down (Medium, manual acknowledge, on `Line/ManDown`, with how in its notes), Blood Bank Low (Low, auto,
below 25), and the game's own Frag Limit Reached (Diagnostic, auto) on `Totals/FragLimitReached`. No
notification pipelines. With nobody playing, the plant idles. A frag limit or time limit idles the
line until the next map.

**Demo mode and its guard.** At its first start the demo module turns demo mode on only on a
gateway that looks like a demo gateway: no project but `HalfLifeShowcase` and no tag provider but
`default`, `System` and `[GameHalfLife]`. Anywhere else it stays off (no plant, no demo match, every
DemoLink command refused) and says why at `/system/halflife/demo/mode`. An admin logged in to Admin
Settings can POST `mode=on`, `off` or `auto` there; the setting is kept in
`user-lib/halflife/demo.properties`.

**The Ignition trial.** A gateway without a license runs a 2-hour trial, and a restart doesn't reset
it. Reset Trial on the gateway's home page gives 2 hours more (admin login), and the setup script
prints how long is left. So reset the trial right before presenting.

**Safety.** The screens carry no disclaimers (a Blood Bank fools nobody), so the guard does that
job, and the demo keeps to itself:

- "Showcase" in the module's name, and the guard above keeps demo mode off a gateway with anything
  else on it.
- The plant alarm table's source filter keeps game alarms off it.
- The module writes nothing but its own provider. Perspective reaches the game only through
  `DemoLink/`'s fixed commands, one per 2 seconds, and the chat text loses everything the server's
  console or the game's chat could read as more than text (`;`, `"`, `\`, `$`, `%`, `#`, control
  characters), at 80 characters at most.
- The pulse is slow and faint (one fade every 2 seconds, far under three flashes a second), a
  static tint for browsers set to reduce motion, and [Plant: Off] on the play bar turns the panel,
  banner and pulse off. No sound.
- Demo modules stay off real gateways: the guard, the name, and they aren't published.

A demo gateway is a throwaway: make a new one rather than reuse it.

---

## On the gateway

| Path (in `user-lib/halflife/`) | What |
|---|---|
| `valve_hd/` | The HD models (yours, optional). Packed into `hd.pk3`, which only browsers set to HD fetch |
| `gamecode/` | The game code, built from the release's source ([Game code](#game-code)) |
| `valve/` | The game data (yours). The packs leave out what an install keeps for its owner: `config.cfg`, `userconfig.cfg`, `server.cfg`, `listenserver.cfg`, `gameserverconfig.vdf` (they can hold rcon and server passwords), ban lists, sprays (`*.hpk`, `tempdecal.wad`), and `save/`, `logs/`, `downloads/` |
| `packs/FINGERPRINT/` | The browsers' packs (about 315 MB, plus 6.4 MB for the HD models), `index.json` and `files.json` (which pack holds which file). Rebuilt when the data changes; old sets are removed |
| `players/FOLDER/` | Each signed-in player's saves, settings, `player.properties` (the name, when created and last played) and `stats.properties` (their match stats). The folder is named by a hash of the player's id. Delete a folder to delete that player. Folders without `player.properties` are moved to `players-unsigned/` at start, since nobody can sign into them: delete them when you like |
| `games/GAME/` | Each running anonymous game's saves and settings. Removed when the game ends and when the module starts. At most 100 at once, using at most half of the storage for all players |
| `metrics/` | The browsers' reports and diagnostics, at most two files of 16 MB |
| `game-tags.properties` | Admin Settings' Game Events as Tags: on or off, names or not, and whether the provider was ever made |
| `matches/ID/` | A running match's work folder, with its server config `valve/ignition-match.cfg` (the game data's own `server.cfg` runs first, then the match's settings). Deleted with the match, and any left over at start |
| `../halflife-settings.properties` | Admin Settings, the play password, and the key players' ids are derived with. Lose it and no player can sign in again, so back it up with the folder. An unreadable file is kept aside as `halflife-settings.properties.bad-TIME` |

| URL (under `/system/halflife`) | What |
|---|---|
| `/` | Start page |
| `/play` | Play page |
| `/health` | Status as JSON: data, game code, packs, players (error details for the logged-in admin only) |
| `/mp/matches` | The running matches as JSON |
| `/stats/me`, `/stats/leaderboard` | The signed-in player's stats, and the leaderboard, as JSON |
| `/system/halflife-ws` | The matches' WebSocket (a page joins with a one-use ticket from `/mp/ticket`) |
| `/controls`, `/licenses` | Controls Help, licenses |

A browser is told apart by a random id in an HttpOnly, SameSite=Lax cookie. A player plays
anonymously, or signs in with a name and password (Sign In on the start page) to keep their saves
and play them from any browser. An anonymous game's saves last until the game ends: a quit from the
game's menu, a new game in that browser, ten minutes after its tab closes, or a module restart. A
name and password not seen before ask before making a new player, so a mistyped password shows.
Sign-ins count against the address like the passwords do (5 in 5 minutes), and an address makes at
most 5 new players in 5 minutes. Two browsers playing as one player at once get a warning in the
play bar, since their saves may overwrite each other. Writes are accepted from the gateway's own
pages only.

A player's password guards only their saves. Use the play password to choose who can play, and
Ignition's own network settings (or a reverse proxy) to choose who can reach the gateway at all.
Without HTTPS, passwords cross the network in the clear. The start page's Players table (names of
signed-in players, maps, save counts) is shown to anyone who can open the start page, with or
without the play password.

### Upgrades, backups and removing the module

Everything above lives in `user-lib/` and outlives the module. An upgrade keeps the game data,
players, saves, settings and play passes; anonymous games and running matches end with the
restart. Build the new release's game code and copy it over `gamecode/` with the upgrade: the module
won't use another version's. If players' saves matter, back up `user-lib/halflife/players/` and
`user-lib/halflife-settings.properties` together: Ignition's gateway backup (`.gwbk`) doesn't
include `user-lib/`, and without the settings file's key the player folders can't be signed into
again. `packs/` and `metrics/` are rebuilt or disposable, `gamecode/` is rebuilt from the source, and
`valve/` is your game data.
Uninstalling the module leaves `user-lib/halflife/` and `user-lib/halflife-settings.properties` in
place: delete them by hand to remove everything.

---

## Test gateway in Docker

```
scripts/setup-ignition-container.sh halflife-test     # or setup-ignition-container.ps1
scripts/deploy-module.sh halflife-test [--signed]     # a new build, then restart
scripts/deploy-assets.sh halflife-test                # new game data (untested so far)
```

Setup and `deploy-module` also copy in the game code the module was built with: `HL_GAMECODE` if
set, else a `gamecode/` folder beside the module (a release build's), else `build/gamecode/`.

The gateway listens on port 18091, with a 3 GB heap. The admin login is
`admin / $HALFLIFE_TEST_ADMIN_PASSWORD` (default `halflife-test-pw`). A fresh setup is ready about
40 s after the container starts. A newly signed module puts the gateway back into commissioning
after the restart; the scripts accept the module's certificate and start the gateway.

### Testing Ignition versions

`scripts/test-ignition-versions` creates a gateway for each version given and installs the module
and the game data. It then plays a new game in headless Chrome, joins a deathmatch on the gateway,
checks the gateway log for the module's errors, and deletes the gateway. A 2027.x version gets the
`-ign2027` package (build it with the packaging script's `-Target 2027`).

```
scripts/test-ignition-versions.sh 8.3.0 8.3.1 2027.2.0-beta2                 # Git Bash
powershell -ExecutionPolicy Bypass -File scripts\test-ignition-versions.ps1 8.3.0 8.3.1 2027.2.0-beta2
```

Options: `--port` (default 18100), `--seconds` (time for the game to start, default 30), `--keep`,
`--signed`, `--chrome`, `--cdp-port` (Chrome's DevTools port; default a free one; `-CdpPort` in
PowerShell). Each version takes about 2 minutes once its image is on the machine.
