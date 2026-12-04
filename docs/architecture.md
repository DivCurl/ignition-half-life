# Architecture

[← Back to the README](../README.md)

How the pieces fit: what runs in the browser and what the gateway does, how the game data reaches
the browser, how saves are kept, and why it's built this way.

- [Overview](#overview)
- [In the browser](#in-the-browser)
- [On the gateway](#on-the-gateway)
- [Game data packs](#game-data-packs)
- [Saves and settings](#saves-and-settings)
- [Multiplayer](#multiplayer)
- [The demo build](#the-demo-build)
- [Licensing boundary](#licensing-boundary)
- [Why the game runs in the browser](#why-the-game-runs-in-the-browser)

---

## Overview

```mermaid
flowchart LR
    subgraph Browser["Browser: one for each player"]
        direction TB
        Start["Start page<br/>/system/halflife"]
        Scripts["Play page scripts<br/>play.js, hlpace.js, hldiag.js"]
        Store[("IndexedDB<br/>the game data packs")]
        Client["Half-Life: Xash3D FWGS and hlsdk-portable<br/>by Emscripten, drawing with WebGL<br/>engine, menu, game code"]
        Scripts --> Store
        Store --> Client
    end

    subgraph Gateway["Ignition gateway: the Half-Life module"]
        direction LR
        Servlet["HalfLifeServlet, Pages<br/>AccessControl, Players, Metrics"]
        Socket["HalfLifeWebSocketServlet"]
        Data[("Data packs<br/>PackBuilder")]
        Saves[("Saves and settings<br/>a player's, or an anonymous game's own")]
        Servers["GameServers: the matches<br/>at most 4, idle ones end"]
        Game["GameServer, one for each match<br/>HalfLifeServer on Chicory<br/>xash.so and hl.so, joined by Linker"]
        Servlet --- Data
        Servlet --- Saves
        Servlet --> Servers
        Servers --> Game
        Socket <==> Game
    end

    Start -- "games, saves, sign in<br/>matches, admin" --> Servlet
    Scripts -- "client, packs, saves<br/>heartbeat, reports" --> Servlet
    Client <== "WebSocket, in a match<br/>Half-Life's own packets" ==> Socket
```

| Part | Where | What it does |
|---|---|---|
| Start page | `GET /system/halflife` (`Pages`, `static/start.js`, `static/admin.js`) | The Player bar (sign-in), Single Player, Saves, Multiplayer, Matches, who is playing, Admin Settings |
| Play page | `GET /system/halflife/play` (`client/web/play.html`, `play.js`) | Fetches the engine and the packs, restores and keeps the saves, runs the game under one bar ([Quick Save], [End Game], [Back]) |
| `hlpace.js` | play page (in the engine's script) | The frame rate cap; a hidden match tab's frames |
| `hldiag.js` | play page (in the engine's script) | Stalls and level loads, and the Player bar's Diagnostics (F8 marks) |
| Half-Life | play page | Xash3D FWGS (engine, renderer, menu, sound) and Half-Life's game code (its own server and client, as in the original single-player), compiled by Emscripten |
| `GatewayHook` | gateway | Registers the servlets, starts `HalfLifeModule` |
| `HalfLifeModule` | gateway | Waits for the game data and the game code, builds the packs, keeps the players' stores and heartbeats |
| `GameCode` | gateway | The game code, installed apart from the module in `user-lib/halflife/gamecode/`: checked against the module's own list before it's used |
| `HalfLifeServlet`, `Pages` | gateway | Pages, client files (the game code's from `GameCode`), packs, store, heartbeat, health, matches |
| `AccessControl`, `Players` | gateway | Master and play passwords, Admin Settings; signed-in players and anonymous games |
| `PackBuilder` | gateway | The game data packs, from the owner's files |
| `HalfLifeWebSocketServlet` | gateway | A match's packets, one WebSocket per play page |
| `GameServers`, `GameServer` | gateway | The matches: compiled once, at most four, each a dedicated server on its own thread |
| `HalfLifeServer`, `Linker` | gateway | One match's engine: Xash3D FWGS's dedicated server and `hl` as WASI modules on Chicory |

Single player runs entirely in the browser. The gateway serves it and keeps its saves. A
multiplayer match's server runs in the gateway's JVM, and the players' browsers join it
([Multiplayer](#multiplayer)).

A single-player game starting:

```mermaid
sequenceDiagram
    autonumber
    participant S as Start page
    participant P as Play page
    participant G as Gateway
    participant E as Engine, in the browser
    S->>P: open the play page in the game's tab, with a new game's id
    P->>G: GET the engine, its modules and the pack index
    P->>G: GET the player's saves and settings (the game's store)
    G-->>P: every file, with its time
    P->>G: GET the start map's packs, unless IndexedDB has them
    P->>E: mount the packs and start the engine
    loop while playing
        P->>G: changed saves and settings, every 3 s
        P->>G: a heartbeat, every 5 s
        P->>G: the other packs, in campaign order
    end
    Note over P,E: a level whose packs are not in yet waits for them (the data gate)
```

---

## In the browser

The start page opens the play page in a tab of its own, named `halflife-game`, so a second game
replaces the first instead of running beside it. The play bar's [Back] closes that tab and goes
back to the start page's.

The game wants the mouse while it's in a level, but not in its menu or console
(`Host_EmscriptenWantsMouse`). When the browser lets the mouse go at such a time (Esc, or another
window or tab), a "Click to capture the mouse" hint appears. The page catches that click before the
game sees it, so it captures the mouse without firing a weapon.

`client/web/play.js` runs the play page:

1. It fetches the engine module itself (1.2 MB gzipped), so it counts in the progress bar, along
   with the engine's other modules and the game code's two modules.
2. It reads the gateway's pack index and restores the player's saves and settings from the
   gateway. A saved game names its map in its header, and the page reads it from there.
3. It fetches the packs the start map needs. For a new game at c0a0, that's the core pack and
   c0a0's, plus the hd pack when the Player bar says Models: HD (below). They come from this
   browser's store (IndexedDB) when it has them. A transfer that goes quiet for 20 s is retried
   with backoff. The loading screen shows the percentage, speed, time left and a heartbeat.
4. It mounts the packs in the engine's virtual file system and starts the engine (below).
5. During play it fetches the remaining packs in campaign order and adds each with `fs_rescan`. It
   keeps saves and settings on the gateway, and sends a heartbeat every 5 s (map, status, frame
   rate, data held).

**Starting the engine.** The page first extracts `liblist.gam` loose from the core pack, since the
engine identifies the game folder by it. Then it starts the engine with `+exec default.cfg`:
Half-Life's default key bindings, which neither the engine nor `valve.rc` runs (on Steam, an
existing `config.cfg` holds them). Next comes `browser-binds.cfg` from the gateway. That's the
25th anniversary release's own defaults (`gfx/shell/kb_def.lst`: Use on E, scores on Tab), plus
Duck on C, because Ctrl held with W is Ctrl+W, which closes the tab. The player's own `config.cfg`
runs after those. Once the game runs, the page sets `_snd_mixahead 0.06`, so sound is mixed 60 ms
ahead instead of 120. The browser adds about 50 ms of its own. It also sets `hud_scale 960`: the
HUD (icons, kill notices, titles, chat) is drawn as on a 960-wide screen and stretched, since its
sprites were made for 640-wide screens. A 1920-wide game gets it at twice the size, and a game 960
wide or less as it was.

**HD models.** The engine mounts a game's `valve_hd/` folder over `valve/` when its cvar
`fs_mount_hd` is 1. It reads that from `valve/vfs.cfg` as it starts, before it mounts anything, and
looks for `valve_hd/` under its base dir only. So with Models: HD, the page writes the hd pack to
`/rwdir/valve_hd/pak_hd.pk3` and `fs_mount_hd "1"` to `/rwdir/valve/vfs.cfg` before the engine
starts (`"0"` otherwise, after the player's files are restored, so a `vfs.cfg` from the store can't
overrule this browser's setting). The pack wins over every pack in `valve/`. It's never added during
a game: a model loaded before the pack came would stay original while its animation files, read
later, came from the pack. A change of setting waits for the next game, as Steam's option wants a
restart.

**Chapters.** A chapter started from the start page begins on the map where the game shows the
chapter's title (Unforeseen Consequences in c1a0c, Lambda Core in c3a2e). It also gets what the
level change into it would have run: Office Complex's elevator ride, which opens the elevator, and
Lambda Core's entrance doors. The page runs these with the game's `fire` command, under `sv_cheats`
for the first seconds.

**The full loadout.** Start with Full Health, Armor and Weapons runs the game's own `impulse 101`
eleven times, with `sv_cheats` on for those two seconds only (after the first, the rest wait half a
second for the new weapon to be drawn, as the game ignores impulses until then). That charges the
suit to 100 and tops every ammo up to its maximum, and `impulse 101` throws away whatever the player
can't carry, so nothing is left on the floor. The page watches each engine frame for the player
arriving in a level, and the engine's data gate tells it why (a new map, a level change, a save):
the loadout comes as the chosen chapter begins, and again when that level starts over without it
(a death with no save to go back to, or a save of this game made there before it was given). Not on
other saves, not once the player has moved on, not after a New Game from the game's menu. New Game
and Anomalous Materials wait for c1a0a, through the airlock: the suit in c1a0d's locker is what lets
Barney open it, and a player already wearing a suit can't pick that one up.

**Frame rate.** The engine's script carries `hlpace.js`, the frame rate cap (the Player bar's
Frame Rate, up to 120 by default). The main loop runs on every Nth display refresh, with N taken
from the display's measured rate, so each frame stays on screen equally long.

**The data gate (patch 07).** Before the engine starts a map (a level change, a new game, the
Hazard Course, `map`) or loads a saved game, it asks the page whether that map's packs are in. If
not, the game pauses and a card over it shows the map's download. The page fetches those packs
first (other transfers stop reading meanwhile), rescans, and runs the engine's command again. Each
map's pack list is in the index. A saved game also waits for the packs of the maps linked to its
map, since entities that followed the player are in the save.

**Stalls.** `client/web/hldiag.js`, linked into the engine's script, times each engine frame with
the main loop's hooks. It notes freezes of 250 ms or more (stalls) and level loads for the page's
report to the gateway. With Diagnostics on, it records each stall in detail
([Deployment](deployment.md#diagnostics-and-metrics)).

The engine is an Emscripten main module. The renderer, menu, file system and game code are side
modules, loaded with `dlopen` from the virtual file system. The browser drives the engine's frames
(patch 05).

---

## On the gateway

| Class | Does |
|---|---|
| `GatewayHook` | Starts the module, registers the servlets at `/system/halflife` and `/system/halflife-ws`, and opens the `[GameHalfLife]` tag provider when it's on (or was ever on) |
| `HalfLifeModule` | Waits for the game data, builds the packs (again when the data changes, still serving the earlier ones meanwhile and for 30 minutes after), then waits for the game code before it reports ready; keeps the players' heartbeats and stores within their limits |
| `GameCode` | The game code in `user-lib/halflife/gamecode/`: each file's size and SHA-256 against `gamecode.properties` in the jar (or, with the same source hash, against the folder's own copy), reread only when the files change, then kept in memory until the module restarts. Serves the browsers' two libraries and gives `GameServers` `hl.so` |
| `PackBuilder` | Writes the packs (`.pk3`, deflate level 9; WADs stored) from the manifest, in parallel, and `index.json` |
| `HalfLifeServlet` | Pages, client files (gzipped once), packs (cached for good: the URL holds the data's fingerprint), store, heartbeat, health, sign-in, Admin Settings, matches (`mp/*`) |
| `Players` | Signed-in players (`players/FOLDER/`, the `hlsignin` cookie) and anonymous games (`games/GAME/`) |
| `HalfLifeWebSocketServlet` | A match's packets, one WebSocket per play page (a ticket from `mp/ticket` names the match and the browser) |
| `MatchEvents` | Reads the matches' logs: who is who, kills, suicides, frags, the frag limit. Feeds `Stats` and `GameTags` |
| `Stats`, `StatsRoutes` | Signed-in players' match stats (`players/FOLDER/stats.properties`), written on a thread of their own; the start page's `stats/me` and `stats/leaderboard` |
| `GameTags` | The `[GameHalfLife]` managed tag provider: events queued (at most 2,000), written once a second, Bad quality while off |
| `Json` | Small JSON helpers |
| `Pages` | Start page, Controls Help (from the game's own `default.cfg`), licenses |
| `Metrics` | The browsers' reports and diagnostics (`metrics/metrics.jsonl`), packs served, the admin's snapshot |
| `AccessControl` | Master password (PBKDF2), setup code, admin sessions, play password and signed play passes, attempt limits, the admin's settings |
| `GameServers`, `GameServer` (server module) | The matches: compiled once, at most four, idle ones ended; each a dedicated server on its own thread, with its links to the browsers |
| `HalfLifeServer`, `Linker`, `WarmUp` (server module) | One match's engine on Chicory: the WASI modules linked at run time; the warm-up after the compile |

For single player, the gateway only builds the packs (once) and serves files. The game itself only
uses the gateway's CPU in multiplayer, where each match's server runs there
([Multiplayer](#multiplayer)).

---

## Game data packs

The engine reads `.pk3` (zip) archives natively, so the packs are plain zips of the owner's files:

| Pack | Content | Size |
|---|---|---|
| core | Files opened before the menu, plus files used by at least half of the campaign maps | 9.6 MB (8.6 MB transferred) |
| voices | Spoken lines (from `sentences.txt`; loaded when first spoken) | 20.3 MB |
| wads | `halflife.wad`, `xeno.wad`, `liquids.wad` (31 maps don't need them: c0a0 to c1a3a and the Hazard Course) | 44.9 MB (32.7 MB transferred) |
| one per map | What that map opens that no earlier pack has, with each model's companion files | median 0.8 MB |
| music, rest | The MP3s; files no map opened | 54.3 and 21.9 MB |
| hd (optional) | `valve_hd/`, the HD models, when the gateway has them. Outside the download order: only a browser set to HD fetches it, before its game starts | 6.4 MB |

First play needs the core pack and the start map's (13.2 MB), plus the client (about 2.5 MB
gzipped). The list of files each map needs came from the engine itself: each map was started in a
browser, and the files it opened were recorded (`spike/browser-client/analyze-maps.sh`). A late map
needs about 60 MB of packs, since it uses sounds and models first seen early in the game. The
browser keeps them.

Beside the packs, `index.json` lists them (the hd pack apart, as optional) with each map's needs,
and `files.json` says which pack holds which file. A match's page reads that one, and can ask for a
single file out of a pack (below).

The install owner's own settings (`config.cfg` and `userconfig.cfg`, which Steam writes into the
game folder) are never packed. Files in a gateway's data that the manifest doesn't list go into the
rest pack, and a map found there waits for every pack except the voices and music.

Texture WADs are stored uncompressed inside the packs. The engine opens them as archives and seeks
in them, and seeking backwards in a deflated entry starts its decompression over (a late map took
20 s to load). A pack holding them is sent gzipped instead (`NAME.pk3.gz`,
`Content-Encoding: gzip`).

---

## Saves and settings

The engine writes to `/rwdir/valve/` in the browser. Every 3 s the page has it write its config
(`host_writeconfig`) and uploads the changed files: `*.cfg`, `save/*.sav`, their screenshots, and a
note of the map each save was made in. Only files whose time or size changed are read. The
per-level transition files (`*.HL1-3`) aren't uploaded, since a save holds them. Before the engine
starts, the page restores the player's files. A closed tab loses at most one 3 s cycle of settings
changes.

When the game quits from its menu, the page uploads the config the engine wrote as it shut down and
shows "Game closed". An anonymous game ends there (`game/end`). Five seconds later the game's tab
closes and the start page comes back, unless the player chooses to stay. The play bar shows
"Saved" once a save is on the gateway, and a warning when uploads fail (storage full, the play
password changed, the gateway unreachable).

**Whose files they are.** Each game the start page starts has an id (the play page's `game=`), and
the gateway binds it to a store. A page opened while signed in says so (`p=1`), and its game uses
the player's folder (`players/FOLDER/`). An anonymous game gets a folder of its own
(`games/GAME/`, owned by the browser that started it). Only the page's first request makes one
(`new=1`, from the gateway's own page), so a link from another site can't end the browser's game.
An anonymous game ends with a quit from the game's menu (`game/end`), a new game in that browser,
ten minutes without a heartbeat (sent from the moment the saves are restored), or a module restart.
At most 100 anonymous games run at once, and together they get at most half of the storage for all
players.

The binding holds while the game runs. After a sign-out on the start page, the gateway refuses the
game's saves (409) and the play page stops the game. An ended anonymous game gets 410 and stops the
same way. A binding the gateway lost (a restart, an hour without requests) is made again from the
same facts, never as another player's. A new player may keep the anonymous game running in their
browser: its files are copied to the player's folder, and the game goes on there.

**Keeping them safe.** The page restores every stored file, each with its time, or stops with a
message. The game picks the newest save by its time, and a game started without the player's
config would write its defaults over it. One upload per file runs at a time. When the game deletes
a file, the page keeps asking the gateway to delete it until the gateway answers. Leaving (Back, or
the tab closing after a quit) waits up to 20 s for uploads, and closing the tab while one runs asks
first. An engine error or a WebAssembly crash during play ends the game with a message. An
anonymous game's saves stay for a reload, and Reload goes on from the newest save.

**Signed-in players.** A signed-in player is a name and a password. The id is PBKDF2 of the
password, salted with a key of the gateway's own and the name (case and repeated spaces ignored).
The browser keeps it in the sign-in cookie (`hlsignin`, for a year). The folder is named by a hash
of the id, so a folder's name signs nobody in. The password is never stored, and two players may
share a name with different passwords.

---

## Multiplayer

A match is a Xash3D FWGS dedicated server on the gateway. The engine, its filesystem library and
the `hl` game code are built for WASI as separate WebAssembly shared modules
(`scripts/build-server.sh`). A small Java dynamic linker joins them at run time, and Chicory runs
them, compiled to JVM bytecode (`ignition-module/server`). The players' games are the same browser
client as single player, started with `+connect` instead of `+map`.

```mermaid
sequenceDiagram
    autonumber
    participant S as Start page
    participant P as Play page
    participant G as Gateway
    participant M as Match server
    S->>G: POST mp/create with the map and the limits
    G->>M: a dedicated server on a thread of its own
    G-->>S: the match's id
    S->>P: open the play page for the match, with the player's name
    P->>G: POST mp/ticket
    G-->>P: a ticket, good for one use
    P->>G: the WebSocket, with the ticket
    G->>M: a link, at the browser's own address in the match
    P->>G: GET the map's packs and the player models
    M->>P: the files the match uses (its resource list)
    P->>G: GET any it lacks, each out of the pack holding it (patch 13)
    loop every frame
        P->>M: Half-Life packets, the player's moves (60 a second)
        M->>P: Half-Life packets, the world (60 a second)
    end
    Note over P,M: the browser's UDP socket is the WebSocket (patch 09), and the server's is the gateway's (server/wasi/net_wasi.c)
```

- **Addresses.** Each match is a network of its own. The server is 10.0.0.1:27015, and each
  browser is 10.0.1.N:27005, an address kept for the match's life. A reloaded page takes its slot
  back, and the older page is closed.
- **Joining.** The WebSocket's path (`/system/halflife-ws`) gets none of the browser's cookies. So
  the play page first gets a one-use ticket (`mp/ticket`) naming the match, the browser and the
  player's name.
- **Names.** A signed-in player plays under their player name. An anonymous player gives a name
  first, in Name in Matches on the Multiplayer card or in the start page's Join Match dialog. The
  dialog asks when the name is empty, and always for a shared link: `/system/halflife/join?match=ID`
  opens the start page, which asks (prefilled with the last name used) or offers Sign In instead.
  The browser keeps the name for the next match. A play page opened at a match with no name asks on
  a Join card of its own. The engine tells two players with one name apart: a second Gordon becomes
  `Gordon (1)`.
- **No files for anonymous players.** An anonymous player's match page keeps no files on the
  gateway. An anonymous game there would be a single-player game's, and starting one would end the
  one the browser is playing.
- **Match limits.** At most four match servers run on a gateway. An ended match counts until its
  thread has stopped, and ending one interrupts it. A host browser can run one match at a time (the
  admin may start more), on a deathmatch map only.
- **Addresses at rest.** A match gives each browser an address. An address a browser left rests
  for 2 minutes, longer than the engine takes to drop its old client, before a new browser may have
  it.
- **Queues.** A match queues at most 256 packets from one player and 4096 in all, each at most
  16 KB. A page that reads nothing (neither the match's packets nor the replies to its pings) for
  about 8 s worth of packets is dropped, and may join again. A socket silent for 2 minutes closes.
- **The game server's own limits (patch 12).** The server holds for a player only what their
  packets carry, plus at most 16 MB of files waiting to go to them. It takes no uploads, and writes
  nothing a player sends to the gateway's disk.
- **Limits per browser and per address.** Tickets and hosted matches are counted per browser, by
  the browser's cookie, which keeps a page stuck in a loop from crowding others out. A script can
  make up cookies, though, so tickets, hosted matches and browsers in matches are counted per
  network address too (32 tickets, 2 hosted matches and 32 browsers per address;
  `HalfLifeModule`), an IPv6 address by its /64, as the lockouts are. Those are set for players
  behind one NAT, who share an address, so a determined player with one address can take at most
  half the matches and 32 places. The admin's own matches don't count against their address.
  Behind a reverse proxy the address is read from its `X-Forwarded-For` when the admin lists it in
  Trusted Proxies (`Proxies`), and the same-origin check then also believes its `X-Forwarded-Host`
  (else its `Host`). A host without a port there means the proxy's `X-Forwarded-Port`, or else the
  scheme's default port, so a page on another port of the same host is refused. From anyone else
  those headers are ignored.
- **The match's log.** The match's server runs with the game's standard log on, echoed to its
  console and never written to a file (`log on`, `mp_logecho 1`, `mp_logfile 0`, in
  `ignition-match.cfg` after `server.cfg`). The console already reaches the gateway a line at a
  time, so `MatchEvents` reads hlsdk's own lines from it: `"NAME<userid><authid><team>" killed
  "..." with "WEAPON"`, `committed suicide with`, `entered the game`, `disconnected`, and the
  engine's `connected, address "10.0.1.N:27005"` and `Started map`. A player is never their in-game
  name, which anyone can change. The WebSocket's ticket says which signed-in player (if any) opened
  the page, the page has its own address in the match, and the engine's `connected` line ties that
  address to a userid, which every later line names. A page that reloads comes back from the same
  address, and the engine hands it the old client under a new userid without a `disconnected`
  line, so a `connected` line ends any earlier player at its address. Patch 14 keeps quotes, angle
  brackets and line breaks out of names and chat, and only lines with the log's timestamp count,
  so nobody can type a kill into existence. Signed-in players' counts go to `Stats`; every event goes to `GameTags`,
  which writes the tags at most once a second (Ignition's tag event scripts drop changes in a
  burst, so a thousand kills cost one write). Frags are counted as the game scores them, a kill +1
  and a suicide -1, for the match's frag leader, and start over with each round of the map.
- **No saves.** The engine doesn't save multiplayer games, so a match's play bar has no Quick Save,
  and its [End Game] is [Leave]. The match goes on until its host or the admin ends it.
- **Rates.** A match's players get 60 updates a second and send 60 commands. The engine's defaults
  are 20 and 30; a Steam install's config has 60 and 60. The server's bandwidth limit per player is
  the engine's maximum, 100,000 bytes a second (`sv_lan_rate`). Its default of 20,000 would hold
  busy 32-player matches to fewer updates. Real traffic is far below the limit, about 9 KB/s per
  player.
- **Cost.** With six players, the match's server takes about a seventh of a core. It makes about
  16 MB a second of short-lived garbage (the WebAssembly runtime's call arrays), which costs one
  young collection of a few milliseconds (up to 25) about every 30 s on a 3 GB heap.
- **A hidden tab.** A browser runs no display frames in a hidden tab, and slows its timers. So a
  hidden match tab runs its frames from a Worker's timer (20 a second, in `hlpace.js`), silently,
  and keeps talking to the server. A watchdog closes a socket the server has been silent on for
  20 s and joins again, and the player keeps their place for 65 s. After a minute of failed tries,
  the page says Connection lost.
- **Ping and testing.** A match's play bar shows the round trip to the gateway. To test internet
  play on a LAN, the play page's `lag=RTT,JITTER,SPIKES,SPIKEMS` delays the match's packets both
  ways (`spike/browser-client/load-test.sh` with `HL_LAG`).
- **Data.** The page fetches the match map's packs and the player models before the engine starts.
  A deathmatch precaches files single player never opens (the weapon box a dead player drops, a few
  sounds), so the map's packs can still lack some. When the server's resource list comes, the
  engine gives the page the names of the files it doesn't have, and holds the list (patch 13). The
  page looks them up in `files.json` and fetches each file on its own from the gateway, which reads
  it out of its pack (`NAME.pk3?entry=PATH`): waiting for whole packs would mean the 20 MB voices
  pack for one jet's sound on crossfire. It puts them loose in the game folder, rescans, and lets
  the engine go on (`ignition_resources`). On crossfire that's two files, 199 KB. So the server sends
  nothing: its downloads stay on only for a file no pack holds (`-Dhalflife.matchDownloads=false`
  turns them off). The match stays on its map (its own
  `mapcycle.txt`).
- **HD models in a match.** A page set to HD fetches the hd pack too, as for single player. The
  match's server is a dedicated one, which never reads `vfs.cfg`, so it keeps the original models,
  as GoldSrc's dedicated servers do. Players' hitboxes come from `player.mdl`, which the HD pack
  doesn't replace, and Half-Life's game code checks no player's files, so HD and Original players
  share a match.
- **The server's platform** (`server/wasi/`). The network, console input and library loading are
  the gateway's. The engine's `longjmp` out of a frame unwinds to the gateway's call, and the
  gateway paces the frames (patch 05's hosted loop).
- **Warm-up.** The Java runtime compiles the server's code to machine code only after it has run
  for a while. So once the modules are compiled, a throwaway server plays for up to 20 s with
  players of its own (`WarmUp`, and patch 10's `ignition_warmup` in `engine/server/sv_warmup.c`).
  They connect, sign on, move, fire and leave through the same packets and code as a browser's
  players, and the server's replies go nowhere. The warm-up stops once a match has a player: run
  alongside real players, it made their next minute's frames worse. The compiled classes are
  shared by every match, so this happens once per gateway.

---

## The demo build

The demo module ([Deployment](deployment.md#the-demo)) is the release with five classes and a
script added by a Maven profile (`src/demo/`). The release code knows only an `Extension`
interface and looks for one class by name at start; a release jar has none (the packaging scripts
check), so the hooks below do nothing there.

| Hook in the release code | What the demo does with it |
|---|---|
| `GatewayHook` start and stop | `DemoExtension` starts after the module and its tags: the guard, the timers, the demo match |
| `HalfLifeModule`'s match log | Each console line, for `DemoFeatured` |
| The WebSocket servlet's join | Which browser has which address in which match (the featured player) |
| `HalfLifeServlet` | Routes under `/system/halflife/demo/`, and a script tag on the play page |
| `GameTags.provider()` | The demo's folders go in the same `[GameHalfLife]` provider |

| Class | What it does |
|---|---|
| `DemoExtension` | Demo mode and its guard, the demo match (crossfire, kept running), the alarms saved on the tags at start (`saveTagConfigsAsync`, as the Designer's tag editor saves), the plant's alarm state for the play page (the alarm manager's status query), the routes |
| `DemoFeatured` | `Featured/`: asks the followed match `ign_players` (patch 15) 5 times a second, reads the answer from the console by userid, writes what changed, and hands each answer to `DemoDrive`, with the featured player's death cause (from the log's kill lines, without names) and map changes |
| `DemoDrive` | Every binding of game to plant, in one place, each device named for what it follows: the line's states (waiting, starting up, running, man down, idle for a map), movement to the Stride Pump, the Cardio Fans and Footwork Flow, the magazine to the Ammo Vat, health to the Blood Bank, each shot's damage to the Lead Smelter (TIC-101's process) and damage taken to the Windup Furnace, firing and getting hurt to the Trigger Valve TV-101 and the Pain Valve, and the KPIs. A death counts only when the game counted one, and the level's clock going back is a map restart, so a restart never trips the line. Its table of bindings becomes each tag's documentation |
| `DemoLoop` | TIC-101, the Lead Smelter's temperature loop with the player as its final control element: the process (each shot's heat by its damage, 0.5 s late, through lags of 2 s and 8 s, 0.6 °C per % of output), a PI twin of the furnace in AUTO (SIMC: Kc 4.6 %/°C, Ti 9 s; the 9mm pistol's magazine and reload), the setpoint (from the dashboard, or a step of its own every 45 s when nobody sets it), WINDUP while the weapon's reload runs, and IAE and time in tolerance over 2 minutes for the player and the twin |
| `DemoPlant` | `DemoPlant/`: makes the tags, steps TIC-101 four times a second and writes the rest of `DemoDrive`'s values once a second, each when it changes, keeps TIC-101's last two minutes and ten minutes of other history as datasets, and runs the manual trip on the Windup Furnace (a 20 s ramp to 78.6, 2 minutes held, 30 s back) |
| `DemoLink` | `DemoLink/`: a write handler per command tag (`ManagedTagProvider.registerWriteHandler`), demo mode checked, one command per 2 s, the chat text filtered, TIC-101's setpoint kept to 64 to 74 °C; commands go to the match's server console (`GameServer.command`) |
| `demo/play.js` | The play page's plant mirror (TIC-101's PV and SP on the faceplate's bar, OUT, the PID's figure, WINDUP and the scores; the line's state), the alarm banner and pulse, from `demo/state` once a second, and the "this browser is featured" claim (the first page keeps it while it's open) |

**Patch 15** gives hlsdk-portable's game code two server console commands: `ign_players` prints a
line for the match (time in the map, time left, the frag limit, the map) and one per player, numbers
by userid only (health, armor, frags, deaths, weapon, clip and reserve, position, view angles,
ground speed, and whether a reload runs: the weapon's own flag, a shotgun's shell by shell too),
and `ign_say` puts a line in every player's chat area (the engine's `say` reaches
only their consoles). Only the server's console runs them; clients can't. They're in every build of
the game code; only the demo build calls them.

**The Perspective project** (`demo/project/HalfLifeShowcase`, written by `demo/make-project.py`) is stock
Perspective: flex, coordinate and breakpoint containers, labels, simple gauges, sparklines, a time
series chart (TIC-101's band a stacked area), P&ID symbols, a cylindrical tank, drawings (the fans, the compass and the radar),
alarm status tables, buttons and a text field. Every tag binding is indirect through the session
property `gameProvider`. The fans spin by a keyframe animation in the project's stylesheet, its
period bound to each fan's `Speed`. The compass is a drawing turned by CSS from `Featured/YawSmooth`,
which never wraps, so the needle takes the short way round. The radar is a drawing whose elements a
script transform makes from `Featured/Radar`. TIC-101's faceplate is labels, a drawing whose bar
follows PV and SP by bindings, buttons that write `DemoLink/TIC101SP` and a progress bar. Two gateway
tag change scripts, on `Totals/Kills` and `DemoPlant/Line/ManDown`, send each session a message
whose handler opens a toast popup (one each, so a frag and a man down show together).

---

## Licensing boundary

Half-Life's game code (hlsdk-portable) is under Valve's Half Life 1 SDK License, which isn't
compatible with the GPL. So it stays in its own WebAssembly modules: `hl_emscripten_wasm32.wasm`
and `client_emscripten_wasm32.wasm` in the browser, and the multiplayer server's `hl.so` on the
gateway. They're loaded at run time, the way Xash3D FWGS's own ports load the game's libraries, and
nothing of them is linked into the engine.

They aren't in the module either. The module holds the engine, the menu and this project's own
code, all GPL (the engine and menu with the Valve SDK headers and studio code they carry, under
Valve's notice; see CREDITS). The game code isn't released: the admin builds it from this source and
copies it into `user-lib/halflife/gamecode/` ([Deployment](deployment.md#game-code)). So the two only meet
where they run: in the gateway's match servers, and in the players' browsers, which load the
engine from the module and the game code from that folder. The jar carries
`gamecode.properties`, the size and SHA-256 of each library its engine was built with and the hash
of the source they came from. `GameCode` uses an installed copy when every file matches, or when the
copy's own list has the same source hash and its files match that list (the same source built on
another machine): the engine's exports are made from what that game code imports, so another
version's may not load.

This project's own code carries an additional permission to combine with those libraries
([LICENSE-EXCEPTION](../LICENSE-EXCEPTION)). That covers the gateway module, the pages and their
scripts, the multiplayer server's platform layer in `server/wasi/`, and the author's changes in the
engine patches.

---

## Why the game runs in the browser

Running the game's server on the gateway, with the browser as its client, was considered first. But
the browser build turned out to play the whole game well on its own. A server on the gateway would
have needed the engine ported to WASI (upstream calls that port unfinished), and a Java linker for
the engine and the game code as two WebAssembly modules. So single player runs in the browser, and
the gateway serves the data and keeps the saves.

Multiplayer later took the other route, for the match's server only. The WASI platform layer and
the Java linker got built after all ([Multiplayer](#multiplayer); the feasibility study is in
`spike/route-c/`), and the browser client stayed the same.
