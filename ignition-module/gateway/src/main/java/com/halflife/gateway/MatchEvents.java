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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A deathmatch's events, read from its server's log (the game's standard log lines: kills,
 * suicides, players entering and leaving, echoed to the console GameServer passes on), for
 * signed-in players' {@link Stats} and the {@link GameTags}.
 * <p>
 * <b>Who is who.</b> Never the in-game name, which players change and the engine makes unique. Each
 * browser has its own address in the match (GameServer gives it), and the WebSocket's ticket says
 * which signed-in player (if any) opened it: {@link #linked}. The engine's "connected, address"
 * line ties that address to the player's userid, and every later line names the player by userid.
 * A userid not seen connecting from a linked address is nobody's. The engine replaces quotes, angle
 * brackets and control characters in names (patch 14), and a client's command ends at its first
 * line break, so a name or a chat message can't make a line of its own; lines are acted on only
 * when they carry the log's timestamp, and player blocks are matched without quotes or brackets
 * inside them.
 * <p>
 * Frags are counted as the game scores them (a kill +1; a suicide, a death to the world or a
 * teammate's kill -1) for the match's frag leader; they start again with each map, as the game's do.
 */
final class MatchEvents {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.MatchEvents");

    private static final Pattern LINE = Pattern.compile("^\\[match ([0-9a-f]{1,32})\\] (?:\\[[0-9:.]+\\] )?(?:L )?\\d\\d/\\d\\d/\\d{4} - \\d\\d:\\d\\d:\\d\\d: (.*)$");
    /** A player block: "NAME<userid><authid><team>" (the team is the userid again outside teamplay) */
    private static final String P = "\"([^\"<>]{0,64})<(-?\\d{1,6})><([^\"<>]{0,64})><([^\"<>]{0,32})>\"";
    private static final Pattern KILL = Pattern.compile("^" + P + " killed " + P + " with \"([^\"]{0,32})\"$");
    private static final Pattern SUICIDE = Pattern.compile("^" + P + " committed suicide with \"([^\"]{0,32})\"( \\(world\\))?$");
    private static final Pattern PLAYER = Pattern.compile("^" + P + " (.*)$");
    private static final Pattern CONNECTED = Pattern.compile("^connected, address \"(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}:\\d{1,5})\"$");
    private static final Pattern MAP = Pattern.compile("^Started map \"([A-Za-z0-9_.-]{1,64})\"");

    /** A connected player. */
    private static final class Slot {
        final Match match;
        final int userid;
        /** The signed-in player's folder, or null (anonymous) */
        final String folder;
        /** The sign-in name, for event texts when the admin allows names */
        final String signName;
        /** The browser's address in the match ("IP:PORT"), or "" for a player first seen in a kill */
        final String address;
        /** This map's frags, as the game scores them */
        int frags;
        boolean entered;
        Stats.Session session;
        long since;

        Slot(Match match, int userid, String folder, String signName, String address) {
            this.match = match;
            this.userid = userid;
            this.folder = folder;
            this.signName = signName;
            this.address = address;
        }
    }

    /** A signed-in (or anonymous: folder null) browser's address in a match. */
    private static final class Linked {
        final String folder, name;

        Linked(String folder, String name) {
            this.folder = folder;
            this.name = name;
        }
    }

    /** One match's state (its own lock: lines come on its thread, links on the web server's). */
    private static final class Match {
        final String id;
        String map = "";
        int maps;
        /** The frag limit reached on this map (until the next one starts) */
        boolean limitReached;
        final Map<String, Linked> links = new HashMap<>();
        final Map<Integer, Slot> slots = new HashMap<>();
        /** Sessions by player folder: a player who comes back to the match goes on with theirs */
        final Map<String, Stats.Session> sessions = new HashMap<>();

        Match(String id) {
            this.id = id;
        }

        int leader() {
            int top = 0;
            boolean any = false;
            for (Slot s : slots.values()) {
                if (!any || s.frags > top) {
                    top = s.frags;
                    any = true;
                }
            }
            return top;
        }
    }

    private final Map<String, Match> matches = new ConcurrentHashMap<>();
    private final Stats stats;
    private final Supplier<List<GameServer>> running;
    private volatile GameTags tags;
    private final ScheduledExecutorService tick = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "HalfLife-events");
        t.setDaemon(true);
        return t;
    });

    /** The module's, for the static log hook. */
    private static volatile MatchEvents current;

    MatchEvents(Stats stats, Supplier<List<GameServer>> running) {
        this.stats = stats;
        this.running = running;
        tick.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
        current = this;
    }

    void tags(GameTags t) {
        tags = t;
    }

    GameTags tags() {
        return tags;
    }

    void close() {
        tick.shutdownNow();
        for (Match m : matches.values()) {
            synchronized (m) {
                end(m);
            }
        }
        matches.clear();
        if (current == this) {
            current = null;
        }
    }

    /** A console line from a match (HalfLifeModule's game log). */
    static void accept(String line) {
        MatchEvents me = current;
        if (me != null && line != null && line.startsWith("[match ")) {
            try {
                me.line(line);
            } catch (RuntimeException e) {
                logger.debug("Half-Life: a log line not understood: {}", e.toString());
            }
        }
    }

    /**
     * A browser joined a match at this address (the WebSocket's ticket): folder, the signed-in
     * player's, or null for an anonymous one; name, the sign-in name.
     */
    void linked(String matchId, String address, String folder, String name) {
        Match m = matches.computeIfAbsent(matchId, Match::new);
        synchronized (m) {
            m.links.put(address, new Linked(folder, name == null ? "" : name));
        }
    }

    // ---------------------------------------------------------------- lines

    private void line(String raw) {
        Matcher lm = LINE.matcher(raw.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("[\r\n]+$", ""));
        if (!lm.matches()) {
            return;
        }
        String id = lm.group(1);
        String text = lm.group(2);
        Match m = matches.get(id);
        if (m == null) {
            if (matches.size() > 200) {
                return;   // the tick forgets ended matches; a flood of ids isn't kept
            }
            m = matches.computeIfAbsent(id, Match::new);
        }
        synchronized (m) {
            line(m, text);
        }
    }

    private void line(Match m, String text) {
        Matcher x = KILL.matcher(text);
        if (x.matches()) {
            kill(m, player(m, x.group(2)), player(m, x.group(6)), x.group(4), x.group(8), x.group(9));
            return;
        }
        x = SUICIDE.matcher(text);
        if (x.matches()) {
            suicide(m, player(m, x.group(2)), x.group(5), x.group(6) != null);
            return;
        }
        x = MAP.matcher(text);
        if (x.find()) {
            newMap(m, x.group(1));
            return;
        }
        x = PLAYER.matcher(text);
        if (x.matches()) {
            player(m, x.group(2), x.group(5));
        }
    }

    private void player(Match m, String uid, String rest) {
        Matcher c = CONNECTED.matcher(rest);
        if (c.matches()) {
            // "NAME<userid><slot><>" connected, address "IP:PORT": the third field is the slot, not an authid
            int userid = Integer.parseInt(uid);
            String address = c.group(1);
            // A browser coming back from the same address (a reload) takes over its old client in
            // the engine, which logs no "disconnected" for the old userid: that one has left
            for (Slot old : new ArrayList<>(m.slots.values())) {
                if (old.address.equals(address) && old.userid != userid) {
                    gone(m, old);
                }
            }
            Slot prev = m.slots.get(userid);
            if (prev != null) {
                gone(m, prev);
            }
            if (m.slots.size() >= 256) {
                return;
            }
            Linked l = m.links.get(address);
            m.slots.put(userid, new Slot(m, userid, l == null ? null : l.folder, l == null ? "" : l.name, address));
            return;
        }
        Slot s = slot(m, uid);
        if (s == null) {
            return;
        }
        if (rest.startsWith("entered the game")) {
            if (s.since == 0) {   // again at each map: the time goes on
                s.since = System.currentTimeMillis();
            }
            if (!s.entered) {
                s.entered = true;
                if (s.folder != null) {
                    Stats.Session st = session(m, s);
                    synchronized (st) {
                        if (st.total.get(Stats.Counts.MATCHES) == 0) {
                            st.total.add(Stats.Counts.MATCHES, 1);
                        }
                    }
                }
                post(new GameTags.Event(m.id, "joined", who(s) + " joined on " + mapOf(m)));
            }
            return;
        }
        if (rest.startsWith("disconnected")) {
            gone(m, s);
        }
    }

    /** A player left the match: their time written, their slot forgotten. */
    private void gone(Match m, Slot s) {
        leave(s);
        m.slots.remove(s.userid);
        if (s.entered) {
            post(new GameTags.Event(m.id, "left", who(s) + " left"));
        }
    }

    private void kill(Match m, Slot k, Slot v, String kTeam, String vTeam, String weapon) {
        // Outside teamplay the team field is the player's own userid, so only teamplay's model
        // names can match: a teammate's kill, which the game scores -1 and stats don't count
        boolean teamKill = !kTeam.isEmpty() && kTeam.equals(vTeam);
        if (k != null) {
            k.frags += teamKill ? -1 : 1;
            if (teamKill) {
                bump(k, Stats.Counts.TEAM_KILLS, null);
            } else {
                bump(k, Stats.Counts.KILLS, weapon);
            }
        }
        if (v != null && !teamKill) {
            bump(v, Stats.Counts.DEATHS, null);
        }
        GameTags.Event e = new GameTags.Event(m.id, teamKill ? "teamkill" : "kill", who(k) + " killed " + who(v) + " with " + weapon);
        e.weapon = weapon;
        post(e);
        limit(m);
    }

    private void suicide(Match m, Slot s, String weapon, boolean world) {
        if (s != null) {
            s.frags--;
        }
        bump(s, Stats.Counts.SUICIDES, null);
        // "(world)": a fall, a trigger, the map; "world" alone: the console's kill
        GameTags.Event e = new GameTags.Event(m.id, "suicide", world ? who(s) + " died (" + weapon + ")"
                : weapon.equals("world") ? who(s) + " killed themself" : who(s) + " killed themself with " + weapon);
        e.weapon = weapon;
        post(e);
    }

    /** A map started: the first, or the same one again after a frag or time limit (the frags start over). */
    private void newMap(Match m, String map) {
        boolean again = m.maps++ > 0;
        m.map = map;
        m.limitReached = false;
        for (Slot s : m.slots.values()) {
            s.frags = 0;
            save(s);   // at each map: a match that fails loses one map's counts at most
        }
        for (Stats.Session s : m.sessions.values()) {
            s.map = map;
        }
        if (again) {
            post(new GameTags.Event(m.id, "map_started", "New round of " + map + " (the frags start over)"));
        }
    }

    /** The frag limit reached: once a map. */
    private void limit(Match m) {
        GameServer g = find(m.id);
        int fragLimit = g == null ? 0 : g.options().fragLimit;
        if (!m.limitReached && fragLimit > 0 && m.leader() >= fragLimit) {
            m.limitReached = true;
            post(new GameTags.Event(m.id, "frag_limit", "Frag limit (" + fragLimit + ") reached on " + mapOf(m)));
        }
    }

    // ---------------------------------------------------------------- players

    private static Slot slot(Match m, String uid) {
        try {
            return m.slots.get(Integer.parseInt(uid));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The player in a kill or suicide line: known from their "connected" line, else made now as an
     * anonymous one (their frags still count toward the leader; their stats are nobody's).
     */
    private static Slot player(Match m, String uid) {
        Slot s = slot(m, uid);
        if (s == null && m.slots.size() < 256) {
            try {
                int userid = Integer.parseInt(uid);
                s = new Slot(m, userid, null, "", "");
                m.slots.put(userid, s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return s;
    }

    private Stats.Session session(Match m, Slot s) {
        if (s.session == null) {
            s.session = m.sessions.computeIfAbsent(s.folder, f -> new Stats.Session(f, m.id, m.map));
        }
        return s.session;
    }

    /** One more of something for a signed-in player (anyone else counts for nothing here). */
    private void bump(Slot s, int what, String weapon) {
        if (s == null || s.folder == null) {
            return;
        }
        Stats.Session st = session(s.match, s);
        synchronized (st) {
            st.total.add(what, 1);
            if (weapon != null) {
                st.total.addWeapon(weapon, 1);
            }
        }
    }

    /** Time played so far into the session, and its counts written. */
    private void save(Slot s) {
        Stats.Session st = s.session;
        if (st == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (st) {
            if (s.since > 0) {
                st.total.add(Stats.Counts.SECONDS, (now - s.since) / 1000);
                s.since = now - (now - s.since) % 1000;
            }
        }
        stats.save(st);
    }

    private void leave(Slot s) {
        save(s);
        s.since = 0;
    }

    /** The match is over: everyone's counts written. */
    private void end(Match m) {
        for (Slot s : m.slots.values()) {
            leave(s);
        }
        m.slots.clear();
    }

    // ---------------------------------------------------------------- tags

    private void post(GameTags.Event e) {
        GameTags t = tags;
        if (t != null) {
            t.post(e);
        }
    }

    /** A player in an event's text: a signed-in player's name only when the admin allows it. */
    private String who(Slot s) {
        GameTags t = tags;
        if (s != null && s.folder != null && t != null && t.names() && !s.signName.isEmpty()) {
            return s.signName;
        }
        return "a player";
    }

    private static String mapOf(Match m) {
        return m.map.isEmpty() ? "the map" : m.map;
    }

    private GameServer find(String id) {
        try {
            for (GameServer g : running.get()) {
                if (g.id().equals(id)) {
                    return g;
                }
            }
        } catch (RuntimeException e) {
            // no list: no limit known
        }
        return null;
    }

    /** Once a second: ended matches' counts written and forgotten; the tags' flush. */
    private void tick() {
        try {
            List<GameServer> list = running.get();
            Map<String, GameServer> live = new HashMap<>();
            for (GameServer g : list) {
                live.put(g.id(), g);
            }
            for (Match m : new ArrayList<>(matches.values())) {
                if (!live.containsKey(m.id)) {
                    synchronized (m) {
                        end(m);
                    }
                    matches.remove(m.id);
                }
            }
            GameTags t = tags;
            if (t != null) {
                List<GameTags.Running> r = new ArrayList<>();
                for (GameServer g : list) {
                    Match m = matches.get(g.id());
                    String map = g.options().map;
                    int leader = 0;
                    boolean reached = false;
                    if (m != null) {
                        synchronized (m) {
                            if (!m.map.isEmpty()) {
                                map = m.map;
                            }
                            leader = m.leader();
                            reached = m.limitReached;
                        }
                    }
                    r.add(new GameTags.Running(g.id(), map, g.players(), g.options().maxPlayers, leader,
                            g.options().fragLimit, reached));
                }
                t.flush(r);
            }
        } catch (Throwable e) {   // a scheduled task that throws stops for good
            logger.warn("Half-Life: match events tick failed: {}", e.toString(), e);
        }
    }
}
