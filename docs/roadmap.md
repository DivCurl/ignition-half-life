# Roadmap

[← Back to the README](../README.md)

How Half-Life ended up inside an industrial automation server, one milestone at a time, and what
might come next. The README has the short version.

Statuses: **Done**, **In progress**, **Next**, **Planned**, **Idea**, **On hold**.

- [Milestones](#milestones)
- [M0 — Engine in the browser](#m0--engine-in-the-browser)
- [M1 — Playable module](#m1--playable-module)
- [M2 — Game data and saves](#m2--game-data-and-saves)
- [M3 — Gateway operation](#m3--gateway-operation)
- [M4 — Server on the gateway](#m4--server-on-the-gateway)
- [M5 — Release 1.0.0](#m5--release-100)
- [M6 — Release 1.1.0: HD models](#m6--release-110-hd-models)
- [M7 — Match stats and game events as tags](#m7--match-stats-and-game-events-as-tags)
- [M8 — Release 1.1.1: the game code on its own](#m8--release-111-the-game-code-on-its-own)
- [Demo build](#demo-build)
- [Later](#later)
- [Decisions](#decisions)

---

## Milestones

| Milestone | Goal | Status |
|---|---|---|
| [M0 — Engine in the browser](#m0--engine-in-the-browser) | Xash3D FWGS and Half-Life's game code in a browser tab, playing my own copy of the game | Done (2026-11-29) |
| [M1 — Playable module](#m1--playable-module) | Install a module, open a page, play | Done (2026-11-29) |
| [M2 — Game data and saves](#m2--game-data-and-saves) | No waiting on missing data, and saves that follow you between browsers | Done (2026-11-29) |
| [M3 — Gateway operation](#m3--gateway-operation) | Passwords, settings and testing on every Ignition version | Done (2026-11-29) |
| [M4 — Server on the gateway](#m4--server-on-the-gateway) | Multiplayer, with the game's server inside the gateway's JVM | Done (2026-11-30) |
| [M5 — Release 1.0.0](#m5--release-100) | Signed, tested, documented, out the door | Done (2026-11-30) |
| [M6 — Release 1.1.0: HD models](#m6--release-110-hd-models) | The High Definition models as a choice, two loose ends from 1.0.0, and a full loadout for single player | Done (2026-12-02) |
| [M7 — Match stats and game events as tags](#m7--match-stats-and-game-events-as-tags) | Signed-in players keep their deathmatch numbers, and a plant's project can see the matches in its tags | Done (2026-12-02), in 1.1.0 |
| [M8 — Release 1.1.1: the game code on its own](#m8--release-111-the-game-code-on-its-own) | Half-Life's game code leaves the module, and each admin builds it from the source | In progress |
| [Demo build](#demo-build) | A separate module for showing Ignition and a deathmatch side by side: a plant driven by the game, a Perspective dashboard, buttons that reach back | Done (2026-12-02), on the `scada-showcase` branch |

---

## M0 — Engine in the browser

Xash3D FWGS and hlsdk-portable, compiled to WebAssembly with Emscripten. Upstream's browser build
had quietly fallen apart since mid-2025, so the first job was putting it back together.

| Deliverable | Status | Notes |
|---|---|---|
| Engine and game code built with Emscripten | Done | Eight small patches ([Engine patches](building.md#engine-patches)). The game code stays in modules of its own, since its license isn't the GPL |
| Plays a real install | Done | My Steam copy: menus, a new game, the tram ride, level changes, the Hazard Course |
| Benchmark | Done | About 210 fps at 1024x768 on an integrated Intel GPU |
| Saves on a stand-in gateway | Done | Restored in a fresh browser |
| Game data plan | Done | The engine itself reported which files each of the 125 maps opens, so the first level needs 12 MB of data, not all 273 |
| Software renderer | On hold | Loads, then falls over in SDL's texture code. WebGL covers every current browser, so it waits |

## M1 — Playable module

| Deliverable | Status | Notes |
|---|---|---|
| Ignition module and pages | Done | Start page, play page, Controls Help and licenses, in the look of the approved mockups |
| Packs built on the gateway | Done | Built from your own game data in seconds, and rebuilt when the data changes |
| Loading screen | Done | Percentage, megabytes, speed and time left, and a heartbeat that turns amber when the data stops |
| First play through the gateway | Done | A fresh browser plays in about 7 s at 20 Mbit/s. Later visits start in a second or so, from the browser's own copy |
| Saves and settings on the gateway | Done | Restored before the game starts, plus the Players table |
| Docker test gateway and scripts | Done | [Test gateway in Docker](deployment.md#test-gateway-in-docker) |
| Licenses page and CREDITS | Done | Texts taken from the pinned source trees |
| Signed build | Done | The project's own self-signed certificate (its fingerprint in each release's notes) |

## M2 — Game data and saves

| Deliverable | Status | Notes |
|---|---|---|
| A map waits for its data | Done | Level changes, new games and saved games pause and show the map's download instead of failing (patch 07) |
| Late maps load fast | Done | Texture files stored uncompressed in the packs: a late map loads in under a second instead of 20 |
| Saves across browsers | Done | Anonymous, or signed in with a name and password to keep them and play from any browser |
| Edge and Firefox | Done | Both play. Safari is untested (no Mac here) |
| Other releases and mods | Idea | Files the manifest doesn't know land in a catch-all pack. Beyond one copied map, untested |
| Brotli for the client and packs | Idea | Smaller downloads |

## M3 — Gateway operation

| Deliverable | Status | Notes |
|---|---|---|
| Admin Settings | Done | Master password (set with a code from the gateway log), optional play password, storage limits ([Admin Settings](deployment.md#admin-settings)) |
| Version test | Done | Plays a new game and a deathmatch in headless Chrome on each Ignition version: 8.3.0, 8.3.1, 8.3.10, 8.3.11-rc1 and 2027.2.0-beta2 |

## M4 — Server on the gateway

The big one. Single player runs entirely in the browser, but a match needs a server everyone can
reach. So the engine's dedicated server and the game code are compiled to WebAssembly a second
time, for WASI, and run inside the gateway's JVM on Chicory, tied together by a small linker
written in Java. Players' browsers reach it over a WebSocket on the gateway's own web port.

| Deliverable | Status | Notes |
|---|---|---|
| Feasibility spike | Done | Showed the linking works, given a fix to Chicory for calls between modules ([`spike/route-c/`](../spike/route-c/README.md)) |
| Chicory fix upstream | On hold | Filed upstream, but unlikely to land, so the module carries its own patched Chicory classes |
| Dedicated server in Chicory | Done | A map up in about a second, and frames well under a millisecond on an empty server ([The game server](building.md#the-game-server-multiplayer)) |
| Browsers joining a match | Done | The engine's network socket becomes the play page's WebSocket (patch 09). Each match is a little network of its own, and a reload takes your slot back |
| Multiplayer and Matches on the start page | Done | Host and Play, Start Server Only, Join, Link and End |
| Load test | Done | Six browsers fighting on crossfire took under a fifth of a core ([Multiplayer](deployment.md#multiplayer)) |
| Hardening | Done | An engine error ends only its own match, dropped players reconnect, a hidden tab keeps playing, and a 30-minute soak of four matches kept its memory flat |
| JIT warm-up | Done | After the first Host, a throwaway server plays with players of its own for up to 20 s, stopping once real players join, so the JVM gets a head start compiling the server's code |
| Internet-like links | Done | A steady link plays fine, even at 500 ms. Stalls, where a lost packet holds the rest back, make other players and monsters stutter |
| Update rate | Done | 60 updates and 60 commands a second, up from the engine's 20 and 30 |
| Licenses for the server's parts | Done | wasi-libc, libc++ and Chicory in the licenses page and CREDITS |

## M5 — Release 1.0.0

The part where a prototype turns into something you can hand to someone else. As usual, it took
longer than the features did.

| Deliverable | Status | Notes |
|---|---|---|
| Play test | Done (2026-11-30) | Mine, just before release. Very satisfied; the one thing I flagged, tiny kill icons in matches, is fixed |
| Version number | Done | 1.0.0 (module 1.0.0.2026113002) |
| Signed packages for 8.3 and 2027 | Done | Built from a clean tree and version-tested on all five Ignition versions |
| Reviews | Done | Several rounds of independent review: security, performance, docs and licenses, then a last pass on what a request can grow, what each ending frees, and what two threads share. That last one found ways a player could fill a match's memory or the gateway's disk. All fixed; two smaller items followed in [1.1.0](#m6--release-110-hd-models) |
| HUD for big screens | Done | Half-Life's HUD was drawn at its 1998 pixel size, so on a 1920-wide game the kill notices, ammo and chapter titles were tiny. Now it's drawn as on a 960-wide screen and stretched, so it's twice the size at 1080p. Found in the play test |
| Diagnostics and metrics | Done | Every session reports its downloads, level loads, frame rate and stalls. A Diagnostics switch records each freeze in detail for play testing ([Diagnostics and metrics](deployment.md#diagnostics-and-metrics)) |
| Release script and install guide | Done | `scripts/package-release` makes the signed modules, a setup zip and the complete source, ready for a draft GitHub release ([Releases](building.md#releases)) |
| Docs and diagrams | Done | Mermaid diagrams in [Architecture](architecture.md) |
| Screenshots | Planned | To be retaken with the bigger HUD, if wanted ([Screenshots and the gameplay clip](building.md#screenshots-and-the-gameplay-clip)) |

## M6 — Release 1.1.0: HD models

A Steam install of Half-Life comes with Gearbox's High Definition pack from Blue Shift, in
`valve_hd`. The original game has an option for it, and so does this one now. Plus the two small
items 1.0.0's last review left for later, and a full loadout for single player.

| Deliverable | Status | Notes |
|---|---|---|
| Import `valve_hd` | Done | `import-game-data` copies it beside `valve` when the install has it. No `valve_hd`, no HD option, and nothing else changes |
| The hd pack | Done | 115 files, 6.4 MB, built with the others but kept out of the download order. Only browsers set to HD fetch it |
| Models on the Player bar | Done | HD (the default) or Original (Valve's own default since 2023), kept per browser. Without `valve_hd`, Original. It applies to the next game: the pack is mounted before the engine starts, never halfway through one |
| HD in matches | Done | The match server keeps the original models, as GoldSrc's do, and there's no HD player model, so HD and Original players mix freely in one match |
| A match page's files before it joins | Done | The server's list of files now waits until the page has fetched whatever it lacks, one file at a time out of the gateway's packs (patch 13). On crossfire that's two files, 199 KB, and joins work with the server's downloads turned off |
| Per-address limits | Done | Tickets, hosted matches and players in matches are now counted per network address too, not only per browser cookie, which a script can make up. Set so a few dozen colleagues behind one proxy can still play ([Multiplayer](deployment.md#multiplayer)) |
| Behind a reverse proxy | Done | A Trusted Proxies setting, so lockouts and the per-address limits count each player behind the proxy, not the proxy, and the nginx setup that works, tested with a real nginx ([Behind a reverse proxy](deployment.md#behind-a-reverse-proxy)) |
| Full loadout option | Done | "Start with Full Health, Armor and Weapons" on the Single Player card, off by default, for any start: the suit charged to 100, every weapon with full ammo, as the chapter begins and again after dying there. New Game and Anomalous Materials get it through the airlock. Replaces the chapter kit that was on by default ([Architecture](architecture.md#in-the-browser)) |
| Tests | Done | HD and Original on c1a0 and c1a1, saves loaded with the other setting both ways, a mixed match, the integrated Radeon (no measurable cost), and the version test on all five Ignition versions |
| Owner's play test | Done | Mine: how the HD people and weapons look and feel in a few chapters, now that HD is the default, and the HEV suit reading out a few power levels as the loadout's batteries go in |

## M7 — Match stats and game events as tags

Two things a deathmatch on an industrial gateway was clearly missing: bragging rights, and a way
for the plant's own project to notice. Both come from the match server's own log, which the game
has always written and nobody here was reading.

| Deliverable | Status | Notes |
|---|---|---|
| Names and chat kept out of the log's format | Done | Patch 14: a name loses its quotes, angle brackets and control characters, and a chat message ends at its first line break, so nobody can type a fake kill into the log ([Engine patches](building.md#engine-patches)) |
| Reading the match's log | Done | The game's standard kill, suicide and join lines, echoed to the server's console, never written to disk. Players are known by their browser's connection, not by the name in the console |
| Stats for signed-in players | Done | Kills, deaths and K/D against other players, suicides apart, best weapon, matches and time played, in the player's folder. One line on the start page's Player bar ([Stats and the leaderboard](deployment.md#stats-and-the-leaderboard)) |
| Leaderboard | Done | Top 10 by kills, for players who opt in. Nobody's on it until they say so |
| `[GameHalfLife]` tag provider | Done | Off by default. Kills, deaths, suicides, the frag leader and frag limit, players, the last 20 events, written at most once a second. Turned off, the tags go Bad and the project's alarms on them stay ([Game events as tags](deployment.md#game-events-as-tags)) |
| An example for projects | Done | [`game-tags-example.json`](game-tags-example.json): a Diagnostic, auto-acknowledged alarm on the frag limit, a kill streak alarm, and a tag event script |
| Tests | Done | An offline check of the log parser, and a real deathmatch between two signed-in headless Chromes with the tags, an alarm firing, the stats files and the leaderboard checked. Version test on all five Ignition versions |

## M8 — Release 1.1.1: the game code on its own

Valve has said its Half Life 1 SDK License and the GPL'd Quake code don't mix
([the notice](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)). The
engine is GPL and descends from Quake; the game code is Valve's SDK. So they stop shipping in one
package: the module keeps the engine, the menu and our own code, and the game code isn't released at all. The admin
builds it from the source and copies it beside the game data. The 1.0.0 and 1.1.0 downloads, which had both in the
module, are gone.

| Deliverable | Status | Notes |
|---|---|---|
| The game code out of the module | Done | The browser's two libraries and `hl.so` go into `build/gamecode/`, with their license texts and a README; the module keeps a list of each file's size and SHA-256 and uses only a matching copy ([Game code](deployment.md#game-code)) |
| "No game code" on the start page | Done | Until it matches, the start page says what's wrong and stays disabled. The packs build meanwhile, and the game code is picked up without a restart |
| Build it yourself | Done | The game code isn't released: install.md's step 3 builds it from the source. The module takes it when it matches its own build, or was built from the same source on another machine ([Game code](deployment.md#game-code)) |
| The license, plainly | Done | The README says why the game code is separate, and that it's for personal, non-commercial use only. It also says what personal use means: your own gateway, a private network, no demos to clients. CREDITS lists the module and the game code apart |
| Tests | In progress | The single player and a deathmatch on 8.3.1 with the game code from its folder, the missing, incomplete and wrong-version cases, and the game code arriving after the module. The version test on all five Ignition versions with the release build is next |

---

## Demo build

A demo, not a feature: the release module has none of it. The plant follows the featured player,
and each device is named for what it measures, so you can watch the mimic and tell what they're
doing.

| Deliverable | Status | Notes |
|---|---|---|
| `-Demo` packaging and the release check | Done | `mvn -Pdemo`, then `package-halflife-modl -Demo`; the packaging fails if a release jar holds any demo code ([Building](building.md#the-demo-build)) |
| A plant driven by the game | Done | Movement runs the Stride Pump and Cardio Fans, health is the Blood Bank, the magazine the Ammo Vat, each shot heats the Lead Smelter by its damage and damage taken the Windup Furnace, a death trips the line (Man Down). Real alarms, acknowledged in Perspective. No disclaimers on the screens: every device says what it measures |
| Perspective to the game | Done | `DemoLink/` commands: the manual trip, a chat line, restart the map. One every 2 seconds, chat text filtered |
| A loop the player closes | Done | TIC-101 on the Lead Smelter: the player's fire is the loop's output, a PID on a twin of the furnace is the score to beat (IAE and time in tolerance over 2 minutes), the setpoint moves from the dashboard, and a reload lights WINDUP |
| Featured Player panel | Done | Health, suit, weapon, frags, the map and its time, and a compass and radar that turn with the player (patch 15) |
| The game's side | Done | The plant mirror (TIC-101's bar, the line's state), the alarm banner and a slow, faint pulse on the play page |
| The Perspective project | Done | Written by a script as files, installed by `setup-ignition-container --demo` |
| The demo on an ordinary laptop | Planned | The whole script under the test bed's average profile, before the first real demo |

---

## Later

| Item | Status | Notes |
|---|---|---|
| Co-op | Idea | Deathmatch only for now |
| Resume after the browser closes | Idea | Single player with its server on the gateway, so a game outlives its tab |
| The chat line on big screens | Idea | The "say:" line you type a chat message in is drawn with the console's font, which the HUD's scaling doesn't reach, so it stays small at 1080p. Needs a small engine patch |
| A sharper scoreboard | Idea | Since the HUD doubled at 1080p, the multiplayer scoreboard's bitmap font is stretched too, and looks a bit blocky. Its column headers already ran together before. Drawing it at its own size would take a change in the game's HUD code |
| Crash loading a save made mid-swing | On hold | A save made with the crowbar mid-swing can crash in its first frames after loading. Seen in headless tests only. The crowbar holds a grudge |
| Menu background later | On hold | The menu's HD background is about 30% of a first visit's download. Fetching it later means a plain menu the first time |
| WebGL 2 | Idea | No faster in a quick try, and it doesn't start with the build's current settings |
| Uplink, and deathmatch maps in single player | Idea | Their data is already in the packs; they just aren't on the start page |

---

## Decisions

The calls that shaped the project, newest last.

| Date | Decision |
|---|---|
| 2026-11-28 | Xash3D FWGS with hlsdk-portable as separately loaded modules; the HL linking exception on our own files |
| 2026-11-28 | Rad-Therapy (clean-room game code on FTE) tried: a no-go as released |
| 2026-11-28 | Single player runs in the browser; a server on the gateway (multiplayer) later |
| 2026-11-29 | M0 go; mockups approved; accent `#d9541e`; my logo; a loading screen with a percentage and a heartbeat |
| 2026-11-29 | The module's own self-signed certificate |
| 2026-11-29 | Single player first; multiplayer an optional extra. The source stands on its own, with no references to other projects |
| 2026-11-30 | Multiplayer merged for 1.0, after the pre-release audit; 60/60 update rates in matches; the warm-up starts with the first Host, not with the start page |
| 2026-11-30 | Downloads stay on in matches, with a cap per player: a match page can join before all its packs are in |
| 2026-12-02 | HD models as a per-browser Player bar setting, Models: HD or Original. HD by default, Original a choice the browser keeps (my play test still to confirm it). No admin switch: a gateway without `valve_hd` simply has no HD, and its players get Original. The 6.4 MB pack joins a first visit's download unless the player picks Original |
| 2026-12-02 | 1.1.0 is the HD models plus the two 1.0.x items: a match page's files before it joins, and per-address limits. Match stats and game events as tags (M7) go out in it too, so one play test covers them all |
| 2026-12-02 | Stats for signed-in players in matches: the one thing a match now keeps. K/D counts other players only, suicides apart; the leaderboard is opt-in per player. Single player keeps no stats |
| 2026-12-02 | A demo build, on its own branch: a plant made up by the module in `[GameHalfLife]DemoPlant/` and run by the featured player's game, a Perspective project installed by the setup script, a deathmatch on crossfire as the demo's game |
| 2026-12-02 | No disclaimers on the demo's screens: each plant device is named for what it measures (the Blood Bank is health, the Ammo Vat the magazine), and the guard keeps demo mode off real gateways |
| 2026-12-02 | Game events as tags in a provider of the module's own, `[GameHalfLife]` ("Game" in the name so nobody mistakes it for plant data). Off by default, matches only, no player names unless the admin turns them on, Bad quality rather than deleted when off. Docs and an example tags JSON, no sample project |
| 2026-12-02 | A full loadout option for single player in 1.1.0, off by default for every start, given again after dying on that level, never on a loaded save. Ammo topped up to the maximum. New Game and Anomalous Materials get it once the player is through the airlock, as wearing a suit there would shut them in |
| 2026-12-03 | Half-Life's game code leaves the module, after Valve's statement that the Half-Life 1 SDK and the GPL'd Quake source aren't license-compatible. The module no longer ships the game code; it's a separate download, combined only where it runs (the admin's own gateway and its players' browsers), for personal, non-commercial use. The 1.0.0 and 1.1.0 downloads were withdrawn; 1.1.1 replaces them |
| 2026-12-03 | The game code isn't released at all: each admin builds it from the source, and the module also takes game code built from the same source on another machine (a source hash in its list). Personal use spelled out: your own gateway, a private network, no demos to clients. The admin passes the engine and the game code on to their players' browsers, at their own responsibility |
| 2026-12-03 | The emblem is a crowbar drawn for this project in the accent, under its license (`media/emblem.svg`), in place of Valve's Half-Life logo: no Valve artwork on the pages |
