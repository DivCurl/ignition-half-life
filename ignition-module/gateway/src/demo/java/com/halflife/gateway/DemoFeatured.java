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

import com.inductiveautomation.ignition.common.BasicDataset;
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Demo build only: one player's numbers in [GameHalfLife]Featured/, the player whose game is on the
 * presenter's screen (the play page of the browser that said so, {@link #claim}; else the lowest
 * human userid in the match). The match's server is asked 5 times a second ("ign_players", patch
 * 15), and prints a line for the match and one per player by userid (with the weapon's own reload
 * flag, for TIC-101's WINDUP): never a name. Where the player
 * looks, how fast and where they are go out at that rate (the dashboard's compass and radar); the
 * rest once a second, each tag only when it changed. No names: Label is "Player 1". Each answer
 * also goes to {@link DemoDrive}, which runs the demo plant from it, with the featured
 * player's death cause (from the match's kill lines, without names) and a new map.
 */
final class DemoFeatured {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Demo");
    static final String DOC = "The featured player: the game on the presenter's screen.";

    private static final Pattern PREFIX = Pattern.compile("^\\[match ([0-9a-f]{1,32})\\] (?:\\[[0-9:.]+\\] )?(.*)$");
    private static final Pattern IGNMATCH = Pattern.compile("^IGNMATCH (-?[0-9.]+) (-?[0-9.]+) (-?\\d+) ([A-Za-z0-9_.-]{1,64})$");
    private static final Pattern IGNPLAYER = Pattern.compile("^IGNPLAYER (\\d{1,6}) ([01]) ([01]) (-?\\d+) (-?\\d+) (-?\\d+) (-?\\d+) ([A-Za-z0-9_]{1,32}) "
            + "(-?\\d+) (-?\\d+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) (-?[0-9.]+) ([01])$");
    private static final Pattern LOGLINE = Pattern.compile("^(?:L )?\\d\\d/\\d\\d/\\d{4} - \\d\\d:\\d\\d:\\d\\d: (.*)$");
    /** A player block in the log: "NAME<userid><authid><team>" */
    private static final String P = "\"[^\"<>]{0,64}<(-?\\d{1,6})><[^\"<>]{0,64}><[^\"<>]{0,32}>\"";
    private static final Pattern KILL = Pattern.compile("^" + P + " killed " + P + " with \"([^\"]{0,32})\"$");
    private static final Pattern SUICIDE = Pattern.compile("^" + P + " committed suicide with \"([^\"]{0,32})\"( \\(world\\))?$");
    private static final Pattern CONNECTED = Pattern.compile("^\"[^\"<>]{0,64}<(\\d{1,6})><[^\"<>]{0,64}><[^\"<>]{0,32}>\" connected, address \"([0-9.]{7,15}:\\d{1,5})\"$");

    /** The game's own names for its weapons (by the weapon's class name without "weapon_") */
    private static final Map<String, String> WEAPONS = Map.ofEntries(
            Map.entry("crowbar", "Crowbar"), Map.entry("9mmhandgun", "9mm Pistol"), Map.entry("glock", "9mm Pistol"),
            Map.entry("357", ".357 Magnum"), Map.entry("python", ".357 Magnum"), Map.entry("9mmar", "MP5"), Map.entry("mp5", "MP5"),
            Map.entry("shotgun", "Shotgun"), Map.entry("crossbow", "Crossbow"), Map.entry("rpg", "RPG"), Map.entry("gauss", "Tau Cannon"),
            Map.entry("egon", "Gluon Gun"), Map.entry("hornetgun", "Hivehand"), Map.entry("handgrenade", "Hand Grenade"),
            Map.entry("satchel", "Satchel Charge"), Map.entry("tripmine", "Tripmine"), Map.entry("snark", "Snarks"));

    /** One player's row from the last answer. */
    static final class Row {
        int userid, health, armor, frags, deaths, clip, reserve;
        boolean bot, alive, reloading;
        String weapon = "";
        double x, y, z, yaw, pitch, speed;
    }

    /** What the match last said, by match. */
    private static final class MatchState {
        final Map<Integer, Row> rows = new LinkedHashMap<>();
        Map<Integer, Row> filling = new LinkedHashMap<>();
        double mapTime, timeLeft;
        int fragLimit;
        String map = "";
        final Map<String, Integer> addressToUserid = new HashMap<>();
    }

    private final DemoDrive drive;
    private final Map<String, MatchState> states = new HashMap<>();
    /** The featured player's userid in the followed match (0: none) */
    private volatile int featuredUid;
    /** The featured browser: its id, then its match and address once its WebSocket joined */
    private volatile String featuredBrowser, featuredMatch, featuredAddress;
    private long lastClaim;
    /** A featured browser keeps its place this long after its last claim */
    static final long CLAIM_KEEP_MS = 75_000;
    private final Map<String, String[]> links = new HashMap<>();   // browser -> {match, address}
    private ManagedTagProvider provider;
    private final Map<String, Object> written = new HashMap<>();
    private double yawSmooth = Double.NaN, lastHeading;
    private long lastSlow;
    // The fast tags' cost, for the log once a minute
    private long fastWrites, fastNanos, fastSince = System.currentTimeMillis();

    DemoFeatured(DemoDrive drive) {
        this.drive = drive;
    }

    void configure(ManagedTagProvider p) {
        provider = p;
        tag("Label", DataType.String);
        tag("Slot", DataType.Int4);
        tag("Alive", DataType.Boolean);
        tag("Health", DataType.Int4);
        tag("Armor", DataType.Int4);
        tag("Weapon", DataType.String);
        tag("AmmoClip", DataType.Int4);
        tag("AmmoReserve", DataType.Int4);
        tag("Frags", DataType.Int4);
        tag("Deaths", DataType.Int4);
        tag("KD", DataType.Float4);
        tag("Rank", DataType.Int4);
        tag("Players", DataType.Int4);
        tag("FragLeader", DataType.Int4);
        tag("FragLimit", DataType.Int4);
        tag("Map", DataType.String);
        tag("LevelName", DataType.String);
        tag("LevelTime", DataType.Int4);
        tag("TimeLeft", DataType.Int4);
        tag("Yaw", DataType.Float4);
        tag("YawSmooth", DataType.Float4);
        tag("Pitch", DataType.Float4);
        tag("Speed", DataType.Float4);
        tag("PosX", DataType.Float4);
        tag("PosY", DataType.Float4);
        tag("Radar", DataType.DataSet);
        tag("_Info/About", DataType.String);
        tag("_Info/FastRateHz", DataType.Float4);
        none();
    }

    private void tag(String name, DataType type) {
        provider.configureTag("Featured/" + name, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    // ---------------------------------------------------------------- who is featured

    /**
     * A play page said its browser is the one on screen (every 30 s while it's open). The first one
     * keeps the panel while it stays: another player's page takes over only once the featured one
     * has gone quiet for {@link #CLAIM_KEEP_MS}, so a second player in the match doesn't take the
     * presenter's place.
     */
    synchronized void claim(String browser) {
        long now = System.currentTimeMillis();
        if (featuredBrowser != null && !featuredBrowser.equals(browser) && now - lastClaim < CLAIM_KEEP_MS) {
            return;
        }
        lastClaim = now;
        featuredBrowser = browser;
        String[] l = links.get(browser);
        featuredMatch = l == null ? null : l[0];
        featuredAddress = l == null ? null : l[1];
    }

    synchronized void linked(String match, String browser, String address) {
        if (links.size() > 500) {
            links.clear();
        }
        links.put(browser, new String[] {match, address});
        if (browser.equals(featuredBrowser)) {
            featuredMatch = match;
            featuredAddress = address;
        }
    }

    /** The match the panel follows: the featured browser's, else the given one (the demo match). */
    String matchToAsk(String demoMatch) {
        String m = featuredMatch;
        return m != null ? m : demoMatch;
    }

    /** The map a match last reported ("" before its first answer). */
    synchronized String map(String match) {
        MatchState s = states.get(match);
        return s == null ? "" : s.map;
    }

    // ---------------------------------------------------------------- lines in

    /** A match's console line (its thread). */
    void line(String raw) {
        if (raw == null || !raw.startsWith("[match ")) {
            return;
        }
        Matcher pm = PREFIX.matcher(raw.replaceAll("\u001b\\[[0-9;]*m", "").replaceAll("[\r\n]+$", ""));
        if (!pm.matches()) {
            return;
        }
        String id = pm.group(1);
        String text = pm.group(2);
        if (text.startsWith("IGN")) {
            Matcher m = IGNMATCH.matcher(text);
            if (m.matches()) {
                synchronized (this) {
                    MatchState s = state(id);
                    publish(id, s);   // the previous answer is complete
                    double t = Double.parseDouble(m.group(1));
                    String follow = featuredMatch;
                    if (!s.map.isEmpty() && (!s.map.equals(m.group(4)) || t < s.mapTime - 2) && (follow == null || follow.equals(id))) {
                        drive.newMap();   // a new map, or the same one again: its time starts over
                    }
                    s.mapTime = t;
                    s.timeLeft = Double.parseDouble(m.group(2));
                    s.fragLimit = Integer.parseInt(m.group(3));
                    s.map = m.group(4);
                    s.filling = new LinkedHashMap<>();
                }
                return;
            }
            m = IGNPLAYER.matcher(text);
            if (m.matches()) {
                Row r = new Row();
                r.userid = Integer.parseInt(m.group(1));
                r.bot = m.group(2).equals("1");
                r.alive = m.group(3).equals("1");
                r.health = Integer.parseInt(m.group(4));
                r.armor = Integer.parseInt(m.group(5));
                r.frags = Integer.parseInt(m.group(6));
                r.deaths = Integer.parseInt(m.group(7));
                r.weapon = m.group(8);
                r.clip = Integer.parseInt(m.group(9));
                r.reserve = Integer.parseInt(m.group(10));
                r.x = Double.parseDouble(m.group(11));
                r.y = Double.parseDouble(m.group(12));
                r.z = Double.parseDouble(m.group(13));
                r.yaw = Double.parseDouble(m.group(14));
                r.pitch = Double.parseDouble(m.group(15));
                r.speed = Double.parseDouble(m.group(16));
                r.reloading = m.group(17).equals("1");
                synchronized (this) {
                    MatchState s = state(id);
                    if (s.filling.size() < 64) {
                        s.filling.put(r.userid, r);
                    }
                }
            }
            return;
        }
        Matcher lm = LOGLINE.matcher(text);
        if (!lm.matches()) {
            return;
        }
        String l = lm.group(1);
        Matcher m = CONNECTED.matcher(l);
        if (m.matches()) {
            synchronized (this) {
                state(id).addressToUserid.put(m.group(2), Integer.parseInt(m.group(1)));
            }
            return;
        }
        // The featured player's death: how, never by whom by name
        int me = featuredUid;
        String follow = featuredMatch;
        if (me == 0 || follow != null && !follow.equals(id)) {
            return;
        }
        m = KILL.matcher(l);
        if (m.matches() && Integer.parseInt(m.group(2)) == me && Integer.parseInt(m.group(1)) != me) {
            drive.cause("Killed by a player with " + DemoFeatured.weaponName(m.group(3)).toLowerCase(Locale.ROOT));
            return;
        }
        m = SUICIDE.matcher(l);
        if (m.matches() && Integer.parseInt(m.group(1)) == me) {
            drive.cause(m.group(3) != null || m.group(2).equals("world") ? "Killed by the world" : "Own " + DemoFeatured.weaponName(m.group(2)).toLowerCase(Locale.ROOT));
        }
    }

    private MatchState state(String id) {
        if (!states.containsKey(id) && states.size() > 32) {
            states.clear();
        }
        return states.computeIfAbsent(id, k -> new MatchState());
    }

    /** Matches that ended: forgotten. */
    synchronized void retain(List<String> running) {
        states.keySet().retainAll(running);
    }

    // ---------------------------------------------------------------- tags out

    /** An answer complete: the featured player's tags, if this is the match the panel follows. */
    private void publish(String id, MatchState s) {
        if (provider == null) {
            return;
        }
        s.rows.clear();
        s.rows.putAll(s.filling);
        String follow = featuredMatch;
        if (follow != null && !follow.equals(id)) {
            return;
        }
        int top = 0;
        for (Row r : s.rows.values()) {
            top = Math.max(top, r.frags);
        }
        if (!s.map.isEmpty() && (s.fragLimit > 0 && top >= s.fragLimit || s.timeLeft == 0)) {   // (once the match has answered)
            drive.mapOver();   // the intermission: the line idles until the next map
        }
        Row me = null;
        Integer uid = featuredAddress == null ? null : s.addressToUserid.get(featuredAddress);
        if (uid != null && follow != null) {
            me = s.rows.get(uid);
        }
        if (me == null) {   // else the lowest human userid
            for (Row r : s.rows.values()) {
                if (!r.bot && (me == null || r.userid < me.userid)) {
                    me = r;
                }
            }
        }
        long now = System.currentTimeMillis();
        Date when = new Date(now);
        if (me == null) {   // nobody to feature: the match's own numbers, the player's at rest
            featuredUid = 0;
            drive.none();
            if (now - lastSlow >= 1000) {
                lastSlow = now;
                defaults(when);
                matchTags(s, when);
            }
            return;
        }
        featuredUid = me.userid;
        DemoDrive.Sample ds = new DemoDrive.Sample();
        ds.userid = me.userid;
        ds.alive = me.alive;
        ds.health = Math.max(0, me.health);
        ds.armor = Math.max(0, me.armor);
        ds.frags = me.frags;
        ds.deaths = me.deaths;
        ds.weapon = me.weapon;
        ds.clip = me.clip;
        ds.reserve = me.reserve;
        ds.speed = me.speed;
        ds.reloading = me.alive && me.reloading;
        ds.mapTime = s.mapTime;
        drive.sample(ds);
        long t0 = System.nanoTime();
        int writes = 0;
        // Fast: where the player looks and moves. Compass heading: 0 = the map's north (+Y), 90 =
        // east (+X), clockwise; the engine's yaw is 0 along +X, counterclockwise
        double heading = ((90.0 - me.yaw) % 360.0 + 360.0) % 360.0;
        if (Double.isNaN(yawSmooth)) {
            yawSmooth = heading;
        } else {
            double d = ((heading - lastHeading) % 360.0 + 540.0) % 360.0 - 180.0;   // the shorter way round
            yawSmooth += d;
        }
        lastHeading = heading;
        writes += put("Yaw", (float) Math.round(heading * 10) / 10f, when);
        writes += put("YawSmooth", (float) Math.round(yawSmooth * 10) / 10f, when);
        writes += put("Pitch", (float) Math.round(-me.pitch * 10) / 10f, when);   // up is positive
        writes += put("Speed", (float) Math.round(me.speed), when);
        writes += put("PosX", (float) Math.round(me.x), when);
        writes += put("PosY", (float) Math.round(me.y), when);
        writes += putDataset("Radar", radar(s, me), when);
        fastNanos += System.nanoTime() - t0;
        fastWrites += writes;
        if (now - lastSlow >= 1000) {
            lastSlow = now;
            slow(s, me, when);
        }
        if (now - fastSince >= 60_000) {
            double secs = (now - fastSince) / 1000.0;
            logger.info("Half-Life demo: featured player's fast tags: {} writes in {} s ({} a second), {} us of writing a second",
                    fastWrites, (long) secs, String.format(Locale.ROOT, "%.1f", fastWrites / secs),
                    String.format(Locale.ROOT, "%.0f", fastNanos / 1000.0 / secs));
            fastWrites = 0;
            fastNanos = 0;
            fastSince = now;
        }
    }

    private void slow(MatchState s, Row me, Date when) {
        int rank = 1;
        for (Row r : s.rows.values()) {
            if (r != me && r.frags > me.frags) {
                rank++;
            }
        }
        put("Label", "Player 1", when);
        put("Slot", me.userid, when);
        put("Alive", me.alive, when);
        put("Health", me.alive ? Math.max(0, me.health) : 0, when);
        put("Armor", Math.max(0, me.armor), when);
        put("Weapon", me.alive ? weaponName(me.weapon) : "", when);
        put("AmmoClip", Math.max(0, me.clip), when);
        put("AmmoReserve", Math.max(0, me.reserve), when);
        put("Frags", me.frags, when);
        put("Deaths", me.deaths, when);
        put("KD", (float) (Math.round(me.frags * 100.0 / Math.max(1, me.deaths)) / 100.0), when);
        put("Rank", rank, when);
        matchTags(s, when);
    }

    /** "9mmAR" becomes "MP5": the game's own names, else the class name as it is. */
    static String weaponName(String cls) {
        String n = WEAPONS.get(cls.toLowerCase(Locale.ROOT));
        return n != null ? n : cls.equals("none") ? "" : cls;
    }

    /** "lambda_bunker" becomes "Lambda Bunker". */
    static String levelName(String map) {
        StringBuilder sb = new StringBuilder();
        for (String w : map.split("_")) {
            if (!w.isEmpty()) {
                sb.append(sb.length() == 0 ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
        }
        return sb.toString();
    }

    /** The match's own numbers: its map, the time in it and left, the frag limit and leader. */
    private void matchTags(MatchState s, Date when) {
        int leader = 0;
        for (Row r : s.rows.values()) {
            leader = Math.max(leader, r.frags);
        }
        put("Players", s.rows.size(), when);
        put("FragLeader", leader, when);
        put("FragLimit", s.fragLimit, when);
        put("Map", s.map, when);
        put("LevelName", levelName(s.map), when);
        put("LevelTime", (int) s.mapTime, when);
        put("TimeLeft", s.timeLeft < 0 ? -1 : (int) s.timeLeft, when);
        put("_Info/About", "The player on the presenter's screen, from the match's server (patch 15).", when);
        put("_Info/FastRateHz", 5.0f, when);
    }

    /**
     * Nobody featured: the player's tags at rest, Good quality (Label says so), so a dashboard shows
     * zeros and dashes rather than Perspective's bad-quality overlays.
     */
    private void defaults(Date when) {
        put("Label", "No player yet", when);
        put("Slot", 0, when);
        put("Alive", false, when);
        put("Health", 0, when);
        put("Armor", 0, when);
        put("Weapon", "", when);
        put("AmmoClip", 0, when);
        put("AmmoReserve", 0, when);
        put("Frags", 0, when);
        put("Deaths", 0, when);
        put("KD", 0f, when);
        put("Rank", 0, when);
        put("Yaw", 0f, when);
        put("YawSmooth", 0f, when);
        put("Pitch", 0f, when);
        put("Speed", 0f, when);
        put("PosX", 0f, when);
        put("PosY", 0f, when);
        putDataset("Radar", new BasicDataset(new String[] {"DX", "DY", "Alive"},
                new Class<?>[] {Double.class, Double.class, Boolean.class}, new Object[][] {{}, {}, {}}), when);
        yawSmooth = Double.NaN;
    }

    /** The other players around the featured one: offsets in map units (+Y north), alive. */
    private static BasicDataset radar(MatchState s, Row me) {
        List<Row> others = new ArrayList<>();
        for (Row r : s.rows.values()) {
            if (r != me) {
                others.add(r);
            }
        }
        int n = others.size();
        Object[] dx = new Object[n], dy = new Object[n], alive = new Object[n];
        for (int i = 0; i < n; i++) {
            Row r = others.get(i);
            dx[i] = (double) Math.round(r.x - me.x);
            dy[i] = (double) Math.round(r.y - me.y);
            alive[i] = r.alive;
        }
        return new BasicDataset(new String[] {"DX", "DY", "Alive"}, new Class<?>[] {Double.class, Double.class, Boolean.class},
                new Object[][] {dx, dy, alive});
    }

    private int put(String name, Object value, Date when) {
        if (written.containsKey(name) && Objects.equals(written.get(name), value)) {
            return 0;
        }
        provider.updateValue("Featured/" + name, value, QualityCode.Good, when);
        written.put(name, value);
        return 1;
    }

    private int putDataset(String name, BasicDataset d, Date when) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < d.getRowCount(); r++) {
            for (int c = 0; c < d.getColumnCount(); c++) {
                sb.append(d.getValueAt(r, c)).append(',');
            }
        }
        String key = sb.toString();
        if (Objects.equals(written.get(name), key)) {
            return 0;
        }
        provider.updateValue("Featured/" + name, d, QualityCode.Good, when);
        written.put(name, key);
        return 1;
    }

    /** No match running: the tags at rest (Good quality, Label "No player yet"). */
    synchronized void none() {
        featuredUid = 0;
        drive.none();
        if (provider == null) {
            return;
        }
        Date when = new Date();
        defaults(when);
        put("Players", 0, when);
        put("FragLeader", 0, when);
        put("FragLimit", 0, when);
        put("Map", "", when);
        put("LevelName", "", when);
        put("LevelTime", 0, when);
        put("TimeLeft", -1, when);
    }
}
