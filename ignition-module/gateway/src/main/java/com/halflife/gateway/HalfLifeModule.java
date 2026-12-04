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

package com.halflife.gateway;

import com.halflife.server.GameServers;
import com.halflife.server.HalfLifeServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The module's state on the gateway. Route D: each player's browser runs the whole game; the
 * gateway prepares and serves the game data packs, keeps every player's saves and settings, and
 * lists who is playing (from the pages' heartbeats).
 *
 * Folder layout (user-lib/halflife/): valve/ the game data (copied in by the admin), packs/ the
 * built packs (one folder per data fingerprint), players/ each signed-in player's saves and settings
 * and games/ each anonymous game's, until it ends (see Players).
 */
public final class HalfLifeModule {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Module");

    /** Browser ids: the random id in the browser's cookie. */
    static final Pattern PLAYER_ID = Pattern.compile("^[a-f0-9]{32}$");
    /** Store keys: a signed-in player's folder or an anonymous game's, under user-lib/halflife/. */
    static final Pattern STORE_KEY = Pattern.compile("^(?:players|games)/[a-f0-9]{32}$");
    /** What a play page's store request gets instead of a key: its game ended, or its player signed out. */
    static final String ENDED = "!ended", SIGNED_OUT = "!signedout", FULL = "!full";
    /** A game just kept by a new player, asked by its page before the sign-in cookie reached it: ask again */
    static final String MOVING = "!moving";
    /** Files in one store: bytes are capped too, but empty files would cost nothing */
    static final int MAX_FILES = 300;
    /** Anonymous games running at once (each browser has at most one; ids are the browsers' own). */
    static final int MAX_ANON_GAMES = 100;
    /** Store paths: the game folder's files the page syncs (configs, saves, their screenshots). */
    static final Pattern STORE_PATH = Pattern.compile("^(?:[A-Za-z0-9_.-]{1,64}\\.cfg|save/[A-Za-z0-9_.-]{1,64}\\.(?:sav|bmp|tga|png|map))$");
    static final long MAX_FILE = 8L << 20, MAX_PLAYER = 256L << 20;   // MAX_PLAYER: the default quota
    /** A player counts as playing for this long after a heartbeat; away after; dropped after an hour. */
    static final long PLAYING_MS = 15_000, DROP_MS = 3_600_000;
    static final int MAX_PLAYERS = 500;

    final File dir, dataDir, packDir, playerDir, gameDir;
    final long started = System.currentTimeMillis();
    private final PackBuilder.Manifest manifest;
    private final Thread preparer;
    private final java.util.concurrent.ScheduledExecutorService chores;
    private volatile boolean running = true;

    /** "starting", "no data", "no game code", "waiting for data", "building packs", "ready", "error" */
    volatile String status = "starting";
    volatile String detail = "";
    volatile String fingerprint;
    volatile List<PackBuilder.Pack> packs = List.of();
    /** The optional pack of the HD models (valve_hd/), or null when the game data has none. */
    volatile PackBuilder.Pack hdPack;
    volatile PackBuilder builder;
    volatile int maps;

    /** What each player's page last reported (by browser id; key: whose saves it uses; name: "" anonymous). */
    static final class Player {
        final String id;
        volatile String name = "", map = "", status = "", key = "";
        volatile double fps;
        volatile int stalls;   // freezes of 250 ms or more this page has seen
        volatile boolean hd;   // the page plays with the HD models' pack
        volatile long dataBytes, last, since;

        Player(String id) {
            this.id = id;
            this.since = System.currentTimeMillis();
        }

        /** An anonymous game's row whose game has ended: its player can't come back to it. */
        boolean ended(java.util.function.Predicate<String> gameRunning) {
            return key.startsWith("games/") && !gameRunning.test(key.substring("games/".length()));
        }

        /** The game data this page plays with: the packs, and the HD models' when it took them. */
        long dataTotal(long packBytes, long hdBytes) {
            return packBytes + (hd ? hdBytes : 0);
        }

        /** The data the page has of that, each pack once: never more than the total. */
        long dataShown(long total) {
            return Math.max(0, Math.min(dataBytes, total));
        }
    }

    final Map<String, Player> players = new ConcurrentHashMap<>();
    /** Master and play passwords and the admin's settings (user-lib/halflife-settings.properties). */
    final AccessControl access;
    /** Browsers' reports and diagnostics, packs served (user-lib/halflife/metrics/). */
    final Metrics metrics;
    /** Multiplayer: the matches (user-lib/halflife/matches/, their work folders). */
    private final GameServers games;
    /** WebSocket tickets (mp/ticket): one use each, for a minute. */
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private static final long TICKET_MS = 60_000L;
    private static final java.security.SecureRandom TICKET_RANDOM = new java.security.SecureRandom();

    /**
     * What a play page's WebSocket may join: a match, as a browser (its id: its address in the
     * match) with its player name. The WebSocket's path has none of the browser's cookies.
     */
    private static final java.util.regex.Pattern MATCH_EVENT =
            java.util.regex.Pattern.compile("\\[match [0-9a-f]+\\] (started|ended|failed|stall): ");

    static final class Ticket {
        final String match, browser, address, name;
        /** The signed-in player's folder and sign-in name (their stats), or null and "" for an anonymous one */
        final String player, playerName;
        final long expires;

        Ticket(String match, String browser, String address, String name, Players.Info me) {
            this.match = match;
            this.browser = browser;
            this.address = address;
            this.name = name;
            this.player = me == null ? null : me.folder;
            this.playerName = me == null ? "" : me.name;
            this.expires = System.currentTimeMillis() + TICKET_MS;
        }
    }

    /*
     * Per-address limits. The per-browser ones (tickets, a host's one match) key on the browser's
     * cookie, which a script can make up by the hundred; an address it can't. Behind a NAT, or a
     * reverse proxy not listed in Trusted Proxies (Proxies), every player shares one address as the
     * gateway sees it, so these are set for a crowd: they stop one machine from taking everything,
     * not a few dozen colleagues from playing.
     */
    /** Tickets waiting for one address (a page uses its own within a second or two). */
    static final int TICKETS_PER_ADDRESS = 32;
    /** Running matches hosted from one address (the admin's own don't count): half the 4 places. */
    static final int HOSTS_PER_ADDRESS = 2;
    /** Browsers from one address in matches at once, all matches together: one full 32-player match. */
    static final int PLAYERS_PER_ADDRESS = 32;
    /** Browsers with a match's socket open, by address (address -> browser -> open sockets). */
    private final Map<String, Map<String, Integer>> linked = new java.util.HashMap<>();

    /** A browser's socket into a match opens: false when its address has too many browsers in matches. */
    synchronized boolean linkOpened(String address, String browser) {
        Map<String, Integer> browsers = linked.computeIfAbsent(address, k -> new java.util.HashMap<>());
        if (!browsers.containsKey(browser) && browsers.size() >= PLAYERS_PER_ADDRESS) {
            return false;
        }
        browsers.merge(browser, 1, Integer::sum);
        return true;
    }

    /** That socket has closed. */
    synchronized void linkClosed(String address, String browser) {
        Map<String, Integer> browsers = linked.get(address);
        if (browsers != null && browsers.computeIfPresent(browser, (k, n) -> n > 1 ? n - 1 : null) == null && browsers.isEmpty()) {
            linked.remove(address);
        }
    }
    /** Signed-in players and anonymous games (players/ and games/). */
    final Players accounts;
    /** Signed-in players' match stats (players/FOLDER/stats.properties). */
    final Stats stats;
    /** The matches' events from their logs: stats, and the game event tags (GatewayHook adds those). */
    final MatchEvents events;
    /** The game libraries, installed apart from the module (gamecode/). */
    final GameCode gameCode;

    HalfLifeModule(File dir) throws Exception {
        this.dir = dir;
        this.dataDir = dir;
        this.packDir = new File(dir, "packs");
        this.playerDir = new File(dir, "players");
        this.gameDir = new File(dir, "games");
        Files.createDirectories(dir.toPath());
        Files.createDirectories(packDir.toPath());
        Files.createDirectories(playerDir.toPath());
        manifest = PackBuilder.Manifest.load();
        gameCode = new GameCode(dataDir.toPath());
        metrics = new Metrics(new File(dir, "metrics"));
        access = new AccessControl(new File(dir.getAbsoluteFile().getParentFile(), "halflife-settings.properties"));
        games = new GameServers(() -> serverModules(gameCode), dataDir.toPath(), new File(dir, "matches").toPath(),
                HalfLifeModule::gameLog);
        accounts = new Players(playerDir.toPath(), gameDir.toPath(), access);
        stats = new Stats(playerDir.toPath(), this::storeChanged);
        events = new MatchEvents(stats, games::list);
        // Anonymous games end with the module; folders in players/ that aren't a signed-in
        // player's (from before sign-ins) can't be signed into: moved aside, not deleted
        accounts.endIdleGames(-1);
        int moved = accounts.moveUnsignedFolders(new File(dir, "players-unsigned").toPath());
        if (moved > 0) {
            logger.warn("Half-Life: moved {} folders that aren't a signed-in player's from players/ to players-unsigned/ "
                    + "(from before sign-ins; nobody can sign into them: delete them when you like)", moved);
        }
        removeStaleParts();
        preparer = new Thread(this::prepareLoop, "HalfLife-packs");
        preparer.setDaemon(true);
        preparer.start();
        chores = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HalfLife-players");
            t.setDaemon(true);
            return t;
        });
        chores.scheduleWithFixedDelay(this::minutely, 1, 1, java.util.concurrent.TimeUnit.MINUTES);
        chores.scheduleWithFixedDelay(this::hourly, 2, 60, java.util.concurrent.TimeUnit.MINUTES);
    }

    void shutdown() {
        running = false;
        preparer.interrupt();
        boolean matches = !games.list().isEmpty();
        games.close();   // each player is told why (the WebSocket closes with a reason)
        events.close();   // the players' stats so far written
        stats.close();
        GameTags tags = events.tags();
        if (tags != null) {
            tags.close();
        }
        if (matches) {
            try {
                Thread.sleep(300);   // those close frames go out before the servlet is removed
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        chores.shutdownNow();
    }

    /**
     * The matches' log: their events (the server compiled, a match started, ended or failed) at
     * info, the engines' own consoles at debug.
     */
    private static void gameLog(String line) {
        MatchEvents.accept(line);   // stats and the game event tags
        Extension x = GatewayHook.extension();
        if (x != null) {   // a build with an extension (the demo build's player panel)
            x.consoleLine(line);
        }
        // The gateway's own events only, at the start of the line: a player's chat reaches the
        // console too, and could otherwise read as one
        if (line.startsWith("game server") || MATCH_EVENT.matcher(line).lookingAt()) {
            logger.info("Half-Life: {}", line);
        } else {
            logger.debug("Half-Life: {}", line);
        }
    }

    GameServers games() {
        return games;
    }

    /** A license text's file name in the game code's licenses/ folder. */
    static final Pattern GAME_CODE_LICENSE = Pattern.compile("^[a-z0-9][a-z0-9-]{0,40}\\.txt$");

    /**
     * The installed game code's license texts (gamecode/licenses/), by file name, for the licenses
     * page: only while the installed game code matches this build, so the page never lists texts
     * for game code the module doesn't use.
     */
    List<String> gameCodeLicenses() {
        List<String> out = new ArrayList<>();
        if (gameCode.problem() != null) {
            return out;
        }
        try (Stream<Path> s = Files.list(dataDir.toPath().resolve(GameCode.FOLDER).resolve("licenses"))) {
            s.filter(p -> GAME_CODE_LICENSE.matcher(p.getFileName().toString()).matches() && Files.isRegularFile(p))
                    .map(p -> p.getFileName().toString()).sorted().forEach(out::add);
        } catch (IOException e) {
            // no licenses/ folder: nothing to list
        }
        return out;
    }

    /** One of {@link #gameCodeLicenses()}' texts, or null. */
    byte[] gameCodeLicense(String name) {
        if (!GAME_CODE_LICENSE.matcher(name).matches() || !gameCodeLicenses().contains(name)) {
            return null;
        }
        Path p = dataDir.toPath().resolve(GameCode.FOLDER).resolve("licenses").resolve(name);
        try {
            return Files.size(p) <= 1 << 20 ? Files.readAllBytes(p) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** The game server's WebAssembly modules: the engine's from the jar (server/), the game code's from its folder. */
    static Map<String, byte[]> serverModules(GameCode gameCode) {
        Map<String, byte[]> m = new java.util.HashMap<>();
        for (String name : HalfLifeServer.MODULES) {
            if (gameCode.has(name)) {
                byte[] b = gameCode.file(name);
                if (b == null) {
                    throw new IllegalStateException(String.valueOf(gameCode.problem()));
                }
                m.put(name, b);
                continue;
            }
            try (java.io.InputStream in = HalfLifeModule.class.getResourceAsStream("/server/" + name)) {
                if (in == null) {
                    throw new IllegalStateException("the module's jar has no server/" + name);
                }
                m.put(name, in.readAllBytes());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return m;
    }

    /** A ticket for a play page's WebSocket into a match (me: the signed-in player, or null). */
    String newTicket(String match, String browser, String address, String name, Players.Info me) {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(t -> t.expires < now);
        // At most 10 waiting for one browser, 32 for one address, 1000 in all: one page (or one
        // script making up browser ids) asking in a loop can't keep everyone else out
        if (tickets.size() > 1000 || tickets.values().stream().filter(t -> t.browser.equals(browser)).count() >= 10
                || tickets.values().stream().filter(t -> t.address.equals(address)).count() >= TICKETS_PER_ADDRESS) {
            throw new IllegalStateException("too many tickets");
        }
        byte[] b = new byte[16];
        TICKET_RANDOM.nextBytes(b);
        String id = PackBuilder.hex(b);
        tickets.put(id, new Ticket(match, browser, address, name, me));
        return id;
    }

    /** The ticket, once (null if unknown or expired). */
    Ticket useTicket(String id) {
        Ticket t = id == null ? null : tickets.remove(id);
        return t == null || t.expires < System.currentTimeMillis() ? null : t;
    }

    /** Anonymous games whose page has gone quiet end; old bindings go. */
    private void minutely() {
        // Throwable: an exception out of a scheduled task would stop it for good
        try {
            if (accounts.endIdleGames(Players.ANON_IDLE_MS) > 0) {
                storeChanged();
            }
            dropEndedGames();
            long now = System.currentTimeMillis();
            bindings.values().removeIf(b -> now - b.last > DROP_MS);
            players.values().removeIf(x -> x.last != 0 && now - x.last > DROP_MS);
            access.pruneAttempts();
        } catch (Throwable e) {
            logger.warn("Half-Life: player chores failed: {}", e.toString());
        }
    }

    /** Signed-in players who haven't played for the admin's days lose their saves. */
    private void hourly() {
        try {
            accounts.sweep(access.getSettings().savesKeptDays);
            storeChanged();
        } catch (Throwable e) {
            logger.warn("Half-Life: the saves sweep failed: {}", e.toString());
        }
    }

    /** Files went outside storePut and storeDelete (a game ended, saves swept): counted again. */
    void storeChanged() {
        storeDirty = true;   // no lock: it may be called anywhere; the next total counts again
    }

    /**
     * Folder of the packs being served, or null while none are ready. Packs of earlier data stay
     * served while new ones are built, and for {@link #PREVIOUS_MS} after (games already open).
     */
    File currentPacks() {
        String fp = fingerprint;
        return fp == null ? null : new File(packDir, fp);
    }

    /** The previous data's packs, still served to games that started on them, or null. */
    File previousPacks() {
        String fp = previous;
        return fp == null || System.currentTimeMillis() - switched > PREVIOUS_MS ? null : new File(packDir, fp);
    }

    static final long PREVIOUS_MS = 30 * 60_000;
    private volatile String previous;
    private volatile long switched;

    // ---------------------------------------------------------------- game data packs

    /**
     * Builds the packs when the data is there and has stopped changing, then keeps checking: data
     * copied in later, or changed, gets new packs without a restart.
     */
    private void prepareLoop() {
        String lastSeen = null;
        int failures = 0;   // builds failed in a row: each waits twice as long, to 8 minutes
        while (running) {
            try {
                PackBuilder b = new PackBuilder(dataDir, packDir, manifest);
                Map<String, File> files = b.index();
                if (!files.containsKey("valve/liblist.gam")) {
                    if (!"no data".equals(status)) {
                        logger.info("Half-Life: no game data in {} (copy your Half-Life valve folder there)", new File(dataDir, "valve"));
                    }
                    status = "no data";
                    detail = "Copy your Half-Life valve folder to user-lib/halflife/valve on the gateway";
                } else {
                    String fp = b.fingerprint(files);
                    boolean built = fp.equals(fingerprint) && ("ready".equals(status) || "no game code".equals(status));
                    if (!built) {
                        // Wait until a copy in progress has finished: the same fingerprint twice
                        if (!fp.equals(lastSeen)) {
                            status = "waiting for data";
                            detail = files.size() + " files so far";
                            lastSeen = fp;
                            sleep(5_000);
                            continue;
                        }
                        prepare(b, files, fp);
                    } else {
                        if (previous != null && previousPacks() == null) {
                            removeOldPacks();
                            previous = null;
                        }
                        gameCodeCheck();   // installed, replaced or removed since
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception | Error e) {   // an Error too (out of memory): the loop goes on
                status = "error";
                detail = String.valueOf(e.getMessage());
                logger.error("Half-Life: preparing the game data failed: {}", e.getMessage(), e);
            }
            failures = "error".equals(status) ? failures + 1 : 0;
            try {
                // A file that can't be read fails every build: not a full rebuild every minute
                sleep("ready".equals(status) ? 30_000 : "error".equals(status) ? 60_000L << Math.min(3, failures - 1) : 10_000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void prepare(PackBuilder b, Map<String, File> files, String fp) throws Exception {
        File out = new File(packDir, fp);
        File index = new File(out, "index.json");
        maps = (int) files.keySet().stream().filter(f -> f.startsWith("valve/maps/") && f.endsWith(".bsp")).count();
        long t0 = System.currentTimeMillis();
        List<PackBuilder.Pack> built;
        if (index.isFile()) {
            built = readPacks(out);
            logger.info("Half-Life: game data unchanged ({} files, {} maps); using the packs in {}", files.size(), maps, out);
        } else {
            status = "building packs";
            detail = files.size() + " files";
            builder = b;
            try {
                built = b.build(files, fp, Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
            } finally {
                builder = null;
            }
            long size = built.stream().mapToLong(p -> p.size).sum();
            logger.info("Half-Life: built {} packs ({} MB) from {} files, {} maps in {} s", built.size(), size >> 20,
                    files.size(), maps, (System.currentTimeMillis() - t0) / 1000);
        }
        if (fingerprint != null && !fp.equals(fingerprint)) {
            previous = fingerprint;
            switched = System.currentTimeMillis();
        }
        PackBuilder.Pack hd = built.stream().filter(p -> p.name.equals(PackBuilder.HD)).findFirst().orElse(null);
        List<PackBuilder.Pack> main = new ArrayList<>(built);
        main.remove(hd);
        packs = List.copyOf(main);
        hdPack = hd;
        fingerprint = fp;
        status = "no game code";   // until the check below finds it
        removeOldPacks();
        gameCodeCheck();
    }

    /**
     * Ready once the packs are built and the game code (installed apart from the module) matches
     * this build; "no game code" with what's wrong otherwise.
     */
    private void gameCodeCheck() {
        String problem = gameCode.check();
        if (problem != null) {
            if (!"no game code".equals(status) || !problem.equals(detail)) {
                logger.info("Half-Life: {}", problem);
            }
            status = "no game code";
            detail = problem;
        } else if (!"ready".equals(status)) {
            status = "ready";
            detail = "";
        }
    }

    private List<PackBuilder.Pack> readPacks(File out) throws IOException {
        List<PackBuilder.Pack> list = new ArrayList<>();
        String json = Files.readString(new File(out, "index.json").toPath());
        var m = Pattern.compile("\\{\"name\":\"([^\"]+)\",\"files\":(\\d+),\"raw\":(\\d+),\"size\":(\\d+)\\}").matcher(json);
        while (m.find()) {
            list.add(new PackBuilder.Pack(m.group(1), Integer.parseInt(m.group(2)), Long.parseLong(m.group(3)), Long.parseLong(m.group(4))));
        }
        return list;
    }

    /** Packs of earlier data: removed once the new ones are ready and the previous set's time is up. */
    private void removeOldPacks() {
        File prev = previousPacks();
        File[] old = packDir.listFiles(f -> f.isDirectory() && !f.getName().equals(fingerprint)
                && (prev == null || !f.getName().equals(prev.getName())));
        if (old == null) {
            return;
        }
        for (File d : old) {
            try (Stream<Path> walk = Files.walk(d.toPath())) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                logger.info("Half-Life: removed old packs {}", d.getName());
            } catch (IOException e) {
                logger.warn("Half-Life: couldn't remove old packs {}: {}", d, e.getMessage());
            }
        }
    }

    long packBytes() {
        return packs.stream().mapToLong(p -> p.size).sum();
    }

    private static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    // ---------------------------------------------------------------- saves and settings

    /** A store's folder (created on first write): a store key, players/FOLDER or games/GAME. */
    File playerFolder(String key) {
        if (key == null || !STORE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("not a store key");
        }
        return new File(dir, key);
    }

    static String keyOf(Players.Info me) {
        return "players/" + me.folder;
    }

    static String gameKey(String game) {
        return "games/" + game;
    }

    /** A play page's game and the store it was bound to at its first request. */
    private static final class Binding {
        final String key;
        volatile long last = System.currentTimeMillis();
        /** A game a new player kept: the browser that signed in, and when */
        final String keptBy;
        final long keptAt;

        Binding(String key) {
            this(key, null);
        }

        Binding(String key, String keptBy) {
            this.key = key;
            this.keptBy = keptBy;
            this.keptAt = System.currentTimeMillis();
        }
    }

    /** How long after a keep its page's requests may still come without the new sign-in cookie */
    static final long KEEP_GRACE_MS = 60_000;

    /** By game id (the play page's game=): kept while the page is used, an hour after. */
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();
    private static final int MAX_BINDINGS = 5000;

    /**
     * Whose store a request uses. Without a game (the start page): the signed-in player's, else
     * none (null). A play page's game is bound to a store: the signed-in player's when the page
     * was opened signed in ({@code signedGame}), else an anonymous game of its own for this browser
     * (games/GAME), which only the page's first request may create ({@code start}: a new game ends
     * the browser's others). It stays there, so signing in or out on the start page doesn't move a
     * running game's saves: a game bound to a player gets {@link #SIGNED_OUT} once that browser
     * isn't signed in as them, and an anonymous game that has ended gets {@link #ENDED}. A binding
     * lost (a restart, an hour without requests) is made again the same way, never as someone
     * else's. Null when the request may not use it (another browser's game), {@link #FULL} when no
     * more anonymous games can start.
     */
    String storeFor(String game, String browser, Players.Info me, boolean start, boolean signedGame) throws IOException {
        if (game == null || game.isEmpty()) {
            return me != null ? keyOf(me) : null;
        }
        if (!Players.isGameId(game) || browser == null) {
            return null;
        }
        Binding b = bindings.get(game);
        if (b != null) {
            b.last = System.currentTimeMillis();
            if (b.key.startsWith("players/")) {
                if (me != null && b.key.equals(keyOf(me))) {
                    return b.key;
                }
                // The page of a game its player just kept, asking before the sign-in's cookie
                // reached it: not signed out; it asks again in a moment, with the cookie
                return me == null && browser.equals(b.keptBy) && System.currentTimeMillis() - b.keptAt < KEEP_GRACE_MS
                        ? MOVING : SIGNED_OUT;
            }
            return accounts.game(game, browser, false) != null ? b.key : accounts.gameExists(game) ? null : ENDED;
        }
        String key;
        if (signedGame) {
            if (me == null) {
                return SIGNED_OUT;
            }
            key = keyOf(me);
        } else {
            if (start && !accounts.gameExists(game) && accounts.gameCount() >= MAX_ANON_GAMES) {
                return FULL;
            }
            if (accounts.game(game, browser, start) == null) {
                return start || accounts.gameExists(game) ? null : ENDED;
            }
            if (start) {
                storeChanged();   // a new game ended the browser's others: their files are gone
            }
            key = gameKey(game);
        }
        if (bindings.size() >= MAX_BINDINGS) {   // pages that invent games: the oldest go
            bindings.entrySet().stream().min(Comparator.comparingLong(e -> e.getValue().last))
                    .ifPresent(e -> bindings.remove(e.getKey()));
        }
        Binding was = bindings.putIfAbsent(game, new Binding(key));
        return was == null ? key : storeFor(game, browser, me, false, signedGame);   // bound meanwhile: as that
    }

    /**
     * A new player keeps this browser's running anonymous game: its saves are copied to the
     * player's folder and the game goes on there. Returns the number of saves copied.
     */
    int keepAnonymousGame(String browser, Players.Info me) throws IOException {
        Path game = accounts.gameOf(browser);
        if (game == null) {
            return 0;
        }
        String id = game.getFileName().toString();
        int n;
        synchronized (storeLock) {
            n = Players.copySaves(game, me.dir);
            bindings.put(id, new Binding(keyOf(me), browser));
            accounts.endGame(id, browser);
            storeTotal = -1;
        }
        logger.info("Half-Life: new player {} keeps their anonymous game's {} saves", me.name, n);
        return n;
    }

    /** All the players' and anonymous games' storage is used up. */
    boolean storeFull() throws IOException {
        synchronized (storeLock) {
            return storeTotal() >= ((long) access.getSettings().totalMb << 20);
        }
    }

    /** The player's stored files: path relative to the game folder -> file. */
    Map<String, File> storeList(String id) throws IOException {
        Map<String, File> out = new java.util.TreeMap<>();
        File root = playerFolder(id);
        if (!root.isDirectory()) {
            return out;
        }
        try (Stream<Path> walk = Files.walk(root.toPath())) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                String rel = root.toPath().relativize(p).toString().replace('\\', '/');
                if (STORE_PATH.matcher(rel).matches()) {
                    out.put(rel, p.toFile());
                }
            });
        } catch (java.io.UncheckedIOException e) {
            // a game ending meanwhile: what was listed
        }
        return out;
    }

    long storeBytes(String id) throws IOException {
        return storeList(id).values().stream().mapToLong(File::length).sum();
    }

    /** The largest file of each kind the store takes: a save's map note is a map name. */
    static long maxSize(String path) {
        if (path.endsWith(".map")) {
            return 64;
        }
        if (path.endsWith(".cfg")) {
            return 1L << 20;
        }
        return path.endsWith(".sav") ? MAX_FILE : 4L << 20;   // saves; their pictures
    }

    // Writes and deletes are serialized: the quotas are checked against what's on disk
    private final Object storeLock = new Object();
    // Bytes under players/ and games/, and under games/ alone (anonymous games get half the
    // storage): kept current by writes and deletes; counted again after storeChanged()
    private long storeTotal = -1, gamesTotal = -1;
    private volatile boolean storeDirty;

    private long storeTotal() throws IOException {
        if (storeDirty) {
            storeDirty = false;
            storeTotal = -1;
        }
        if (storeTotal < 0) {
            gamesTotal = folderBytes(gameDir);
            storeTotal = folderBytes(playerDir) + gamesTotal;
        }
        return storeTotal;
    }

    private long gamesTotal() throws IOException {
        storeTotal();
        return gamesTotal;
    }

    /** The bytes of the files in a folder: a file or folder deleted meanwhile counts as nothing, not the whole folder */
    private static long folderBytes(File d) throws IOException {
        if (!d.isDirectory()) {
            return 0;
        }
        long[] n = {0};
        Files.walkFileTree(d.toPath(), new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) {
                if (a.isRegularFile()) {
                    n[0] += a.size();
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException e) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        return n[0];
    }

    /** For Admin Settings: signed-in players, and the MB the players and games use. */
    long[] storeUse() throws IOException {
        long n = 0;
        File[] ds = playerDir.listFiles(f -> new File(f, Players.INFO).isFile());
        n = ds == null ? 0 : ds.length;
        synchronized (storeLock) {
            return new long[] {n, storeTotal() >> 20};
        }
    }

    /**
     * Writes a stored file (atomically). Returns null, or why not: "player" (over the player's
     * quota), "gateway" (over the storage for all players; anonymous games together get half of it)
     * or "ended" (an anonymous game that ended, or went on as a new player's, since its key was
     * looked up).
     */
    String storePut(String id, String path, byte[] data) throws IOException {
        synchronized (storeLock) {
            boolean anon = id.startsWith("games/");
            if (anon && !accounts.gameExists(id.substring("games/".length()))) {
                return "ended";   // not made again by the write: its folder would stay behind
            }
            File target = new File(playerFolder(id), path);
            boolean exists = target.isFile();
            long old = exists ? target.length() : 0;
            AccessControl.Settings st = access.getSettings();
            Map<String, File> mine = storeList(id);
            if (!exists && mine.size() >= MAX_FILES) {
                return "player";
            }
            if (mine.values().stream().mapToLong(File::length).sum() - old + data.length > ((long) st.storeMb << 20)) {
                return "player";
            }
            if (storeTotal() - old + data.length > ((long) st.totalMb << 20)) {
                return "gateway";
            }
            if (anon && gamesTotal() - old + data.length > ((long) st.totalMb << 19)) {
                return "gateway";
            }
            Files.createDirectories(target.getParentFile().toPath());
            Path tmp = Files.createTempFile(target.getParentFile().toPath(), target.getName() + ".", ".part");
            try {
                Files.write(tmp, data);
                Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
            storeTotal += data.length - old;
            if (anon) {
                gamesTotal += data.length - old;
            }
            return null;
        }
    }

    void storeDelete(String id, String path) throws IOException {
        synchronized (storeLock) {
            File f = new File(playerFolder(id), path);
            long old = f.isFile() ? f.length() : 0;
            if (Files.deleteIfExists(f.toPath()) && storeTotal >= 0) {
                storeTotal -= old;
                if (id.startsWith("games/")) {
                    gamesTotal -= old;
                }
            }
        }
    }

    /** Removes temporary files a failed write left behind (at start). */
    private void removeStaleParts() {
        try (Stream<Path> walk = Files.walk(playerDir.toPath())) {
            walk.filter(f -> f.getFileName().toString().endsWith(".part") || f.getFileName().toString().endsWith(".tmp"))
                    .forEach(f -> f.toFile().delete());
        } catch (IOException | java.io.UncheckedIOException e) {
            logger.warn("Half-Life: couldn't clean up {}: {}", playerDir, e.getMessage());
        }
    }

    // A stored file's hash (the page compares them), cached by path, size and time
    private final Map<String, String> hashes = new ConcurrentHashMap<>();

    String storeHash(File f) throws IOException {
        String key = f.getPath() + "|" + f.length() + "|" + f.lastModified();
        String h = hashes.get(key);
        if (h == null) {
            if (hashes.size() > 20_000) {
                hashes.clear();
            }
            h = HalfLifeServlet.fnv(Files.readAllBytes(f.toPath()));
            hashes.put(key, h);
        }
        return h;
    }

    /** The player's saves: name -> {map, time}, newest first. */
    List<String[]> saves(String id) throws IOException {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, File> e : storeList(id).entrySet()) {
            String p = e.getKey();
            if (p.startsWith("save/") && p.endsWith(".sav")) {
                String name = p.substring(5, p.length() - 4);
                out.add(new String[] {name, mapNote(new File(playerFolder(id), "save/" + name + ".map")),
                        String.valueOf(e.getValue().lastModified())});
            }
        }
        out.sort((a, b) -> Long.compare(Long.parseLong(b[2]), Long.parseLong(a[2])));
        return out;
    }

    /** A save's map note (written by the play page): a map name, or "" when missing or odd. */
    private static String mapNote(File f) {
        if (!f.isFile()) {
            return "";
        }
        try (var in = Files.newInputStream(f.toPath())) {
            String s = new String(in.readNBytes(64), java.nio.charset.StandardCharsets.ISO_8859_1).trim().toLowerCase(java.util.Locale.ROOT);
            return s.matches("[a-z0-9_]{1,32}") ? s : "";
        } catch (IOException e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- players

    /**
     * A page's heartbeat (key: its store; name: the signed-in player's, "" anonymous). Returns true
     * when another browser is playing with the same saves (the same player) right now: their saves
     * may overwrite each other.
     */
    boolean heartbeat(String id, String key, String name, String map, String state, double fps, long dataBytes, int stalls, boolean hd) {
        if (players.size() >= MAX_PLAYERS && !players.containsKey(id)) {   // pages that invent ids: the oldest go
            players.values().stream().min(Comparator.comparingLong(x -> x.last)).ifPresent(x -> players.remove(x.id));
        }
        Player p = players.computeIfAbsent(id, Player::new);
        if (!key.equals(p.key)) {   // another game in this browser: its time starts now
            p.since = System.currentTimeMillis();
        }
        p.key = key;
        p.hd = hd;
        p.name = name;
        p.map = map;
        p.status = state;
        p.fps = fps;
        p.dataBytes = dataBytes;
        p.stalls = stalls;
        p.last = System.currentTimeMillis();
        long now = p.last;
        players.values().removeIf(x -> now - x.last > DROP_MS);
        return players.values().stream().anyMatch(o -> o != p && key.equals(o.key) && now - o.last < PLAYING_MS);
    }

    /**
     * The rows of anonymous games that have ended (End Game, a quit, the idle end, a new game)
     * leave the list: their saves went with them, so the player can't come back.
     */
    void dropEndedGames() {
        players.values().removeIf(p -> p.ended(accounts::gameExists));
    }
}
