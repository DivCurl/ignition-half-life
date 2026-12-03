/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * With an additional permission for the Half-Life SDK's game libraries (GNU GPL version 3
 * section 7); see LICENSE-EXCEPTION.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.halflife.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * One match: a Half-Life server ({@link HalfLifeServer}) on its own thread, and the browsers'
 * links to it. The match is a small network of its own: the server is 10.0.0.1:27015, each browser
 * 10.0.1.N:27005, an address it keeps for the match's life (a page reload takes its slot back).
 * Packets go both ways through {@link Link}s, one per WebSocket.
 *
 * <p>Deathmatch: up to {@link Options#maxPlayers} players, never paused; ended by its host or the
 * admin, or when nobody has been in it for {@link #IDLE_MS} (unless {@link Options#persistent}).
 */
public final class GameServer implements AutoCloseable {

    public static final int SERVER_IP = (10 << 24) | 1;
    public static final int SERVER_PORT = 27015;
    public static final int CLIENT_PORT = 27005;
    /** A match nobody has been in for this long ends. */
    public static final long IDLE_MS = 10 * 60_000L;
    /** The engine's server frames a second (its sys_ticrate). */
    static final int TICRATE = 100;

    /** Where the match's packets for one browser go (its WebSocket). */
    public interface Sink {
        void send(byte[] packet);

        /** The match has ended, or another page of the same browser took its place: close, saying why. */
        default void close(String reason) {
        }
    }

    /** A new match's settings. */
    public static final class Options {
        public String map = "crossfire";
        /** Player slots, 2 to 32 */
        public int maxPlayers = 8;
        /** Frag and time (minutes) limits; 0: none */
        public int fragLimit = 20, timeLimit = 15;
        /** The browser that started it: it (or the admin) may end it */
        public String host;
        /** The network address it was started from, as the gateway saw it (matches per address) */
        public String hostAddress = "";
        /** The host's player name, for the matches list */
        public String hostName = "";
        /** Kept running when nobody is in it (the admin's choice) */
        public boolean persistent;
        /** More engine arguments (tests: "-dev", "2" for host_error and the like) */
        public List<String> extraArgs = new ArrayList<>();
    }

    /** One browser's link to the match. */
    public final class Link {
        final int ip;
        final Sink sink;
        /** The player's name as the gateway knows it (the start page's), for the matches list */
        final String name;
        final AtomicLong bytesUp = new AtomicLong(), bytesDown = new AtomicLong();
        volatile boolean open = true;

        Link(int ip, Sink sink, String name) {
            this.ip = ip;
            this.sink = sink;
            this.name = name == null ? "" : name;
        }

        /** A packet from the browser. */
        public void fromClient(byte[] packet) {
            if (open && packet.length > 0) {
                bytesUp.addAndGet(packet.length);
                // Packets past the caps are lost, as UDP's may be: a page sending too fast can't
                // fill the gateway's memory between two server frames, nor crowd out the others
                AtomicInteger mine = queuedFrom.computeIfAbsent(ip, k -> new AtomicInteger());
                if (mine.incrementAndGet() > MAX_QUEUED_PER_PLAYER) {
                    mine.decrementAndGet();
                    dropped.incrementAndGet();
                    return;
                }
                if (queued.incrementAndGet() > MAX_QUEUED) {
                    queued.decrementAndGet();
                    mine.decrementAndGet();
                    dropped.incrementAndGet();
                    return;
                }
                toServer.add(new ServerNet.Packet(ip, CLIENT_PORT, packet));
            }
        }

        /** The browser is gone (its WebSocket closed). */
        public void close() {
            detach(this);
        }

        /** This browser's address on the match's network. */
        public String address() {
            return ServerNet.format(ip, CLIENT_PORT);
        }
    }

    private final String id;
    private final Options options;
    private final Consumer<String> log;
    private final Path workDir;
    private final ConcurrentLinkedQueue<ServerNet.Packet> toServer = new ConcurrentLinkedQueue<>();
    /** Packets waiting for the server, and those dropped past {@link #MAX_QUEUED} */
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();
    static final int MAX_QUEUED = 4096;
    /** Packets waiting from each address: one player can't take the whole queue */
    private final Map<Integer, AtomicInteger> queuedFrom = new ConcurrentHashMap<>();
    static final int MAX_QUEUED_PER_PLAYER = 256;
    private final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
    private final Map<Integer, Link> links = new ConcurrentHashMap<>();
    private final Map<String, Integer> addresses = new ConcurrentHashMap<>();
    private final AtomicInteger nextIp = new AtomicInteger(2);
    /** When each address's last link closed (under this object's lock): it may go to a new browser later */
    private final Map<Integer, Long> freedAt = new HashMap<>();
    /**
     * How long an address rests before another browser may have it: longer than the engine takes
     * to drop a client that went silent (sv_timeout, 65 s), so the newcomer can't take over the
     * old player's place in the game
     */
    static final long ADDRESS_REST_MS = 120_000L;
    private final long started = System.currentTimeMillis();
    private final Thread thread;
    private volatile boolean running = true, ended;
    private volatile String endReason = "";
    private volatile String lastError = "";
    /** The server's config file, in the match's work folder (valve/): see the constructor */
    static final String MATCH_CFG = "ignition-match.cfg";

    /**
     * Whether a match's server sends players files they lack: -Dhalflife.matchDownloads (default
     * true). The browsers fetch every file a pack holds from their packs first, so with the
     * gateway's own data this is only a fallback (files no pack holds); false turns it off.
     */
    static boolean downloads() {
        return !"false".equalsIgnoreCase(System.getProperty("halflife.matchDownloads", "true").trim());
    }

    /** How long a match may be without its map (after an engine error) before it ends */
    static final long NO_MAP_MS = 5_000L;
    /** A match whose map hasn't come up in this long ends */
    static final long MAP_START_MS = 90_000L;
    private volatile long idleSince = System.currentTimeMillis();
    private volatile long frames, memoryBytes;
    /**
     * Stalls: a frame that starts more than {@link #STALL_NANOS} after the one before (the players
     * see the match hitch). The last few are kept, with how much of the wait was the engine's own
     * frame and how much the gateway's garbage collection; each is also logged (at most 20 a minute).
     */
    static final long STALL_NANOS = 100_000_000L;
    private final AtomicLong stalls = new AtomicLong();
    private final java.util.ArrayDeque<String> recentStalls = new java.util.ArrayDeque<>();
    private long logMinute;
    private int loggedThisMinute;

    /**
     * The JVM's own pauses (garbage collection, safepoints), seen by a thread that wakes every
     * 10 ms: how late it woke, by when. A stall whose time the canary also lost was the JVM's, not
     * the match's own work (cold code still being compiled, say).
     */
    static final class Canary {
        private static final int N = 256;
        private static final long[] at = new long[N], late = new long[N];
        private static int next;
        private static Thread thread;

        static synchronized void start() {
            if (thread != null) {
                return;
            }
            thread = new Thread(() -> {
                long last = System.nanoTime();
                while (true) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long now = System.nanoTime(), lost = now - last - 10_000_000L;
                    if (lost > 20_000_000L) {
                        synchronized (Canary.class) {
                            at[next] = now;
                            late[next] = lost;
                            next = (next + 1) % N;
                        }
                    }
                    last = now;
                }
            }, "halflife-canary");
            thread.setDaemon(true);
            thread.setPriority(Thread.MAX_PRIORITY);
            thread.start();
        }

        /** Stops it (the module stops: no thread of it left behind). */
        static synchronized void stop() {
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
        }

        /** Milliseconds the JVM was paused between these two times (the canary's lost time). */
        static synchronized long pausedMs(long from, long to) {
            long t = 0;
            for (int i = 0; i < N; i++) {
                if (late[i] > 0 && at[i] > from && at[i] - late[i] < to) {
                    t += Math.min(at[i], to) - Math.max(at[i] - late[i], from);
                }
            }
            return Math.max(0, t) / 1_000_000;
        }
    }

    private static long gcMillis() {
        long t = 0;
        for (java.lang.management.GarbageCollectorMXBean b : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            t += Math.max(0, b.getCollectionTime());
        }
        return t;
    }

    private void stalled(long gapNanos, long workNanos, long gcMs, long jvmMs) {
        stalls.incrementAndGet();
        String s = String.format(Locale.ROOT, "{\"t\":%d,\"gapMs\":%d,\"frameMs\":%d,\"gcMs\":%d,\"jvmPauseMs\":%d,\"players\":%d}",
                (System.currentTimeMillis() - started) / 1000, gapNanos / 1_000_000, workNanos / 1_000_000, gcMs, jvmMs, links.size());
        synchronized (recentStalls) {
            recentStalls.addLast(s);
            while (recentStalls.size() > 5) {
                recentStalls.removeFirst();
            }
        }
        long minute = System.currentTimeMillis() / 60_000;
        if (minute != logMinute) {
            logMinute = minute;
            loggedThisMinute = 0;
        }
        if (loggedThisMinute++ < 20) {
            log.accept("[match " + id + "] stall: " + gapNanos / 1_000_000 + " ms between frames (the frame's own work "
                    + workNanos / 1_000_000 + " ms, the JVM paused " + jvmMs + " ms, garbage collection " + gcMs + " ms; "
                    + links.size() + " players)");
        }
    }

    /** Frame work in the last sample window: total and longest (nanoseconds), and its frames */
    private long windowWork, windowMax, windowFrames;
    private volatile double frameMs, frameMaxMs;
    /** What the match's thread allocated (its garbage), MB a second over the last sample window */
    private volatile double allocMBps;
    private long lastAlloc = -1;

    /** Bytes the current thread has allocated so far (HotSpot's counter), or -1. */
    private static long threadAllocated() {
        java.lang.management.ThreadMXBean b = java.lang.management.ManagementFactory.getThreadMXBean();
        return b instanceof com.sun.management.ThreadMXBean
                ? ((com.sun.management.ThreadMXBean) b).getThreadAllocatedBytes(Thread.currentThread().getId()) : -1;
    }

    /**
     * Starts a match on its own thread.
     *
     * @param programs the server's modules, compiled ({@link HalfLifeServer#programs})
     * @param gameData the folder that holds valve/
     * @param matchesDir the folder for the matches' work folders (each deleted with its match)
     * @param log the engine's console and the match's events, a line at a time
     */
    public GameServer(String id, Map<String, Linker.Library> programs, Path gameData, Path matchesDir, Options options,
                      Consumer<String> log) throws IOException {
        this.id = id;
        this.options = options;
        this.log = log;
        this.workDir = Files.createDirectories(matchesDir.resolve(id));
        // The match stays on its map (at the frag or time limit the game goes on to the next map
        // in mapcycle.txt: here that's the same one, so players need no other map's data)
        Files.createDirectories(workDir.resolve("valve"));
        Files.writeString(workDir.resolve("valve/mapcycle.txt"), options.map + "\n");
        // The server's config (servercfgfile): runs after the command line, once. The game data's
        // own server.cfg first (the admin's settings), then what the match needs, so a server.cfg
        // can't undo them: the host's limits, the rates, no uploads, and downloads on unless the
        // admin turned them off (a page fetches the files the server names out of the gateway's
        // packs before its client checks them, patch 13; the server sends only what no pack holds, and
        // patch 12 caps what may wait for one player)
        Files.writeString(workDir.resolve("valve/" + MATCH_CFG), String.join("\n",
                "// Written by the Ignition Half-Life module for this match",
                "exec server.cfg",
                "sv_lan 1",
                "sv_lan_rate 100000",
                "sv_allowupload 0",
                "sv_allowdownload " + (downloads() ? 1 : 0),
                "sv_send_resources 1",
                "mp_fraglimit " + Math.max(0, options.fragLimit),
                "mp_timelimit " + Math.max(0, options.timeLimit),
                // The match's log (kills, suicides, who connected from where) echoed to the
                // console, never written to the disk: the gateway reads it for stats and events
                "mp_logfile 0",
                "mp_logecho 1",
                "log on",
                "") );
        HalfLifeServer.Config cfg = new HalfLifeServer.Config();
        cfg.gameData = gameData;
        cfg.workDir = workDir;
        final String[] previous = {""};
        cfg.console = line -> {
            // The engine's errors, for the reason a match ends with: a Host_Error names itself; a
            // fatal one (Sys_Error) is the line before "Issuing host shutdown due to ... error"
            // Checked before trim(): a player's chat line starts with a control character the
            // game puts there, which trim() would remove, letting a player named Host_Error fake one
            String raw = line.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("^\\[[0-9:]+\\] ", "");
            String plain = raw.trim();
            if (raw.startsWith("Host_Error")) {
                lastError = plain;
            } else if (raw.startsWith("Issuing host shutdown") && plain.contains("error") && lastError.isEmpty()) {
                lastError = previous[0];
            }
            previous[0] = plain;
            log.accept("[match " + id + "] " + line);
        };
        cfg.net = net;
        // -noip6: the match's network is IPv4 (the gateway's virtual addresses)
        cfg.args.addAll(List.of("-noip6", "+maxplayers", Integer.toString(Math.max(2, Math.min(32, options.maxPlayers))),
                // sv_lan paces each player by sv_lan_rate, 20000 bytes a second by default: at 60
                // updates a second a busy 32-player match would get fewer; the engine's maximum
                "+sys_ticrate", Integer.toString(TICRATE), "+sv_lan", "1", "+sv_lan_rate", "100000", "+hostname", "Ignition Half-Life",
                // No uploads from players (custom sprays): the server would keep them in its memory
                // (MATCH_CFG sets this again after server.cfg)
                "+sv_allowupload", "0", "+servercfgfile", MATCH_CFG,
                "+mp_fraglimit", Integer.toString(Math.max(0, options.fragLimit)),
                "+mp_timelimit", Integer.toString(Math.max(0, options.timeLimit)),
                // the log from the first map's start (MATCH_CFG sets it again after server.cfg)
                "+mp_logfile", "0", "+mp_logecho", "1", "+log", "on"));
        cfg.args.addAll(options.extraArgs);
        cfg.args.addAll(List.of("+map", options.map));
        Canary.start();
        thread = new Thread(() -> run(programs, cfg), "halflife-match-" + id);
        thread.setDaemon(true);
        thread.start();
    }

    /** The server's network: packets from the browsers in, packets to them out. */
    private final ServerNet net = new ServerNet() {
        @Override
        public int bind(int port) {
            return port == 0 || port == SERVER_PORT ? SERVER_PORT : -1;
        }

        @Override
        public void send(int ip, int port, byte[] data) {
            Link l = links.get(ip);
            if (l != null && l.open) {
                l.bytesDown.addAndGet(data.length);
                l.sink.send(data);
            }
        }

        @Override
        public Packet receive() {
            Packet p = toServer.poll();
            if (p != null) {
                queued.decrementAndGet();
                AtomicInteger from = queuedFrom.get(p.ip);
                if (from != null) {
                    from.decrementAndGet();
                }
            }
            return p;
        }
    };

    private void run(Map<String, Linker.Library> programs, HalfLifeServer.Config cfg) {
        HalfLifeServer server = null;
        try {
            server = new HalfLifeServer(cfg, programs);   // in the try: out of memory here ends the match too
            server.start();
            long period = 1_000_000_000L / TICRATE, next = System.nanoTime(), lastSample = next;
            boolean mapSeen = false;
            long noMapSince = 0, lastStart = 0, lastWork = 0, gcBefore = gcMillis();
            while (running && server.running()) {
                String cmd;
                while ((cmd = commands.poll()) != null) {
                    server.command(cmd);
                }
                long t0 = System.nanoTime();
                // A stall: this frame comes late (the wait counts the last frame's work, as the
                // players feel it); not while the map loads (its first frames)
                if (lastStart != 0 && t0 - lastStart > STALL_NANOS && mapSeen) {
                    long gc = gcMillis();
                    stalled(t0 - lastStart, lastWork, gc - gcBefore, Canary.pausedMs(lastStart, t0));
                    gcBefore = gc;
                } else if ((frames & 63) == 0) {
                    gcBefore = gcMillis();
                }
                lastStart = t0;
                server.frame();
                long work = System.nanoTime() - t0;
                lastWork = work;
                frames++;
                // An engine error unloads the map and leaves the server idle: end the match then
                if ((frames & 15) == 0) {
                    boolean active = server.serverActive();
                    mapSeen |= active;
                    if (!mapSeen && System.currentTimeMillis() - started > MAP_START_MS) {
                        end("the map didn't start" + (lastError.isEmpty() ? "" : ": " + lastError));
                        break;
                    }
                    if (active || !mapSeen) {
                        noMapSince = 0;
                    } else if (noMapSince == 0) {
                        noMapSince = System.currentTimeMillis();
                    } else if (System.currentTimeMillis() - noMapSince > NO_MAP_MS) {
                        end("the game stopped" + (lastError.isEmpty() ? "" : ": " + lastError));
                        break;
                    }
                }
                windowWork += work;
                windowFrames++;
                windowMax = Math.max(windowMax, work);
                if (t0 - lastSample >= 5_000_000_000L) {   // sampled every 5 s
                    frameMs = windowWork / 1e6 / Math.max(1, windowFrames);
                    frameMaxMs = windowMax / 1e6;
                    windowWork = windowMax = windowFrames = 0;
                    long alloc = threadAllocated();
                    if (alloc >= 0 && lastAlloc >= 0) {
                        allocMBps = (alloc - lastAlloc) / 1048576.0 / ((t0 - lastSample) / 1e9);
                    }
                    lastAlloc = alloc;
                    lastSample = t0;
                    memoryBytes = server.memoryBytes();
                }
                next += period;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                } else {
                    next = System.nanoTime();   // behind: don't run frames back to back to catch up
                }
            }
            if (!server.running()) {
                end("the server stopped" + (lastError.isEmpty() ? " (" + server.exitCode() + ")" : ": " + lastError));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | Error e) {   // an Error too (out of memory): never a match left frozen
            if (!ended) {   // not the interrupt of a match ended from elsewhere
                log.accept("[match " + id + "] failed: " + e);
                end("the server failed: " + e.getMessage());
            }
        } finally {
            if (!ended) {
                end("the server stopped");
            }
            if (server != null) {
                server.close();
            }
            deleteWorkDir();
        }
    }

    /**
     * Links a browser to the match. A browser ({@code key}: its id) keeps one address, so a page
     * reload takes its slot back; a page already linked for it is closed. Null when the match has
     * ended.
     */
    public synchronized Link attach(Sink sink, String key, String name) {
        if (ended) {
            return null;
        }
        Integer known = key == null ? null : addresses.get(key);
        int ip;
        if (known != null) {
            ip = known;
        } else if (nextIp.get() - 2 < maxAddresses()) {
            ip = address(nextIp.getAndIncrement());
        } else {
            ip = restedAddress();
            if (ip == 0) {
                throw new IllegalStateException("Too many players have come and gone in this match lately; try again in a minute or two.");
            }
        }
        freedAt.remove(ip);
        if (key != null) {
            addresses.put(key, ip);
        }
        Link old = links.get(ip);
        if (old != null) {
            old.open = false;
            old.sink.close("This match was opened in another tab.");
        }
        Link l = new Link(ip, sink, name);
        links.put(ip, l);
        return l;
    }

    /** The Nth address handed out (from 2): 10.0.1.2 to 10.0.1.254, then 10.0.2.2 and on. */
    static int address(int n) {
        int i = n - 2;
        return (10 << 24) + ((1 + i / 253) << 8) + 2 + i % 253;
    }

    /** Browsers a match gives an address over its life (a reload keeps its own) */
    int maxAddresses() {
        return Math.min(253 * 200, Math.max(64, options.maxPlayers * 8));
    }

    /**
     * An address no browser has used for {@link #ADDRESS_REST_MS}, taken from the browser that had
     * it (which gets a new one if it comes back); 0 if none. Under this object's lock.
     */
    private int restedAddress() {
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, Long> e : freedAt.entrySet()) {
            int ip = e.getKey();
            if (now - e.getValue() >= ADDRESS_REST_MS && !links.containsKey(ip)) {
                addresses.values().removeIf(v -> v == ip);
                return ip;
            }
        }
        return 0;
    }

    synchronized void detach(Link l) {
        l.open = false;
        if (links.remove(l.ip, l)) {
            freedAt.put(l.ip, System.currentTimeMillis());
        }
        if (links.isEmpty()) {
            idleSince = System.currentTimeMillis();
        }
    }

    /** Ends the match: the server stops, every page is told why. */
    public void end(String reason) {
        synchronized (this) {
            if (ended) {
                return;
            }
            ended = true;
            endReason = reason;
        }
        running = false;
        log.accept("[match " + id + "] ended: " + reason);
        for (Link l : links.values()) {
            l.open = false;
            l.sink.close("The match has ended (" + reason + ").");
        }
        links.clear();
        // Ended from elsewhere (the host, the admin, the idle check): the match's thread stops at
        // its next frame; interrupted too, in case the engine is stuck in one (Chicory's compiled
        // code checks for it), so a hung match can't keep its thread and memory after it's gone
        if (Thread.currentThread() != thread) {
            thread.interrupt();
        }
    }

    /** The match's thread is still running (an ended match's may be, for a moment) */
    boolean threadAlive() {
        return thread.isAlive();
    }

    /** Ends the match if nobody has been in it for {@link #IDLE_MS}. True if it has ended. */
    synchronized boolean endIfIdle(long now) {   // with attach's lock: a player joining now isn't ended with it
        if (!ended && !options.persistent && links.isEmpty() && now - idleSince > IDLE_MS) {
            end("nobody in it for " + IDLE_MS / 60_000 + " minutes");
        }
        return ended;
    }

    /** A console command for the server (the admin's). */
    public void command(String line) {
        commands.add(line);
    }

    private void deleteWorkDir() {
        try (Stream<Path> s = Files.walk(workDir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            // left for the next start's clean-up
        }
    }

    @Override
    public void close() {
        end("the gateway stopped it");
        thread.interrupt();
    }

    public String id() {
        return id;
    }

    public Options options() {
        return options;
    }

    public boolean ended() {
        return ended;
    }

    public String endReason() {
        return endReason;
    }

    /** The match's server, percent of one core (its frames' work, sampled every 5 s). */
    public double cpuPercent() {
        return frameMs * TICRATE / 10.0;
    }

    private String recentStallsJson() {
        synchronized (recentStalls) {
            return String.join(",", recentStalls);
        }
    }

    /** Stalls since the match started (more than 100 ms between two frames). */
    public long stalls() {
        return stalls.get();
    }

    /** The names of the players linked now. */
    public List<String> playerNames() {
        List<String> n = new ArrayList<>();
        for (Link l : links.values()) {
            n.add(l.name.isEmpty() ? "Player" : l.name);
        }
        return n;
    }

    public long memoryBytes() {
        return memoryBytes;
    }

    /** Browsers linked now. */
    public int players() {
        return links.size();
    }

    /** The match for the matches list and health, as a JSON object. */
    public String json() {
        List<String> ls = new ArrayList<>();
        for (Link l : links.values()) {
            ls.add(String.format(Locale.ROOT, "{\"address\":\"%s\",\"name\":%s,\"bytesUp\":%d,\"bytesDown\":%d}", l.address(), quote(l.name),
                    l.bytesUp.get(), l.bytesDown.get()));
        }
        return String.format(Locale.ROOT, "{\"id\":\"%s\",\"map\":\"%s\",\"players\":%d,\"maxPlayers\":%d,\"fragLimit\":%d,\"timeLimit\":%d,"
                        + "\"dropped\":%d,\"stalls\":%d,\"recentStalls\":[%s],\"host\":%s,\"seconds\":%d,\"frames\":%d,\"frameMs\":%.2f,\"frameMaxMs\":%.2f,\"cpuPercent\":%.0f,\"allocMBps\":%.1f,\"memoryMB\":%d,\"persistent\":%b,\"ended\":%b,\"links\":[%s]}",
                id, options.map, links.size(), options.maxPlayers, options.fragLimit, options.timeLimit, dropped.get(), stalls.get(), recentStallsJson(), quote(options.hostName),
                (System.currentTimeMillis() - started) / 1000, frames, frameMs, frameMaxMs, cpuPercent(), allocMBps, memoryBytes >> 20, options.persistent, ended,
                String.join(",", ls));
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : (s == null ? "" : s).toCharArray()) {
            if (c == '"' || c == '\\') {
                b.append('\\').append(c);
            } else if (c < 0x20) {
                b.append(String.format("\\u%04x", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
