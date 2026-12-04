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

import com.halflife.server.GameServer;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything under /system/halflife: the start page, the play page and the browser client, the
 * game data packs, each player's stored saves and settings, the players' heartbeats, Controls Help,
 * the licenses and the module's health.
 *
 * Browsers are told apart by a random id in an HttpOnly, SameSite=Lax cookie. A player is anonymous
 * or signed in (player/signin with a name and password: the hlsignin cookie; player/signout). The
 * play page's store (store/, with its game=) is bound at its first request: the signed-in
 * player's folder, else an anonymous game's own, which ends on a quit (game/end), a new game in that
 * browser, or ten minutes without a heartbeat. The start page's store (no game=) is the signed-in
 * player's only (the Saves card). Writes are accepted from the gateway's own pages only (Origin).
 *
 * Access: admin/state, admin/ACTION (setup with the setup code from the gateway
 * log, login, logout, password, settings, generate) and auth (the play password, for a play pass
 * cookie). With the play password on, the play page, the packs, the store and the heartbeat need a
 * play pass or the logged-in admin; the client files hold no game data and stay open.
 */
public class HalfLifeServlet extends HttpServlet {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Servlet");

    static final String BASE = "/system/halflife";
    private static final String COOKIE = "hlplayer";
    /** A sign-in lasts a year in its browser (or until Sign Out). */
    private static final long SIGN_IN_SECONDS = 365L * 24 * 60 * 60;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern CLIENT_FILE = Pattern.compile("^[a-z0-9_]+\\.(?:html|js|wasm|json)$");
    private static final Pattern STATIC_NAME = Pattern.compile("^[a-z0-9-]+\\.(?:png|js)$");
    private static final Pattern LICENSE_NAME = Pattern.compile("^[A-Za-z0-9._-]+$");
    private static final Pattern PACK = Pattern.compile("^packs/([0-9a-f]{16})/([a-z0-9_]+\\.pk3|index\\.json|files\\.json)$");
    private static final Pattern NUM = Pattern.compile("\"%s\":(-?[0-9.]+)");

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        HalfLifeModule m = GatewayHook.getModule();
        if (path.startsWith("client/")) {
            client(path.substring("client/".length()), req, resp);
            return;
        }
        if (path.startsWith("static/")) {
            serveStatic(path.substring("static/".length()), resp);
            return;
        }
        if (path.startsWith("licenses/gamecode/")) {   // the installed game code's own texts
            byte[] text = m == null ? null : m.gameCodeLicense(path.substring("licenses/gamecode/".length()));
            if (text == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType("text/plain; charset=UTF-8");
            resp.setHeader("Cache-Control", "no-cache");
            try (OutputStream out = resp.getOutputStream()) {
                out.write(text);
            }
            return;
        }
        if (path.startsWith("licenses/")) {
            serveLicense(path.substring("licenses/".length()), resp);
            return;
        }
        if (path.equals("admin/state")) {
            adminState(m, req, resp);
            return;
        }
        // The game data and the player's files need the play password when it's on
        if ((path.startsWith("packs/") || path.equals("store") || path.startsWith("store/") || path.startsWith("thumb/"))
                && m != null && !playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        if (path.startsWith("packs/")) {
            pack(m, path, req, resp);
            return;
        }
        if (path.startsWith("thumb/")) {
            thumb(m, path.substring("thumb/".length()), req, resp);
            return;
        }
        if (path.equals("store") || path.startsWith("store/")) {
            storeGet(m, path.equals("store") ? "" : path.substring("store/".length()), req, resp);
            return;
        }
        if (StatsRoutes.handles(path)) {   // signed-in players' stats and the leaderboard
            StatsRoutes.get(m, path, req, resp);
            return;
        }
        if (path.startsWith("demo/") && GatewayHook.extension() != null) {   // the demo build's routes
            GatewayHook.extension().handle(path.substring(5), false, existingPlayer(req), m != null && isAdmin(m, req), req, resp);
            return;
        }
        switch (path) {
            case "": {
                String id = playerId(req, resp);
                html(resp, Pages.start(m, id, m == null ? null : signedIn(m, req), m != null && isAdmin(m, req)));
                return;
            }
            case "play":
                playerId(req, resp);
                if (m != null && !playAllowed(m, req)) {   // the start page asks for the play password
                    resp.sendRedirect(BASE + "/?play=1");
                    return;
                }
                if (GatewayHook.extension() != null) {   // a build with an extension (the demo build): its script too
                    byte[] page = resource("/client/play.html");
                    if (page != null) {
                        html(resp, new String(page, StandardCharsets.UTF_8)
                                .replace("</body>", GatewayHook.extension().playPageExtra() + "</body>"));
                        return;
                    }
                }
                client("play.html", req, resp);
                return;
            case "join": {   // a match's shared link: the start page, which asks the name and joins
                String match = query(req, "match");
                resp.sendRedirect(BASE + "/" + (match != null && match.matches("[0-9a-f]{1,32}") ? "?match=" + match : ""));
                return;
            }
            case "controls":
                html(resp, Pages.controls(m));
                return;
            case "binds.cfg": {   // the play page's default keys on top of default.cfg (Pages.defaultBinds)
                StringBuilder cfg = new StringBuilder("// Ignition Half-Life: the release's default keys (gfx/shell/kb_def.lst) and the browser's\n");
                Map<String, String> binds = new java.util.LinkedHashMap<>(Pages.kbDefaults(m));
                for (String[] b : Pages.BROWSER_BINDS) {
                    binds.put(b[0], b[1]);
                }
                for (Map.Entry<String, String> b : binds.entrySet()) {
                    if (b.getKey().matches("[\\w'/\\\\\\[\\],.;=`-]+") && !b.getValue().contains("\"")) {
                        cfg.append("bind \"").append(b.getKey()).append("\" \"").append(b.getValue()).append("\"\n");
                    }
                }
                resp.setContentType("text/plain; charset=ISO-8859-1");
                resp.setHeader("Cache-Control", "no-cache");
                try (OutputStream out = resp.getOutputStream()) {
                    out.write(cfg.toString().getBytes(StandardCharsets.ISO_8859_1));
                }
                return;
            }
            case "licenses":
                html(resp, Pages.licenses(m));
                return;
            case "health":
                json(resp, 200, m == null ? "{\"status\":\"not running\"}" : health(m, isAdmin(m, req)));
                return;
            case "mp/matches":   // multiplayer: the game server's state and the running matches
                if (m == null) {
                    resp.sendError(503);
                    return;
                }
                matches(m, req, resp);
                return;
            default:
                resp.sendError(404);
        }
    }

    // ---------------------------------------------------------------- multiplayer

    private static final Pattern MAP_NAME = Pattern.compile("[a-z0-9_]{1,32}");

    private static void matches(HalfLifeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String me = existingPlayer(req);
        // The gateway JVM's garbage collections so far (every collector: count, total time), for
        // load tests to see what the matches' garbage costs
        long gcCount = 0, gcMs = 0;
        for (java.lang.management.GarbageCollectorMXBean gc : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += Math.max(0, gc.getCollectionCount());
            gcMs += Math.max(0, gc.getCollectionTime());
        }
        StringBuilder sb = new StringBuilder("{\"server\":").append(Json.string(m.games().status()))
                .append(",\"gcCount\":").append(gcCount).append(",\"gcMs\":").append(gcMs)
                .append(",\"maxMatches\":").append(m.games().maxMatches()).append(",\"matches\":[");
        boolean first = true;
        for (GameServer g : m.games().list()) {
            String j = g.json();
            // "mine": this browser started it (it may end it)
            sb.append(first ? "" : ",").append(j, 0, j.length() - 1)
                    .append(",\"mine\":").append(me != null && me.equals(g.options().host)).append('}');
            first = false;
        }
        json(resp, 200, sb.append("]}").toString());
    }

    /** POST mp/create, mp/end, mp/ticket (form fields). True if it was one of them. */
    private static boolean matchPost(HalfLifeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!path.startsWith("mp/")) {
            return false;
        }
        String browser = existingPlayer(req);
        if (browser == null) {
            error(resp, 400, "Open the start page first.");
            return true;
        }
        switch (path) {
            case "mp/create": {
                GameServer.Options o = new GameServer.Options();
                String map = req.getParameter("map");
                // A deathmatch map the card offers (not the campaign's, whose scripts expect one player)
                if (map == null || !MAP_NAME.matcher(map).matches() || !Pages.deathmatchMaps(m).contains(map)) {
                    error(resp, 400, "No such deathmatch map.");
                    return true;
                }
                // One running match per browser (its host), and two per address (browser ids can be
                // made up), so nobody holds every slot; the admin may run more
                boolean admin = isAdmin(m, req);
                String address = address(m, req);
                if (!admin && m.games().list().stream().anyMatch(g -> browser.equals(g.options().host))) {
                    error(resp, 409, "You already host a match: end it (under Matches) to start another.");
                    return true;
                }
                if (!admin && m.games().list().stream().filter(g -> address.equals(g.options().hostAddress)).count()
                        >= HalfLifeModule.HOSTS_PER_ADDRESS) {
                    error(resp, 409, "Your network already hosts " + HalfLifeModule.HOSTS_PER_ADDRESS
                            + " matches on this gateway: join one, or end one (under Matches) to start another.");
                    return true;
                }
                o.hostAddress = admin ? "" : address;   // the admin's matches don't count against the address
                o.map = map;
                o.maxPlayers = intParam(req, "maxPlayers", 8, 2, 32);
                o.fragLimit = intParam(req, "fragLimit", 20, 0, 999);
                o.timeLimit = intParam(req, "timeLimit", 15, 0, 999);
                o.host = browser;
                o.hostName = matchName(req);
                o.persistent = "1".equals(req.getParameter("persistent")) && admin;   // the admin's choice
                try {
                    GameServer g = m.games().create(o);
                    json(resp, 200, "{\"id\":" + Json.string(g.id()) + "}");
                } catch (IllegalStateException e) {
                    error(resp, 409, e.getMessage());
                }
                return true;
            }
            case "mp/end": {
                GameServer g = m.games().find(req.getParameter("id"));
                if (g == null) {
                    error(resp, 404, "No such match.");
                } else if (!browser.equals(g.options().host) && !isAdmin(m, req)) {
                    error(resp, 403, "Only the browser that started the match, or the admin, may end it.");
                } else {
                    g.end("ended by " + (browser.equals(g.options().host) ? "its host" : "the admin"));
                    ok(resp, null);
                }
                return true;
            }
            case "mp/ticket": {
                GameServer g = m.games().find(req.getParameter("id"));
                if (g == null || g.ended()) {
                    error(resp, 404, "This match has ended.");
                    return true;
                }
                String name = matchName(req);
                if (name.isEmpty()) {
                    error(resp, 400, "Choose a name for the match first.");
                    return true;
                }
                try {
                    json(resp, 200, "{\"ticket\":" + Json.string(m.newTicket(g.id(), browser, address(m, req), name, signedIn(m, req)))
                            + ",\"name\":" + Json.string(name) + ",\"map\":" + Json.string(g.options().map) + "}");
                } catch (IllegalStateException e) {
                    error(resp, 429, "Too many joins at once; try again.");
                }
                return true;
            }
            default:
                resp.sendError(404);
                return true;
        }
    }

