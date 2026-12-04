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
import com.inductiveautomation.ignition.common.browsing.BrowseFilter;
import com.inductiveautomation.ignition.common.browsing.Results;
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.browsing.NodeDescription;
import com.inductiveautomation.ignition.common.tags.config.TagProviderValuePersistence;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.common.tags.paths.parser.TagPathParser;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProviderConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The deathmatches' events as Ignition tags, in a tag provider of the module's own
 * ({@value #PROVIDER}), for a project's own alarms, scripts and screens. Matches only: single
 * player runs in the browser. Off until the admin turns it on (Admin Settings); off before it was
 * ever on, there is no provider at all. Turned off later, the provider stays with every tag's
 * quality Bad (disabled), so what a project put on the tags (alarms, event scripts) is kept: the
 * gateway deletes a provider's customizations with it.
 * <p>
 * Events arrive from the matches' threads ({@link #post}) into a bounded queue (past its cap they
 * are dropped and counted); once a second {@link #flush} writes each tag at most once: counters
 * summed, the last event, a short history. A thousand kills a second cost what one does. Only this
 * class writes the provider, and only its own tags: nothing here touches any other provider.
 * Player names appear only in event texts, only signed-in players' names, and only when the admin
 * turns that on too (a separate setting, off).
 */
final class GameTags {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.GameTags");

    static final String PROVIDER = "GameHalfLife";
    static final String DOC = "Game data, not plant data: Ignition Half-Life's deathmatches on this gateway.";
    static final String ABOUT = "Ignition Half-Life: events from the deathmatches on this gateway "
            + "(kills, suicides, frag limits, players). Game data, not plant data.";
    static final int QUEUE_CAP = 2000;
    static final int RECENT_ROWS = 20;
    /** A match's folder stays this long after it ends, then goes */
    static final long ENDED_KEEP_MS = 60_000;
    /** Matches with a folder of their own at once (the gateway runs fewer) */
    static final int MAX_FOLDERS = 16;

    /** A match's event, from a match's thread. */
    static final class Event {
        final long time = System.currentTimeMillis();
        final String match, type, text;
        /** kill, suicide: what did it */
        String weapon = "";

        Event(String match, String type, String text) {
            this.match = match;
            this.type = type;
            this.text = text;
        }
    }

    /** A running match, as the flush sees it. */
    static final class Running {
        final String id, map;
        final int players, maxPlayers, fragLeader, fragLimit;
        final boolean limitReached;

        Running(String id, String map, int players, int maxPlayers, int fragLeader, int fragLimit, boolean limitReached) {
            this.id = id;
            this.map = map;
            this.players = players;
            this.maxPlayers = maxPlayers;
            this.fragLeader = fragLeader;
            this.fragLimit = fragLimit;
            this.limitReached = limitReached;
        }
    }

    /** What's counted for one match's folder (and the totals, in one of its own). */
    private static final class Tally {
        long kills, deaths, suicides, teamKills, seq;
        String lastText = "", map = "";
        long lastTime, started, ended;
        int players, maxPlayers, fragLeader, fragLimit;
        boolean limitReached;
        final ArrayDeque<Long> killTimes = new ArrayDeque<>();
        final ArrayDeque<Event> recent = new ArrayDeque<>();
    }

    private final GatewayContext context;
    private final File settingsFile;
    private volatile ManagedTagProvider provider;
    private volatile boolean enabled, names, created;
    private final ConcurrentLinkedQueue<Event> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();
    /** By match id (flush thread only) */
    private final Map<String, Tally> matches = new LinkedHashMap<>();
    private final Tally totals = new Tally();
    private long matchesStarted, matchesEnded;
    /** Every tag configured, with its type */
    private final Map<String, DataType> configured = new LinkedHashMap<>();
    /** What each tag was last written with (flush thread only): a tag is written when it changes */
    private final Map<String, Object> written = new HashMap<>();
    private final Map<String, QualityCode> writtenQuality = new HashMap<>();
    private volatile int lastSecond;
    private boolean wasEnabled, offWritten;

    GameTags(GatewayContext context, File settingsFile) {
        this.context = context;
        this.settingsFile = settingsFile;
        load();
    }

    boolean enabled() {
        return enabled;
    }

    boolean names() {
        return names;
    }

    /** The provider, or null while there is none (the demo build adds its own folders to it). */
    ManagedTagProvider provider() {
        return provider;
    }

    boolean providerExists() {
        return provider != null;
    }

    int eventsLastSecond() {
        return lastSecond;
    }

    long droppedEvents() {
        return dropped.get();
    }

    /** At module start: the provider when it was ever made (its tags Bad quality while off). */
    synchronized void start() {
        if (enabled || created) {
            open();
        }
    }

    /** The admin's settings: publish or not, names in event texts or not. Null when saved, else why not. */
    synchronized String update(boolean enabled, boolean names) {
        boolean changed = enabled != this.enabled || names != this.names;
        this.enabled = enabled;
        this.names = names;
        if (enabled && provider == null) {
            open();
        }
        if (!changed) {
            return null;
        }
        String err = save();
        logger.info("Half-Life: game events as tags {} (provider [{}]){}", enabled ? "on" : "off", PROVIDER,
                enabled && names ? ", with signed-in players' names" : "");
        return err;
    }

    /** At module shutdown: the provider stays (with what projects put on its tags). */
    synchronized void close() {
        ManagedTagProvider p = provider;
        provider = null;
        if (p != null) {
            try {
                p.shutdown(false);
            } catch (RuntimeException e) {
                logger.warn("Half-Life: closing the tag provider: {}", e.toString());
            }
        }
    }

    private void open() {
        try {
            long t0 = System.nanoTime();
            ManagedTagProviderConfiguration config = ManagedTagProviderConfiguration.builder(PROVIDER)
                    // a project may add its own alarms, event scripts and history to these tags
                    .allowTagCustomization(true)
                    // the module makes its tags again at each start; the gateway keeps the project's additions
                    .persistTags(false)
                    .valuePersistence(TagProviderValuePersistence.None)
                    .build();
            provider = context.getTagManager().getOrCreateManagedProvider(config);
            if (!created) {
                created = true;
                save();
            }
            configureFixed();
            removeOldMatches();
            wasEnabled = false;   // the next flush writes every tag, with its quality
            offWritten = false;
            logger.info("Half-Life: tag provider [{}] ready in {} ms", PROVIDER, (System.nanoTime() - t0) / 1_000_000);
        } catch (RuntimeException e) {
            provider = null;
            logger.error("Half-Life: could not make the tag provider [{}]: {}", PROVIDER, e.toString(), e);
        }
    }

    // ---------------------------------------------------------------- events in

    /** An event from a match (any thread; never waits). Nothing is kept while publishing is off. */
    void post(Event e) {
        if (!enabled || provider == null) {
            return;
        }
        if (queued.incrementAndGet() > QUEUE_CAP) {
            queued.decrementAndGet();
            dropped.incrementAndGet();
            return;
        }
        queue.add(e);
    }

    // ---------------------------------------------------------------- the flush

    private void configureFixed() {
        tag("_Info/About", DataType.String);
        tag("_Info/Enabled", DataType.Boolean);
        tag("_Info/PlayerNames", DataType.Boolean);
        tag("_Info/EventsLastSecond", DataType.Int4);
        tag("_Info/DroppedEvents", DataType.Int8);
        for (String n : new String[] {"MatchesRunning", "PlayersOnline", "KillsLast10s"}) {
            tag("Totals/" + n, DataType.Int4);
        }
        for (String n : new String[] {"MatchesStarted", "MatchesEnded", "Kills", "Deaths", "Suicides", "EventSeq"}) {
            tag("Totals/" + n, DataType.Int8);
        }
        tag("Totals/FragLimitReached", DataType.Boolean);
        tag("Totals/LastEvent", DataType.String);
        tag("Totals/LastEventTime", DataType.DateTime);
        tag("Totals/RecentEvents", DataType.DataSet);
    }

    private void configureMatch(String id) {
        String f = "Matches/" + id + "/";
        tag(f + "Map", DataType.String);
        tag(f + "Mode", DataType.String);
        for (String n : new String[] {"Players", "MaxPlayers", "KillsLast10s", "FragLeader", "FragLimit"}) {
            tag(f + n, DataType.Int4);
        }
        for (String n : new String[] {"Kills", "Deaths", "Suicides", "EventSeq"}) {
            tag(f + n, DataType.Int8);
        }
        tag(f + "FragLimitReached", DataType.Boolean);
        tag(f + "MatchStarted", DataType.DateTime);
        tag(f + "MatchEnded", DataType.DateTime);
        tag(f + "LastEvent", DataType.String);
        tag(f + "LastEventTime", DataType.DateTime);
        tag(f + "RecentEvents", DataType.DataSet);
    }

    private void tag(String path, DataType type) {
        if (configured.containsKey(path)) {
            return;
        }
        provider.configureTag(path, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
        configured.put(path, type);
    }

    /**
     * The folders of matches from before this start: the gateway keeps a folder's own entry in the
     * provider's configuration after its tags are gone, so ended matches would pile up as empty folders.
     */
    private void removeOldMatches() {
        try {
            Results<NodeDescription> r = context.getTagManager()
                    .browseAsync(TagPathParser.parse("[" + PROVIDER + "]Matches"), new BrowseFilter()).get(10, TimeUnit.SECONDS);
            int n = 0;
            for (NodeDescription d : r.getResults()) {
                provider.removeTag("Matches/" + d.getName());
                n++;
            }
            if (n > 0) {
                logger.info("Half-Life: removed {} ended matches' folders from [{}]", n, PROVIDER);
            }
        } catch (Exception e) {
            logger.debug("Half-Life: no old match folders removed: {}", e.toString());
        }
    }

    private void removeMatch(String id) {
        String f = "Matches/" + id + "/";
        for (Iterator<String> it = configured.keySet().iterator(); it.hasNext(); ) {
            String p = it.next();
            if (p.startsWith(f)) {
                provider.removeTag(p);
                written.remove(p);
                writtenQuality.remove(p);
                it.remove();
            }
        }
        provider.removeTag("Matches/" + id);
    }

    /**
     * Once a second (MatchEvents' tick): the queued events into the counters, the running matches'
     * players and frags, and every tag that changed written once, with the last event's time.
     */
    synchronized void flush(List<Running> running) {
        ManagedTagProvider p = provider;
        if (p == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Date nowDate = new Date(now);
        if (!enabled) {
            if (wasEnabled || !offWritten) {
                disable(nowDate);
                offWritten = true;
            }
            queue.clear();
            queued.set(0);
            wasEnabled = false;
            return;
        }
        if (!wasEnabled) {
            writtenQuality.clear();   // every tag again, Good
            offWritten = false;
        }
        wasEnabled = true;

        // Matches started and ended: the gateway's own list
        Set<String> ids = new HashSet<>();
        for (Running r : running) {
            ids.add(r.id);
            Tally t = matches.get(r.id);
            if (t == null && matches.size() < MAX_FOLDERS + 8) {
                t = new Tally();
                t.started = now;
                matches.put(r.id, t);
                matchesStarted++;
                configureMatch(r.id);
                event(t, new Event(r.id, "match_started", "Match started on " + r.map));
            }
            if (t != null) {
                t.map = r.map;
                t.players = r.players;
                t.maxPlayers = r.maxPlayers;
                t.fragLeader = r.fragLeader;
                t.fragLimit = r.fragLimit;
                t.limitReached = r.limitReached;
            }
        }
        for (Iterator<Map.Entry<String, Tally>> it = matches.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Tally> e = it.next();
            Tally t = e.getValue();
            if (!ids.contains(e.getKey()) && t.ended == 0) {
                t.ended = now;
                t.players = 0;
                t.limitReached = false;
                matchesEnded++;
                event(t, new Event(e.getKey(), "match_ended", "Match ended on " + t.map));
            } else if (t.ended != 0 && now - t.ended > ENDED_KEEP_MS) {
                removeMatch(e.getKey());
                it.remove();
            }
        }

        // The events
        int n = 0;
        for (Event e; (e = queue.poll()) != null; ) {
            queued.decrementAndGet();
            n++;
            Tally t = matches.get(e.match);
            if (t != null) {
                count(t, e);
                event(t, e);
            }
        }
        lastSecond = n;
        for (Tally t : matches.values()) {
            while (!t.killTimes.isEmpty() && t.killTimes.peekFirst() < now - 10_000) {
                t.killTimes.removeFirst();
            }
        }
        while (!totals.killTimes.isEmpty() && totals.killTimes.peekFirst() < now - 10_000) {
            totals.killTimes.removeFirst();
        }

        // Written: each tag at most once, and only when it changed
        put("_Info/About", ABOUT, nowDate);
        put("_Info/Enabled", true, nowDate);
        put("_Info/PlayerNames", names, nowDate);
        put("_Info/EventsLastSecond", n, nowDate);
        put("_Info/DroppedEvents", dropped.get(), nowDate);
        int players = 0, running0 = 0;
        boolean limit = false;
        for (Tally t : matches.values()) {
            if (t.ended == 0) {
                running0++;
                players += t.players;
                limit |= t.limitReached;
            }
        }
        Date last = totals.lastTime == 0 ? nowDate : new Date(totals.lastTime);
        put("Totals/MatchesRunning", running0, nowDate);
        put("Totals/PlayersOnline", players, nowDate);
        put("Totals/KillsLast10s", totals.killTimes.size(), nowDate);
        put("Totals/MatchesStarted", matchesStarted, nowDate);
        put("Totals/MatchesEnded", matchesEnded, nowDate);
        put("Totals/Kills", totals.kills, last);
        put("Totals/Deaths", totals.deaths, last);
        put("Totals/Suicides", totals.suicides, last);
        put("Totals/EventSeq", totals.seq, last);
        put("Totals/FragLimitReached", limit, nowDate);
        if (totals.lastTime != 0) {
            put("Totals/LastEvent", totals.lastText, last);
            put("Totals/LastEventTime", last, last);
        } else {
            put("Totals/LastEvent", "", nowDate);
            initial("Totals/LastEventTime", nowDate);
        }
        put("Totals/RecentEvents", dataset(totals.recent, true), last);

        for (Map.Entry<String, Tally> e : matches.entrySet()) {
            String f = "Matches/" + e.getKey() + "/";
            Tally t = e.getValue();
            Date lt = t.lastTime == 0 ? nowDate : new Date(t.lastTime);
            put(f + "Map", t.map, nowDate);
            put(f + "Mode", "deathmatch", nowDate);
            put(f + "Players", t.players, nowDate);
            put(f + "MaxPlayers", t.maxPlayers, nowDate);
            put(f + "KillsLast10s", t.killTimes.size(), nowDate);
            put(f + "FragLeader", t.fragLeader, nowDate);
            put(f + "FragLimit", t.fragLimit, nowDate);
            put(f + "FragLimitReached", t.limitReached, nowDate);
            put(f + "Kills", t.kills, lt);
            put(f + "Deaths", t.deaths, lt);
            put(f + "Suicides", t.suicides, lt);
            put(f + "EventSeq", t.seq, lt);
            put(f + "MatchStarted", new Date(t.started), new Date(t.started));
            if (t.ended != 0) {
                put(f + "MatchEnded", new Date(t.ended), new Date(t.ended));
            } else {
                initial(f + "MatchEnded", nowDate);
            }
            put(f + "LastEvent", t.lastText, lt);
            if (t.lastTime != 0) {
                put(f + "LastEventTime", lt, lt);
            } else {
                initial(f + "LastEventTime", nowDate);
            }
            put(f + "RecentEvents", dataset(t.recent, false), lt);
        }
    }

    /** An event into a match's counters (and the totals). */
    private void count(Tally t, Event e) {
        switch (e.type) {
            case "kill":
                t.kills++;
                totals.kills++;
                t.deaths++;
                totals.deaths++;
                t.killTimes.add(e.time);
                totals.killTimes.add(e.time);
                break;
            case "teamkill":
                t.teamKills++;
                totals.teamKills++;
                t.deaths++;
                totals.deaths++;
                break;
            case "suicide":
                t.suicides++;
                totals.suicides++;
                t.deaths++;
                totals.deaths++;
                break;
            default:
                break;
        }
    }

    /** The event as the last one and in the histories. */
    private void event(Tally t, Event e) {
        for (Tally x : new Tally[] {t, totals}) {
            x.seq++;
            x.lastText = e.text;
            x.lastTime = e.time;
            x.recent.addFirst(e);
            while (x.recent.size() > RECENT_ROWS) {
                x.recent.removeLast();
            }
        }
    }

    private static BasicDataset dataset(ArrayDeque<Event> events, boolean withMatch) {
        int n = events.size();
        Object[] time = new Object[n], match = new Object[n], type = new Object[n], text = new Object[n];
        int i = 0;
        for (Event e : events) {
            time[i] = new Date(e.time);
            match[i] = e.match;
            type[i] = e.type;
            text[i] = e.text;
            i++;
        }
        // column-major
        return withMatch
                ? new BasicDataset(new String[] {"Time", "Match", "Type", "Text"},
                        new Class<?>[] {Date.class, String.class, String.class, String.class}, new Object[][] {time, match, type, text})
                : new BasicDataset(new String[] {"Time", "Type", "Text"},
                        new Class<?>[] {Date.class, String.class, String.class}, new Object[][] {time, type, text});
    }

    private void put(String path, Object value, Date when) {
        Object was = written.get(path);
        boolean same = value instanceof BasicDataset ? written.containsKey(path) && sameDataset((BasicDataset) was, (BasicDataset) value)
                : written.containsKey(path) && Objects.equals(was, value);
        if (same && writtenQuality.get(path) == QualityCode.Good) {
            return;
        }
        provider.updateValue(path, value, QualityCode.Good, when);
        written.put(path, value);
        writtenQuality.put(path, QualityCode.Good);
    }

    /** No value yet (a time before its first event): uncertain, as a project can tell. */
    private void initial(String path, Date when) {
        if (writtenQuality.get(path) == QualityCode.Uncertain_InitialValue) {
            return;
        }
        provider.updateValue(path, null, QualityCode.Uncertain_InitialValue, when);
        written.put(path, null);
        writtenQuality.put(path, QualityCode.Uncertain_InitialValue);
    }

    private static boolean sameDataset(BasicDataset a, BasicDataset b) {
        if (a == null || a.getRowCount() != b.getRowCount() || a.getColumnCount() != b.getColumnCount()) {
            return false;
        }
        // the newest row decides: rows only ever come in at the top
        return a.getRowCount() == 0 || (Objects.equals(a.getValueAt(0, 0), b.getValueAt(0, 0))
                && Objects.equals(a.getValueAt(0, a.getColumnCount() - 1), b.getValueAt(0, b.getColumnCount() - 1)));
    }

    /** Off: the matches' folders go; every other tag stays, Bad (disabled), but _Info's About and Enabled. */
    private void disable(Date now) {
        for (String id : new ArrayList<>(matches.keySet())) {
            removeMatch(id);
        }
        matches.clear();
        for (Map.Entry<String, DataType> e : configured.entrySet()) {
            String path = e.getKey();
            if (path.equals("_Info/About")) {
                provider.updateValue(path, ABOUT, QualityCode.Good, now);
            } else if (path.equals("_Info/Enabled")) {
                provider.updateValue(path, false, QualityCode.Good, now);
            } else {
                provider.updateValue(path, written.get(path), QualityCode.Bad_Disabled, now);
                writtenQuality.put(path, QualityCode.Bad_Disabled);
            }
        }
        logger.info("Half-Life: tags in [{}] set to Bad quality (publishing is off)", PROVIDER);
    }

    // ---------------------------------------------------------------- settings

    private void load() {
        Properties p = new Properties();
        if (settingsFile.isFile()) {
            try (InputStream in = Files.newInputStream(settingsFile.toPath())) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                logger.warn("Half-Life: could not read {}: {}", settingsFile, e.getMessage());
            }
        }
        enabled = Boolean.parseBoolean(p.getProperty("enabled", "false"));
        names = Boolean.parseBoolean(p.getProperty("playerNames", "false"));
        created = Boolean.parseBoolean(p.getProperty("providerCreated", "false"));
    }

    private String save() {
        Properties p = new Properties();
        p.setProperty("enabled", Boolean.toString(enabled));
        p.setProperty("playerNames", Boolean.toString(names));
        p.setProperty("providerCreated", Boolean.toString(created));
        try {
            File tmp = new File(settingsFile.getPath() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
                p.store(out, "Ignition Half-Life: game events as tags in [" + PROVIDER + "] (Admin Settings)");
            }
            Files.move(tmp.toPath(), settingsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return null;
        } catch (IOException e) {
            logger.warn("Half-Life: could not save {}: {}", settingsFile, e.getMessage());
            return "The tag setting couldn't be saved on the gateway; it lasts until the next restart.";
        }
    }
}
