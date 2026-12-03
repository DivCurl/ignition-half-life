# Installing Ignition Half-Life

[← Back to the README](../README.md)

Installing a release download takes about ten minutes, most of it copying game data, plus building
the game code from the source, which isn't released. Building everything from source instead? See
[building.md](building.md). Once it's running, [deployment.md](deployment.md)
has the rest.

- [What you need](#what-you-need)
- [1. Choose the module](#1-choose-the-module)
- [2. Copy your game data](#2-copy-your-game-data)
- [3. Build the game code](#3-build-the-game-code)
- [4. Install the module](#4-install-the-module)
- [5. Finish setup](#5-finish-setup)
- [More](#more)

---

## What you need

- An Ignition gateway, 8.3.0 or later or 2027.2 or later, and access to its Gateway Config pages
  (the tested versions are under Compatibility in the README)
- **Your own copy of Half-Life.** No game data is included. The 25th anniversary release from
  Steam is the one tested
- The release's downloads: the module, the setup zip and the source zip (for the game code)
- A machine to build the game code on, Linux or Windows with Git Bash: the toolchain downloads
  about 1.3 GB ([building.md](building.md#toolchain))
- Browsers with WebGL and WebAssembly, and about 300 MB of room for the game data (they keep it,
  so later visits download nothing)
- A gateway heap of 2 GB or more if players will host matches: `wrapper.java.maxmemory=2048` in
  the Ignition install folder's `data/ignition.conf`, then restart the gateway. Each match's server
  runs inside the gateway, at about a seventh of a core and 120 MB with six players. My tests all ran
  with 3 GB; a stock install's 1 GB is untested with matches running

---

## 1. Choose the module

| Gateway | File |
|---|---|
| Ignition 8.3 | `halflife-perspective-vX.Y.Z.BUILD-signed.modl` |
| Ignition 2027.2 or later | `halflife-perspective-vX.Y.Z.BUILD-ign2027-signed.modl` |

Both use the same game code, built from the same release's source (step 3).

To check a download against the release's `SHA256SUMS.txt`:

```powershell
Get-FileHash halflife-perspective-*.modl -Algorithm SHA256    # Windows
```
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing                   # Linux, macOS (shasum -a 256)
```

---

## 2. Copy your game data

The setup zip's `import-game-data` script copies what the module needs from your Half-Life folder
(the one holding `valve`) into the gateway's `user-lib/halflife/`. Unzip the setup zip on the
gateway machine and run it from there (on Windows, in a PowerShell run as administrator, since it
writes under `C:\Program Files`):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\import-game-data.ps1 "C:\Program Files (x86)\Steam\steamapps\common\Half-Life" "C:\Program Files\Inductive Automation\Ignition\user-lib\halflife"
```
```bash
bash scripts/import-game-data.sh ~/Half-Life /usr/local/bin/ignition/user-lib/halflife
```

Swap in your own Half-Life and Ignition folders. Gateway on another machine? Leave out the second
argument; the data lands in `assets/halflife-data/` next to the scripts, and you copy the `valve`
and `valve_hd` folders inside it to the gateway's `user-lib/halflife/`. It's about 490 MB.

`valve_hd` is the High Definition models pack. A default Steam install includes it, and the script
copies it when it's there. Without it, everything works the same, but players get the original
models only.

Steps 2 to 4 can go in any order. The module notices data copied in later, waits for the copy
to finish, and builds its packs without a restart.

---

## 3. Build the game code

Half-Life's game code isn't in the module: it's under Valve's Half Life 1 SDK License, which
doesn't mix with the GPL the module is under, so it isn't released at all (the README's
[License](../README.md#license) section has the why). You build it from the source of the same
release as the module, on any machine with the toolchain ([building.md](building.md#toolchain)).
From the source folder, in Git Bash on Windows:

```bash
scripts/get-toolchain.sh --wasi   # once: Emscripten, wasi-sdk and the pinned upstream trees, into vendor/
scripts/build-server.sh
scripts/build-client.sh
```

The game code lands in `build/gamecode/`. Copy that folder to the gateway's
`user-lib/halflife/gamecode/`. On Linux, give it to the gateway's user (`chown -R`).

It's for personal, non-commercial use only: your own gateway, not your employer's or a customer's,
on a private network, and no demos to clients. Don't pass it on. Its `README.txt` has the terms.

The module checks the files before it uses them. It takes the files it was built with, or files
built from the same version's source (`build/gamecode/gamecode.properties` records which), and won't
use another version's. Until it has a match, the start page says **Game Data: No game code**. See
[Game code](deployment.md#game-code).

---

## 4. Install the module

1. **Gateway Config → Modules → Install or Upgrade Module**, and choose the `.modl`.
2. The module is signed with a self-signed certificate (I'm one person, not a certificate
   authority), so the gateway asks you to review and accept it. The release notes have its SHA-256
   fingerprint to compare.

Upgrading is the same: install the newer `.modl`, then build its release's game code and copy it
over the old one. Settings, signed-in players' saves and the game data are kept. Running matches end with the restart, and so do anonymous players' games, saves
included.

---

## 5. Finish setup

1. Open `http://<gateway>:8088/system/halflife`.
2. **[Admin Settings]** asks you to set a master password, using a **setup code** from the gateway
   log (the gateway's web interface, or `logs/wrapper.log` in the Ignition folder; search for
   "setup code"). The master password opens Admin Settings: an optional play password, player
   storage, and how long signed-in players' saves are kept (7 days by default).
3. On its first start the module builds the browsers' data packs from your game data. That takes a
   few seconds, not even long enough for coffee. The start page says when it's ready.
4. Pick New Game (or a chapter) and press **Start Game**. The first visit downloads about 22 MB (16 MB
   with **Models: Original** on the Player bar), then the rest while you play. For multiplayer, use **Host and Play** under Multiplayer, or join a match
   under Matches. The first match takes a few seconds to get its server ready.

---

## More

- [deployment.md](deployment.md): access and passwords, players and saves, multiplayer, diagnostics,
  file locations, upgrades and backups
- [Compatibility](../README.md#compatibility): the Ignition versions and browsers tested
- `/system/halflife/licenses` on the gateway: the licenses of the module and what it includes, and
  the installed game code's (its `licenses/` folder)
