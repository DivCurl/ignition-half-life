# Match server warm-up (branch multiplayer), 2026-11-30

For NOTES.md 7.7. Measured on halflife-mp (Ignition 8.3.1, Java 17, Linux container, 32 cores),
`spike/route-c/warmup-measure.sh` (a fresh JVM each run unless noted; `load-test.sh`, 3 headless
browsers on crossfire for 90 s, moving, turning and firing; the browsers share the machine, so
frame maxima are noisy). Outputs: `spike/route-c/runs/warmup-*.txt`.

## What was built

- **Stall attribution:** GameServer's stall report now says how long the JVM itself was paused
  meanwhile (a canary thread that wakes every 10 ms and records how late it woke). Every stall
  below was the match's own work with the JVM not paused (the GC MXBean figure lags; the canary
  doesn't).
- **Patch 10** (`engine/patches/10-engine-server-warmup.patch`, gateway server only:
  `XASH_HOSTED_LOOP`): `engine/server/sv_warmup.c`, console command `ignition_warmup N` (0: end and
  print a count). N players that do what a browser's do, through the same code: a challenge and
  `connect` (protinfo with the browser's extensions, netchan cookie), `new`, `sendres`, `spawn`,
  `begin` as string commands, then each frame a `clc_move` (two backups, delta-coded usercmds and
  their checksum) and `clc_delta`, running, turning, jumping, ducking, firing both modes, changing
  weapons, leaving and joining again every 4-9 s. Packets are built in C and handed to
  `Netchan_Process` and `SV_ExecuteClientMessage` as received ones (the same steps as
  `SV_ReadPackets`), acknowledging everything the server sent (reliable data, fragments); replies go
  to 10.0.9.N, which nobody reads. Locally: 24 joins and 80,000+ moves in 20 s, 0 packets rejected.
- **WarmUp** (`ignition-module/server`): a throwaway server on the compile thread right after the
  modules are compiled (`GameServers.prepare`), at low priority: `ServerNet.NONE`, crossfire,
  sys_ticrate 1000, 8 players, a frame a millisecond, for `-Dhalflife.warmupSeconds` (default 20,
  0 off); it stops early when the gateway stops or once a match has a player. One log line
  ("game server warm-up done/cut short after ..."). `-Dhalflife.warmupTrace=true`: each second's
  frame times. `java ... com.halflife.server.WarmUp MODULES GAMEDATA WORKDIR [MAP]` runs one
  without a gateway (`HL_RUNS=2`: twice, the second warm).

## Measurements

| Runs | Frame avg 30-100 s | 10-s windows with a frame over 15 ms (30-100 s) | Join stall |
|---|---|---|---|
| Cold, no warm-up (base1-3) | 0.73 / 0.76 / 0.85 ms | 0 / 1 / 1 | 233 / 232 / 167 ms |
| Warm JVM (warm1, after a 100 s match) | 0.50 ms | 0 | 109 ms |
| Full warm-up alongside the first match (warm-a..c) | 0.94 / 0.93 / 0.80 ms | 4 / 4 / 1 | 177 / 146 / 158 ms |
| Players after a finished warm-up (after-a, b) | 0.74 / 0.69 ms | 1 / 0 | 102 / 123 ms |
| Shipped: warm-up stops at the first player (cut-a..c) | 0.79 / 0.68 / 0.89 ms | 0 / 0 / 0 | 135 / 153 / 104 ms |

- Cold runs: one stall each, always while players join; the first minute's frames 0.8-1.4 ms with
  maxima of 15-29 ms, against 0.46-0.66 ms and 2-7.5 ms warm.
- A finished warm-up gives a match nearly a warm gateway's start: the join stall at the warm floor
  (102-123 ms), frames close to warm.
- Run alongside the first match's players, the full warm-up trimmed the join stall but made the
  next minute's frames worse (more 15-30 ms frames, 0.93 ms averages): likely its profile (8
  players, 1000 frames a second) compiled in, then deoptimized once real play differed. Hence the
  stop at the first player.
- In the gateway's flow the first match's browser opens its WebSocket within about 2 s of Host and
  Play, so the shipped warm-up is cut after 2-3 s (2-8 joins). Even so the join stall fell from a
  mean of 211 ms to 131 ms (one-time first-join costs absorbed), with frames as the cold baseline.

## Open, for the owner

- **Start the compile earlier.** The warm-up pays off fully only when it is done before players
  come. Compiling (and warming up) when the start page is opened, rather than on the first Host
  request, would give the first match a warm start; the cost is the compile (about 6 s of one core
  and the compiled classes' memory, kept) plus 20 s of one core and 120 MB on every gateway whose
  start page is opened, multiplayer played or not. That reverses "a gateway nobody plays
  multiplayer on never spends the time or memory", so it is the owner's call; the code needs only
  `games().prepare()` where the start page is rendered.
- **The join stall's warm floor (about 100-120 ms)** is not JIT: it stays on a warm JVM, and the
  warm-up's own joins never take more than about 25 ms, even cold. Something only a real browser
  client sends is behind it: likely its file consistency answer (the server then hashes the
  checked files from disk, through WASI) or its resource and customization upload. Every join holds
  every player in the match up by that much. Worth a look on its own.
- **Garbage reduction** (not started, as asked): no stall in these runs was a JVM pause; a GC pause
  of about 180 ms (Ignition's heap, all matches at once) was seen once before this work (05:43,
  2 x 3 players). The warm-up adds a server's garbage for its 20 s (about 120 MB of wasm memory,
  freed at its end).