    private static int intParam(HttpServletRequest req, String name, int def, int min, int max) {
        try {
            String v = req.getParameter(name);
            return v == null ? def : Math.max(min, Math.min(max, Integer.parseInt(v.trim())));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        HalfLifeModule m = GatewayHook.getModule();
        if (m == null) {
            resp.sendError(503);
            return;
        }
        if (!isSameOrigin(m, req)) {
            resp.sendError(403);
            return;
        }
        if (path.equals("player/signout")) {
            // A game bound to the player stops saving there (its page is told at its next request)
            setCookie(req, resp, Players.COOKIE, "", 0, "Lax");
            ok(resp, null);
            return;
        }
        if (path.equals("game/end")) {   // an anonymous game's quit, from its menu: its saves go
            String id = existingPlayer(req);
            try {
                if (id != null && m.accounts.endGame(req.getParameter("game"), id)) {   // a form POST
                    m.storeChanged();
                    m.dropEndedGames();
                }
            } catch (IOException e) {
                logger.warn("Half-Life: could not end a game: {}", e.getMessage());
            }
            ok(resp, null);
            return;
        }
        try {
            if (path.equals("auth")) {
                auth(m, req, resp);
                return;
            }
            if (path.startsWith("admin/")) {
                adminPost(m, path.substring("admin/".length()), req, resp);
                return;
            }
            if (path.equals("player/signin")) {
                signIn(m, req, resp);
                return;
            }
        } catch (AccessControl.Busy e) {
            error(resp, 429, e.getMessage());
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        if (matchPost(m, path, req, resp)) {
            return;
        }
        if (StatsRoutes.handles(path)) {
            StatsRoutes.post(m, path, req, resp);
            return;
        }
        if (path.startsWith("demo/") && GatewayHook.extension() != null) {   // the demo build's routes
            GatewayHook.extension().handle(path.substring(5), true, existingPlayer(req), isAdmin(m, req), req, resp);
            return;
        }
        if (path.equals("metrics")) {   // a page's report or diagnostics event (Metrics)
            String id = existingPlayer(req);
            byte[] data = req.getInputStream().readNBytes(Metrics.MAX_EVENT + 1);
            if (id == null || data.length > Metrics.MAX_EVENT
                    || !m.metrics.browser(id, new String(data, StandardCharsets.UTF_8))) {
                resp.sendError(400);
                return;
            }
            resp.setStatus(204);
            return;
        }
        if (path.equals("heartbeat")) {
            String id = existingPlayer(req);
            if (id == null) {
                resp.sendError(400);
                return;
            }
            Players.Info me = signedIn(m, req);
            String key = m.storeFor(query(req, "game"), id, me, false, "1".equals(query(req, "p")));
            if (key == null || key.startsWith("!")) {
                storeRefused(resp, key);
                return;
            }
            if (me != null && key.equals(HalfLifeModule.keyOf(me))) {
                m.accounts.touch(me);   // playing now: the saves' days start again
            }
            String body = new String(req.getInputStream().readNBytes(4096), StandardCharsets.UTF_8);
            boolean shared = m.heartbeat(id, key, key.startsWith("players/") && me != null ? me.name : "", field(body, "map", 32),
                    field(body, "status", 32), number(body, "fps"), (long) number(body, "data"), (int) number(body, "stalls"),
                    number(body, "hd") == 1);
            json(resp, 200, "{\"shared\":" + shared + "}");
            return;
        }
        resp.sendError(404);
    }

    /** A store request that may not go on: why, for the play page (it stops and says so). */
    private static void storeRefused(HttpServletResponse resp, String why) throws IOException {
        if (HalfLifeModule.SIGNED_OUT.equals(why)) {
            json(resp, 409, "{\"error\":\"Signed out.\",\"signedOut\":true}");
        } else if (HalfLifeModule.ENDED.equals(why)) {
            json(resp, 410, "{\"error\":\"This game has ended.\",\"ended\":true}");
        } else if (HalfLifeModule.FULL.equals(why)) {
            error(resp, 503, "Too many anonymous games are running on the gateway: sign in, or try again later.");
        } else if (HalfLifeModule.MOVING.equals(why)) {   // the page retries; not a stop
            error(resp, 503, "Your game is moving to your new player; trying again.");
        } else {
            error(resp, 403, "Not your game.");
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        HalfLifeModule m = GatewayHook.getModule();
        if (m == null || !path.startsWith("store/")) {
            resp.sendError(m == null ? 503 : 404);
            return;
        }
        if (!isSameOrigin(m, req)) {
            resp.sendError(403);
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String file = path.substring("store/".length());
        if (!HalfLifeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        long max = HalfLifeModule.maxSize(file);
        if (req.getContentLengthLong() > max) {
            error(resp, 413, "The file is too big for the store.");
            return;
        }
        byte[] data = req.getInputStream().readNBytes((int) max + 1);
        if (data.length > max) {
            error(resp, 413, "The file is too big for the store.");
            return;
        }
        String full = m.storePut(id, file, data);
        if ("ended".equals(full)) {
            // The anonymous game ended, or went on as a new player's, since its key was looked up
            id = store(m, req, resp);
            if (id == null) {
                return;
            }
            full = m.storePut(id, file, data);
            if ("ended".equals(full)) {
                storeRefused(resp, HalfLifeModule.ENDED);
                return;
            }
        }
        if (full != null) {
            error(resp, 507, full.equals("player") ? "Your storage on the gateway is full: delete some saves."
                    : "The gateway's storage for saves is full: ask the gateway admin.");
            return;
        }
        resp.setStatus(204);
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = route(req);
        HalfLifeModule m = GatewayHook.getModule();
        if (m == null || !path.startsWith("store/")) {
            resp.sendError(m == null ? 503 : 404);
            return;
        }
        String file = path.substring("store/".length());
        if (!isSameOrigin(m, req)) {
            resp.sendError(403);
            return;
        }
        if (!HalfLifeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        m.storeDelete(id, file);
        resp.setStatus(204);
    }

    // ---------------------------------------------------------------- packs and store

    /** packs/FINGERPRINT/index.json, files.json or NAME.pk3; packs/index.json redirects to the current set. */
    private static void pack(HalfLifeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        File dir = m == null ? null : m.currentPacks();
        if (path.equals("packs/index.json")) {
            if (dir == null) {
                json(resp, 503, "{\"status\":" + Json.string(m == null ? "not running" : m.status) + "}");
                return;
            }
            resp.setHeader("Cache-Control", "no-store");
            resp.sendRedirect(BASE + "/packs/" + dir.getName() + "/index.json");
            return;
        }
        Matcher mt = PACK.matcher(path);
        File prev = m == null ? null : m.previousPacks();
        if (mt.matches() && prev != null && prev.getName().equals(mt.group(1))) {
            dir = prev;   // a game that started before the data changed
        }
        if (!mt.matches() || dir == null || !dir.getName().equals(mt.group(1))) {
            resp.sendError(dir == null ? 503 : 404);
            return;
        }
        File f = new File(dir, mt.group(2));
        if (!f.isFile()) {
            resp.sendError(404);
            return;
        }
        // A pack's URL holds the data's fingerprint, so it never changes: cache for good
        resp.setHeader("Cache-Control", "private, max-age=31536000, immutable");   // private: behind the play password
        String entry = req.getParameter("entry");
        if (entry != null && f.getName().endsWith(".pk3")) {
            packEntry(m, f, entry, resp);
            return;
        }
        resp.setContentType(f.getName().endsWith(".json") ? "application/json" : "application/octet-stream");
        // A pack with stored (uncompressed) entries has a gzipped copy for the transfer
        File gz = new File(dir, mt.group(2) + ".gz");
        String accept = req.getHeader("Accept-Encoding");
        resp.setHeader("Vary", "Accept-Encoding");
        if (gz.isFile() && accept != null && accept.contains("gzip")) {
            resp.setHeader("Content-Encoding", "gzip");
            f = gz;
        }
        resp.setContentLengthLong(f.length());
        long started = m.metrics.packStart();
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(f.toPath(), out);
        } catch (IOException e) {
            logger.debug("Half-Life: sending {} ended early: {}", f.getName(), e.getMessage());
        } finally {
            m.metrics.packSent(mt.group(2), f.length(), started);
        }
    }

    /** A file's path inside a pack: lower case, relative, no ".." (the packs' own names are so). */
    private static final Pattern ENTRY = Pattern.compile("^[a-z0-9_\\-]+(?:/[a-z0-9_\\-]+)*(?:\\.[a-z0-9_\\-]+)*$");
    /** The largest file sent on its own (a match's page asks for a few models and sounds). */
    private static final long ENTRY_MAX = 16L << 20;

    /**
     * packs/FINGERPRINT/NAME.pk3?entry=PATH: one file out of a pack. A match's page asks for the few
     * files the match's server uses that its packs so far don't hold (patch 13), rather than wait
     * for a whole pack (the voices pack is 20 MB, for one jet's sound on crossfire); the packs still
     * come, in the background.
     */
    private static void packEntry(HalfLifeModule m, File pk3, String entry, HttpServletResponse resp) throws IOException {
        if (entry.length() > 128 || !ENTRY.matcher(entry).matches()) {
            resp.sendError(404);   // (a page doesn't retry a 404)
            return;
        }
        long started = m.metrics.packStart();
        long sent = 0;
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(pk3)) {
            java.util.zip.ZipEntry ze = zip.getEntry(entry);
            if (ze == null || ze.isDirectory() || ze.getSize() < 0 || ze.getSize() > ENTRY_MAX) {
                resp.sendError(404);
                return;
            }
            resp.setContentType("application/octet-stream");
            resp.setContentLengthLong(ze.getSize());
            try (InputStream in = zip.getInputStream(ze); OutputStream out = resp.getOutputStream()) {
                sent = in.transferTo(out);
            } catch (IOException e) {
                logger.debug("Half-Life: sending {} from {} ended early: {}", entry, pk3.getName(), e.getMessage());
            }
        } finally {
            m.metrics.packSent(pk3.getName() + ":entry", sent, started);
        }
    }

    /** store/: the player's file list (JSON: path -> size and hash); store/PATH: one file. */
    private static void storeGet(HalfLifeModule m, String file, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            resp.sendError(503);
            return;
        }
        String id = store(m, req, resp);
        if (id == null) {
            return;
        }
        resp.setHeader("X-Content-Type-Options", "nosniff");
        if (file.isEmpty()) {
            // Each file's size, hash and time (the page gives restored files their times back: the
            // game picks the newest save by time)
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, File> e : m.storeList(id).entrySet()) {
                File f = e.getValue();
                String hash;
                try {
                    hash = m.storeHash(f);
                } catch (IOException x) {
                    continue;   // deleted meanwhile
                }
                sb.append(first ? "" : ",").append(Json.string(e.getKey())).append(":{\"size\":").append(f.length())
                        .append(",\"hash\":\"").append(hash).append("\",\"time\":").append(f.lastModified()).append('}');
                first = false;
            }
            json(resp, 200, sb.append('}').toString());
            return;
        }
        if (!HalfLifeModule.STORE_PATH.matcher(file).matches()) {
            resp.sendError(400);
            return;
        }
        File f = new File(m.playerFolder(id), file);
        if (!f.isFile()) {
            resp.sendError(404);
            return;
        }
        resp.setHeader("Cache-Control", "no-store");
        resp.setContentType("application/octet-stream");
        resp.setContentLengthLong(f.length());
        try (OutputStream out = resp.getOutputStream()) {
            Files.copy(f.toPath(), out);
        }
    }

    private static final Pattern SAVE_NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final int THUMB_WIDTH = 192;
    /** Thumbnails made (JPEG), by file, size and time; the oldest go past 300. */
    private static final Map<String, byte[]> THUMBS = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, byte[]>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) {
                    return size() > 300;
                }
            });

    /** thumb/NAME: a signed-in player's save's screenshot (the engine's .bmp), scaled down as a JPEG for the Saves card. */
    private static void thumb(HalfLifeModule m, String name, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Players.Info me = m == null ? null : signedIn(m, req);
        String id = me == null ? null : HalfLifeModule.keyOf(me);
        if (id == null || !SAVE_NAME.matcher(name).matches()) {
            resp.sendError(id == null ? 403 : 400);
            return;
        }
        File f = null;
        for (String ext : new String[] {".bmp", ".png"}) {   // ImageIO reads these (not .tga)
            File c = new File(m.playerFolder(id), "save/" + name + ext);
            if (c.isFile()) {
                f = c;
                break;
            }
        }
        if (f == null) {
            resp.sendError(404);
            return;
        }
        String key = f.getPath() + "|" + f.length() + "|" + f.lastModified();
        byte[] jpeg = THUMBS.get(key);
        if (jpeg == null) {
            // Two decodes at a time: a picture may take 64 MB or more while it's decoded, so many
            // requests at once can't run the gateway out of memory
            try {
                if (!THUMB_DECODES.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    resp.sendError(503);
                    return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                resp.sendError(503);
                return;
            }
            try {
                jpeg = THUMBS.get(key);   // made meanwhile by another request
                if (jpeg == null) {
                    jpeg = thumbnail(f);
                }
            } finally {
                THUMB_DECODES.release();
            }
            if (jpeg == null) {
                resp.sendError(415);
                return;
            }
            THUMBS.put(key, jpeg);
        }
        resp.setContentType("image/jpeg");
        resp.setHeader("Cache-Control", "private, max-age=60");
        resp.setContentLength(jpeg.length);
        try (OutputStream out = resp.getOutputStream()) {
            out.write(jpeg);
        }
    }

    private static final java.util.concurrent.Semaphore THUMB_DECODES = new java.util.concurrent.Semaphore(2);

    /** The largest save picture a thumbnail is made from (the engine's are the game's resolution, or smaller). */
    private static final int THUMB_MAX_SIDE = 4096;

    /**
     * A save picture scaled to fit 192 x 192, as a JPEG; null when it isn't a picture this makes
     * thumbnails of. Its size is read from the header first: a picture is decoded only when it is
     * at most 4096 x 4096 (a small file could otherwise declare a huge image and run the gateway out
     * of memory).
     */
    private static byte[] thumbnail(File f) {
        try (javax.imageio.stream.ImageInputStream in = javax.imageio.ImageIO.createImageInputStream(f)) {
            if (in == null) {
                return null;
            }
            java.util.Iterator<javax.imageio.ImageReader> readers = javax.imageio.ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            javax.imageio.ImageReader reader = readers.next();
            java.awt.image.BufferedImage img;
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > THUMB_MAX_SIDE || h > THUMB_MAX_SIDE) {
                    return null;
                }
                img = reader.read(0);
            } finally {
                reader.dispose();
            }
            double scale = Math.min((double) THUMB_WIDTH / img.getWidth(), (double) THUMB_WIDTH / img.getHeight());
            int tw = Math.max(1, (int) Math.round(img.getWidth() * scale)), th = Math.max(1, (int) Math.round(img.getHeight() * scale));
            java.awt.image.BufferedImage small = new java.awt.image.BufferedImage(tw, th, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = small.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, tw, th, null);
            g.dispose();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(small, "jpg", bo);
            return bo.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;   // damaged or not a picture
        }
    }

    /** The page's change detection (play.js) uses the same 32-bit FNV-1a. */
    static String fnv(byte[] d) {
        int h = 0x811c9dc5;
        for (byte b : d) {
            h = (h ^ (b & 0xff)) * 0x01000193;
        }
        return String.format("%08x", h);
    }

    /** Status as JSON; the detail (error messages, the data folder's path) for the admin only. */
    private static String health(HalfLifeModule m, boolean admin) {
        PackBuilder b = m.builder;
        return "{\"status\":" + Json.string(m.status) + ",\"detail\":" + Json.string(admin ? m.detail : "")
                + ",\"fingerprint\":" + Json.string(m.fingerprint) + ",\"packs\":" + m.packs.size()
                + ",\"packBytes\":" + m.packBytes() + ",\"hdModels\":" + (m.hdPack != null) + ",\"maps\":" + m.maps
                + (b != null ? ",\"building\":\"" + b.built.get() + "/" + b.total + "\"" : "")
                + ",\"players\":" + m.players.size() + ",\"module\":" + Json.string(GatewayHook.getModuleVersion())
                + (admin ? ",\"metrics\":" + m.metrics.json() : "") + "}";
    }


    // ── Access control ─────────────────────────────────

    /** The admin's session (SameSite=Strict) and the play pass, on /system/halflife as the browser id */
    static final String ADMIN_COOKIE = "hladmin";
    static final String PLAY_COOKIE = "hlpass";
    private static final String TOO_MANY = "Too many attempts. Wait a few minutes and try again.";

    static String cookie(HttpServletRequest req, String name) {
        jakarta.servlet.http.Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (jakarta.servlet.http.Cookie c : cookies) {
                if (name.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    static boolean isAdmin(HalfLifeModule m, HttpServletRequest req) {
        return m.access.isAdmin(cookie(req, ADMIN_COOKIE));
    }

    /** No play password, a current play pass, or the logged-in admin. */
    static boolean playAllowed(HalfLifeModule m, HttpServletRequest req) {
        AccessControl ac = m.access;
        return ac.playAllowed(cookie(req, PLAY_COOKIE)) || ac.isAdmin(cookie(req, ADMIN_COOKIE));
    }

    private static void setCookie(HttpServletRequest req, HttpServletResponse resp, String name, String value,
                                  long maxAge, String sameSite) {
        resp.addHeader("Set-Cookie", name + "=" + value + "; Path=" + BASE + "; Max-Age=" + maxAge
                + "; HttpOnly; SameSite=" + sameSite + (req.isSecure() ? "; Secure" : ""));
    }

    /** The play password, for a play pass kept 30 days or until the password changes. */
    private static void auth(HalfLifeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        AccessControl ac = m.access;
        if (!ac.isPlayRequired()) {
            ok(resp, null);
            return;
        }
        String addr = "play:" + address(m, req);   // counted apart from the admin's attempts
        if (!ac.attempt(addr)) {   // counted before the check
            error(resp, 429, TOO_MANY);
            return;
        }
        String pass = ac.playPassFor(req.getParameter("password"));
        if (pass == null) {
            error(resp, 401, "That is not the play password.");
            return;
        }
        ac.undoAttempt(addr);   // only this one: earlier misses from the address stay counted
        setCookie(req, resp, PLAY_COOKIE, pass, AccessControl.playPassSeconds(), "Lax");
        ok(resp, null);
    }

    private static void adminState(HalfLifeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            error(resp, 503, "The Half-Life module is not running.");
            return;
        }
        AccessControl ac = m.access;
        boolean admin = isAdmin(m, req);
        StringBuilder j = new StringBuilder("{");
        j.append("\"setupRequired\":").append(!ac.isSetUp())
         .append(",\"admin\":").append(admin)
         .append(",\"playRequired\":").append(ac.isPlayRequired())
         .append(",\"playAllowed\":").append(playAllowed(m, req))
         .append(",\"persistent\":").append(ac.isPersistent());
        if (admin) {
            AccessControl.Settings st = ac.getSettings();
            j.append(",\"playPassword\":").append(ac.getPlayPassword() == null ? "null" : Json.string(ac.getPlayPassword()))
             .append(",\"storeMb\":").append(st.storeMb).append(",\"totalMb\":").append(st.totalMb)
             .append(",\"savesKeptDays\":").append(st.savesKeptDays)
             .append(",\"proxies\":").append(Json.string(st.proxies.text()))
             .append(",\"you\":").append(Json.string(st.proxies.address(req)))
             .append(",\"via\":").append(Json.string(st.proxies.via(req)));
            long[] use = m.storeUse();
            j.append(",\"players\":").append(use[0]).append(",\"playersMB\":").append(use[1]);
            // Game events as tags (GameTags): saved with the other settings
            GameTags t = m.events.tags();
            j.append(",\"tags\":{\"available\":").append(t != null).append(",\"provider\":").append(Json.string(GameTags.PROVIDER))
             .append(",\"enabled\":").append(t != null && t.enabled()).append(",\"names\":").append(t != null && t.names())
             .append(",\"exists\":").append(t != null && t.providerExists()).append('}');
            if (GatewayHook.extension() != null) {   // the showcase build: its showcase mode in Admin Settings
                j.append(",\"demo\":true");
            }
        }
        resp.setHeader("Cache-Control", "no-store");
        json(resp, 200, j.append('}').toString());
    }

    private static void adminPost(HalfLifeModule m, String action, HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        AccessControl ac = m.access;
        String addr = "admin:" + address(m, req);
        switch (action) {
            case "setup": {
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                String err;
                try {
                    err = ac.setMasterWithSetupCode(req.getParameter("code"), req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // the code was right; the password couldn't be hashed yet
                    throw e;
                }
                if (err != null && err.startsWith("The setup code")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                ac.undoAttempt(addr);
                logger.info("Half-Life: master password set with the setup code");
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "login":
                if (!ac.isSetUp()) {
                    error(resp, 409, "No master password has been set yet.");
                    return;
                }
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                boolean right;
                String checked = ac.masterVersion();   // the password this login is checked against
                try {
                    right = ac.verifyMaster(req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // not checked: not a guess
                    throw e;
                }
                if (!right) {
                    error(resp, 401, "That is not the master password.");
                    return;
                }
                ac.undoAttempt(addr);   // only this one: earlier misses from the address stay counted
                String session = ac.createAdminSession(checked);
                if (session == null) {
                    error(resp, 401, "The master password was changed meanwhile: log in with the new one.");
                    return;
                }
                setCookie(req, resp, ADMIN_COOKIE, session, AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, null);
                return;
            case "logout":
                ac.endAdminSession(cookie(req, ADMIN_COOKIE));
                setCookie(req, resp, ADMIN_COOKIE, "", 0, "Strict");
                ok(resp, null);
                return;
            default:
                break;
        }

        // Everything below needs the logged-in admin
        if (!isAdmin(m, req)) {
            error(resp, 401, "Log in to Admin Settings first.");
            return;
        }
        switch (action) {
            case "password": {
                if (!ac.attempt(addr)) {   // counted before the check
                    error(resp, 429, TOO_MANY);
                    return;
                }
                String err;
                try {
                    err = ac.changeMaster(req.getParameter("current"), req.getParameter("password"));
                } catch (AccessControl.Busy e) {
                    ac.undoAttempt(addr);   // not checked: not a guess
                    throw e;
                }
                if (err != null && err.startsWith("The current")) {
                    error(resp, 401, err);
                    return;
                }
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                ac.undoAttempt(addr);
                logger.info("Half-Life: master password changed (other admin logins ended)");
                // Every admin session ended with the old password: this browser gets a new one
                setCookie(req, resp, ADMIN_COOKIE, ac.createAdminSession(), AccessControl.adminSessionSeconds(), "Strict");
                ok(resp, err);
                return;
            }
            case "settings": {
                AccessControl.Settings st = new AccessControl.Settings();
                try {
                    st.storeMb = Integer.parseInt(String.valueOf(req.getParameter("storeMb")).trim());
                    st.totalMb = Integer.parseInt(String.valueOf(req.getParameter("totalMb")).trim());
                } catch (NumberFormatException e) {
                    error(resp, 400, "The storage sizes must be whole numbers of MB.");
                    return;
                }
                try {
                    st.savesKeptDays = Integer.parseInt(String.valueOf(req.getParameter("savesKeptDays")).trim());
                } catch (NumberFormatException e) {
                    error(resp, 400, "Saves kept is a whole number of days, or Forever.");
                    return;
                }
                boolean required = "true".equals(req.getParameter("playRequired"));
                String playPw = req.getParameter("playPassword");
                // Trusted proxies: kept as they are when the request doesn't send them
                String proxies = req.getParameter("trustedProxies");
                st.proxies = ac.getSettings().proxies;
                if (proxies != null) {
                    try {
                        st.proxies = Proxies.parse(proxies);
                    } catch (IllegalArgumentException e) {
                        error(resp, 400, "Trusted Proxies: " + e.getMessage());
                        return;
                    }
                }
                // Everything is checked before anything is saved
                String bad = AccessControl.check(st);
                if (bad == null) {
                    bad = AccessControl.checkPlay(required, playPw);
                }
                if (bad != null) {
                    error(resp, 400, bad);
                    return;
                }
                String err = ac.updateSettings(st);
                if (err != null && !AccessControl.isSaveWarning(err)) {
                    error(resp, 400, err);
                    return;
                }
                String perr = ac.updatePlay(required, playPw);
                if (perr != null && !AccessControl.isSaveWarning(perr)) {
                    error(resp, 400, perr);
                    return;
                }
                // Game events as tags: when the page sends them (and the gateway has them)
                GameTags tags = m.events.tags();
                String terr = null;
                if (tags != null && req.getParameter("tagsEnabled") != null) {
                    terr = tags.update("true".equals(req.getParameter("tagsEnabled")), "true".equals(req.getParameter("tagNames")));
                }
                logger.info("Half-Life: admin settings saved (storage per player {} MB, for all {} MB, saves kept {}, play password {}, "
                        + "{} trusted proxies)", st.storeMb, st.totalMb, st.savesKeptDays == 0 ? "forever" : st.savesKeptDays + " days",
                        ac.isPlayRequired() ? "on" : "off", st.proxies.size());
                ok(resp, err != null ? err : perr != null ? perr : terr);
                return;
            }
            case "generate":
                json(resp, 200, "{\"password\":" + Json.string(ac.generatePlayPassword()) + "}");
                return;
            default:
                resp.sendError(404);
        }
    }

    private static void error(HttpServletResponse resp, int status, String msg) throws IOException {
        json(resp, status, "{\"error\":" + Json.string(msg) + "}");
    }

    private static void needPassword(HttpServletResponse resp) throws IOException {
        json(resp, 401, "{\"error\":\"The play password is needed.\",\"needPassword\":true}");
    }

    private static void ok(HttpServletResponse resp, String warning) throws IOException {
        json(resp, 200, warning == null ? "{\"ok\":true}" : "{\"ok\":true,\"warning\":" + Json.string(warning) + "}");
    }

    // ---------------------------------------------------------------- player id

    /** The browser's player id, made (and set as a cookie) on its first page. */
    private static String playerId(HttpServletRequest req, HttpServletResponse resp) {
        String id = existingPlayer(req);
        if (id != null) {
            return id;
        }
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        id = PackBuilder.hex(b);
        resp.addHeader("Set-Cookie", COOKIE + "=" + id + "; Path=" + BASE + "; Max-Age=315360000; HttpOnly; SameSite=Lax"
                + (req.isSecure() ? "; Secure" : ""));
        return id;
    }

    /**
     * Whose store a request uses (HalfLifeModule.storeFor: the play page's game=, else the
     * signed-in player's); null, with the answer sent, when there is none for it.
     */
    private static String store(HalfLifeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String browser = existingPlayer(req);
        // new=1: the play page's first request, which may start an anonymous game, from this
        // gateway's own page only (a link from another site mustn't end the browser's game)
        boolean start = "1".equals(query(req, "new")) && sameSiteFetch(req);
        String key = browser == null ? null
                : m.storeFor(query(req, "game"), browser, signedIn(m, req), start, "1".equals(query(req, "p")));
        if (key == null || key.startsWith("!")) {
            storeRefused(resp, key);
            return null;
        }
        return key;
    }

    /**
     * A parameter from the URL's query only (getParameter would read a form-encoded body too, and
     * a PUT's body is the file).
     */
    static String query(HttpServletRequest req, String name) {
        String q = req.getQueryString();
        if (q == null) {
            return null;
        }
        for (String part : q.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            if (k.equals(name)) {
                try {
                    return java.net.URLDecoder.decode(eq < 0 ? "" : part.substring(eq + 1), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** A request the browser says comes from this site's own page (or one that doesn't say: older browsers). */
    private static boolean sameSiteFetch(HttpServletRequest req) {
        String site = req.getHeader("Sec-Fetch-Site");
        return site == null || site.equals("same-origin") || site.equals("none");
    }

    /** The signed-in player (the hlsignin cookie's), or null. */
    static Players.Info signedIn(HalfLifeModule m, HttpServletRequest req) {
        return m.accounts.find(cookie(req, Players.COOKIE));
    }

    /**
     * The player's name in a match: the signed-in player's, else the one asked (name=, from the
     * start page's Multiplayer card or the play page's Join), else empty.
     */
    private static String matchName(HttpServletRequest req) {
        HalfLifeModule m = GatewayHook.getModule();
        Players.Info me = m == null ? null : signedIn(m, req);
        if (me != null) {
            return me.name;
        }
        String asked = req.getParameter("name");
        asked = asked == null ? "" : asked.trim().replaceAll("\\s+", " ");
        return Players.NAME.matcher(asked).matches() ? asked : "";
    }

    /**
     * Sign-in: a name and a password find the player (Players), from any browser. A pair not seen
     * before answers {"new": true} (a mistyped password shows here, before anything is made), and
     * create=1 makes the player; keep=1 gives them this browser's running anonymous game (its saves
     * are copied, and the game saves to the player from then on). Counted against the address as
     * the passwords are: a guess finds a player or not.
     */
    private static void signIn(HalfLifeModule m, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!playAllowed(m, req)) {
            needPassword(resp);
            return;
        }
        String name = req.getParameter("name"), pw = req.getParameter("password");
        String bad = Players.checkName(name);
        if (bad == null) {
            bad = Players.checkPassword(pw);
        }
        if (bad != null) {
            error(resp, 400, bad);
            return;
        }
        AccessControl ac = m.access;
        String addr = "player:" + address(m, req);   // counted apart from the play and admin passwords
        // New players: five every 5 minutes from an address, so a script can't fill the folder.
        // Refusals that don't depend on the password come before it's checked: answered after,
        // they would tell a right guess from a wrong one without counting it
        String newAddr = "newplayer:" + address(m, req);
        boolean create = "1".equals(req.getParameter("create"));
        if (create && m.storeFull()) {
            error(resp, 507, "The gateway's storage for players is full: ask the admin to make room.");
            return;
        }
        if (create && ac.isLockedOut(newAddr)) {
            error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
            return;
        }
        if (!ac.attempt(addr)) {
            error(resp, 429, TOO_MANY);
            return;
        }
        String id;
        try {
            id = m.accounts.id(name, pw);
        } catch (AccessControl.Busy e) {
            ac.undoAttempt(addr);
            throw e;
        }
        Players.Info i = m.accounts.find(id);
        String browser = existingPlayer(req);
        java.nio.file.Path anon = browser == null ? null : m.accounts.gameOf(browser);
        boolean isNew = i == null;
        if (isNew) {
            // A name and password that find nobody stay counted, as a wrong password would: asking
            // ("new") and creating alike, so neither is a free guess at someone else's password
            if (!create) {
                json(resp, 200, "{\"new\":true,\"name\":" + Json.string(name.trim().replaceAll("\\s+", " ")) + ",\"anonSaves\":"
                        + (anon != null ? Players.saveCount(anon) : 0) + ",\"anonGame\":" + (anon != null) + "}");
                return;
            }
            if (!ac.attempt(newAddr)) {   // checked above; another request took the last one meanwhile
                error(resp, 429, "Too many new players from here. Wait a few minutes and try again.");
                return;
            }
            try {
                i = m.accounts.create(id, name);
            } catch (IOException e) {
                ac.undoAttempt(newAddr);
                logger.warn("Half-Life: could not create a player: {}", e.getMessage());
                error(resp, 500, "Could not create the player on the gateway.");
                return;
            }
            if (anon != null && "1".equals(req.getParameter("keep"))) {
                m.keepAnonymousGame(browser, i);
            }
        } else {
            // A player found: this attempt is taken back, not the address's earlier misses (signing
            // in as a player of one's own mustn't reset the count of guesses at someone else's)
            ac.undoAttempt(addr);
            m.accounts.touch(i);   // signed in: the saves' days start again
        }
        setCookie(req, resp, Players.COOKIE, id, SIGN_IN_SECONDS, "Lax");
        json(resp, 200, "{\"ok\":true,\"created\":" + isNew + ",\"name\":" + Json.string(i.name)
                + ",\"saves\":" + Players.saveCount(i.dir) + ",\"lastPlayed\":" + i.lastPlayed
                + ",\"keptDays\":" + ac.getSettings().savesKeptDays
                + ",\"savesDeleted\":" + i.savesDeleted + ",\"savesDeletedDays\":" + i.savesDeletedDays
                + ",\"now\":" + System.currentTimeMillis() + "}");
    }

    private static String existingPlayer(HttpServletRequest req) {
        Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE.equals(c.getName()) && HalfLifeModule.PLAYER_ID.matcher(c.getValue()).matches()) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    /**
     * A request from this gateway's own pages: its Origin (when sent) is this gateway as the
     * browser addressed it (the Host header, or what a trusted proxy says: Proxies.sameHost).
     */
    private static boolean isSameOrigin(HalfLifeModule m, HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        try {
            java.net.URI u = java.net.URI.create(origin);
            return m.access.getSettings().proxies.sameHost(req, u.getScheme(), u.getRawAuthority());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * The player's address, which every lockout and per-address limit counts by: the request's
     * own, or behind a trusted proxy the one it forwarded (Proxies.address). Without the proxy
     * listed, everyone behind it shares the proxy's address. An IPv6 address counts by its /64
     * (Proxies.limitKey): one machine may have that many.
     */
    static String address(HalfLifeModule m, HttpServletRequest req) {
        return Proxies.limitKey(m.access.getSettings().proxies.address(req));
    }

    // ---------------------------------------------------------------- heartbeat body

    /** A string field of the heartbeat's small JSON object, limited to safe characters. */
    private static String field(String json, String name, int max) {
        Matcher mt = Pattern.compile("\"" + name + "\":\"([^\"\\\\]{0," + max + "})\"").matcher(json);
        return mt.find() ? mt.group(1).replaceAll("[^A-Za-z0-9 _.()'-]", "") : "";
    }

    private static double number(String json, String name) {
        Matcher mt = Pattern.compile(String.format(NUM.pattern(), name)).matcher(json);
        try {
            return mt.find() ? Double.parseDouble(mt.group(1)) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- files from the jar

    private static void serveLicense(String name, HttpServletResponse resp) throws IOException {
        if (!LICENSE_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = HalfLifeServlet.class.getResourceAsStream("/licenses/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType("text/plain; charset=UTF-8");
            resp.setHeader("Cache-Control", "public, max-age=86400");
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    private static void serveStatic(String name, HttpServletResponse resp) throws IOException {
        if (!STATIC_NAME.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        try (InputStream in = HalfLifeServlet.class.getResourceAsStream("/static/" + name)) {
            if (in == null) {
                resp.sendError(404);
                return;
            }
            resp.setContentType(name.endsWith(".png") ? "image/png" : "text/javascript; charset=UTF-8");
            resp.setHeader("Cache-Control", name.endsWith(".png") ? "public, max-age=86400" : "no-cache");
            try (OutputStream out = resp.getOutputStream()) {
                in.transferTo(out);
            }
        }
    }

    /** The client's engine and scripts, gzipped once (7.1 MB of WebAssembly becomes about 2.7 MB). */
    private static final Map<String, byte[]> GZIPPED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The browser client's files: the engine's from the jar (scripts/build-client.sh puts them
     * there), the game code's from its own folder once it matches this build (GameCode).
     */
    private static void client(String name, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!CLIENT_FILE.matcher(name).matches()) {
            resp.sendError(404);
            return;
        }
        String accept = req.getHeader("Accept-Encoding");
        boolean gzip = (name.endsWith(".wasm") || name.endsWith(".js")) && accept != null && accept.contains("gzip");
        HalfLifeModule m = GatewayHook.getModule();
        byte[] code = null;
        if (m != null && m.gameCode.has(name)) {
            code = m.gameCode.file(name);
            if (code == null) {
                resp.sendError(404);
                return;
            }
        }
        // The gzipped copy is made once and kept (a game code file's for the files read at the
        // time); the plain file is read for each request
        String key = code == null ? name : name + "@" + System.identityHashCode(code);
        byte[] data = gzip ? GZIPPED.get(key) : null;
        if (data == null) {
            byte[] plain = code != null ? code : resource("/client/" + name);
            if (plain == null) {
                resp.sendError(404);
                return;
            }
            data = gzip ? GZIPPED.computeIfAbsent(key, k -> gzip(plain)) : plain;
        }
        resp.setHeader("Cache-Control", "no-cache");
        resp.setContentType(name.endsWith(".html") ? "text/html; charset=UTF-8"
                : name.endsWith(".wasm") ? "application/wasm"
                : name.endsWith(".js") ? "text/javascript; charset=UTF-8" : "application/json");
        if (gzip) {
            resp.setHeader("Content-Encoding", "gzip");
        }
        resp.setHeader("Vary", "Accept-Encoding");
        resp.setContentLength(data.length);
        try (OutputStream out = resp.getOutputStream()) {
            out.write(data);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = HalfLifeServlet.class.getResourceAsStream(path)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    private static byte[] gzip(byte[] plain) {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(plain.length / 2);
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bo)) {
            gz.write(plain);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return bo.toByteArray();
    }

    /** Path after "/halflife/", without a trailing slash. */
    private static String route(HttpServletRequest req) {
        String p = req.getPathInfo();
        if (p == null) {
            return "";
        }
        if (p.startsWith("/halflife")) {
            p = p.substring("/halflife".length());
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private static void html(HttpServletResponse resp, String body) throws IOException {
        resp.setContentType("text/html; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }
}
