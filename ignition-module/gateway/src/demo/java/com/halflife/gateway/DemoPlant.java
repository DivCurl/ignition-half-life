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

import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Demo build only: the demo plant in [GameHalfLife]DemoPlant/. The Lead Smelter is a temperature
 * loop, TIC-101 ({@link DemoLoop}), with the featured player as its final control element, stepped
 * four times a second; the Windup Furnace (four zones), the Cardio Fans, the Stride Pump, Footwork
 * Flow, the Ammo Vat, the Blood Bank, the valves, the line's state and its KPIs once a second.
 * What each value does comes from the featured player's game ({@link DemoDrive}, where every
 * binding is); this class makes the tags, writes what changed, keeps TIC-101's last two minutes and
 * ten minutes of a few values as datasets for the dashboard's trend and sparklines (so the demo
 * needs no historian), and runs the manual trip on top: {@link #trip} ramps the Windup Furnace's
 * Zone 3 past its high limit over 20 s, holds it two minutes and lets it fall back over 30 s. The
 * alarms on these tags are real Ignition alarms (DemoExtension applies them). Nothing here reads or
 * writes anything but the module's own provider.
 */
final class DemoPlant {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Demo");
    static final String DOC = "The demo plant, run by the featured player's game.";
    static final String ABOUT = DOC;
    static final String SMELTER = "Lead Smelter", WINDUP = "Windup Furnace";
    static final double SP = 72.0, HI = 76.0, TRIP_PEAK = 78.6;
    static final long RAMP_MS = 20_000, HOLD_MS = 120_000, FALL_MS = 30_000;
    static final int HISTORY_ROWS = 120;
    static final long HISTORY_STEP_MS = 5_000;
    static final long TICK_MS = 250;
    private static final String TIC = DemoDrive.TIC;
    /** The values kept as history datasets */
    private static final String[][] HISTORIES = {
            {"WindupFurnace/Zone3/Temp", "WindupFurnace/Zone3/History"},
            {"Kpi/FragsShipped", "Kpi/FragsShippedHistory"}, {"Kpi/ManDowns", "Kpi/ManDownsHistory"}};

    private final DemoDrive drive;
    private final DemoLoop loop = new DemoLoop(t -> logger.info("Half-Life demo: {}", t));
    private final Map<String, ArrayDeque<Object[]>> history = new HashMap<>();
    private final Map<String, Object> written = new HashMap<>();
    private ManagedTagProvider provider;
    private long nextHistory, nextSecond, lastTick;
    private boolean loopWritten;
    /** The manual trip: when it started (0: none) and when it was cleared (the fall starts then) */
    private volatile long tripStart, tripFall;
    private double tripFrom;
    private double zone3 = SP;
    private String lineState = "Waiting for a player";
    private boolean manDown;

    DemoPlant(DemoDrive drive) {
        this.drive = drive;
    }

    /** The tags, made in the provider (every start: the provider keeps no tags of its own). */
    synchronized void configure(ManagedTagProvider p) {
        provider = p;
        Map<String, Object> first = drive.step(System.currentTimeMillis());
        for (Map.Entry<String, Object> e : first.entrySet()) {
            Object v = e.getValue();
            tag(e.getKey(), v instanceof Boolean ? DataType.Boolean : v instanceof String ? DataType.String : DataType.Float4);
        }
        tag("WindupFurnace/Zone3/SP", DataType.Float4);
        tag("WindupFurnace/Zone3/HiLimit", DataType.Float4);
        tag("LeadSmelter/TriggerValve/Open", DataType.Float4);
        for (String k : new String[] {"PV", "SP", "HiLimit", "Band", "Out", "PidOut", "PidRate", "Iae", "IaePid", "InTol", "InTolPid"}) {
            tag(TIC + k, DataType.Float4);
        }
        tag(TIC + "Mode", DataType.String);
        tag(TIC + "Windup", DataType.Boolean);
        tag(TIC + "NextStepIn", DataType.Int4);
        tag(TIC + "History", DataType.DataSet);
        for (String[] h : HISTORIES) {
            tag(h[1], DataType.DataSet);
        }
        tag("Trip/Active", DataType.Boolean);
        tag("Trip/Ends", DataType.DateTime);
        tag("_Info/About", DataType.String);
        // History starts flat at the plant's resting values (it fills as the game goes on)
        long now = System.currentTimeMillis();
        long t = now - (HISTORY_ROWS - 1) * HISTORY_STEP_MS;
        for (int i = 0; i < HISTORY_ROWS; i++, t += HISTORY_STEP_MS) {
            record(first, t);
        }
        nextHistory = now + HISTORY_STEP_MS;
    }

    private void tag(String path, DataType type) {
        String driver = DemoDrive.BINDINGS.get(path);
        provider.configureTag("DemoPlant/" + path, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, driver == null ? DOC : driver)));
    }

    private void record(Map<String, Object> v, long t) {
        for (String[] h : HISTORIES) {
            Object x = v.get(h[0]);
            ArrayDeque<Object[]> q = history.computeIfAbsent(h[1], k -> new ArrayDeque<>());
            q.addLast(new Object[] {new Date(t), x instanceof Number ? round(((Number) x).doubleValue(), 2) : 0.0});
            while (q.size() > HISTORY_ROWS) {
                q.removeFirst();
            }
        }
    }

    // ---------------------------------------------------------------- the manual trip and the setpoint

    /** Starts the manual trip (one at a time). False when one is running already. */
    synchronized boolean trip() {
        if (tripStart != 0) {
            return false;
        }
        tripFrom = zone3;
        tripStart = System.currentTimeMillis();
        tripFall = tripStart + RAMP_MS + HOLD_MS;
        return true;
    }

    /** Ends the manual trip early: the value falls back from now. False when none is running. */
    synchronized boolean clear() {
        long now = System.currentTimeMillis();
        if (tripStart == 0 || now >= tripFall) {
            return false;
        }
        tripFall = now;
        return true;
    }

    /** The manual trip's end (the value back at its setpoint), 0 when none runs. */
    long tripEnds() {
        return tripStart == 0 ? 0 : tripFall + FALL_MS;
    }

    /** TIC-101's setpoint from the dashboard (DemoLink): the result for the command's log. */
    synchronized String writeSetpoint(double v) {
        String r = loop.writeSp(v, System.currentTimeMillis());
        put(TIC + "SP", (float) loop.sp(), new Date());
        return r;
    }

    // ---------------------------------------------------------------- four times a second

    /** Every 250 ms: TIC-101 follows the player's fire a step; once a second the rest of the plant. */
    synchronized void tick() {
        ManagedTagProvider p = provider;
        if (p == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Date when = new Date(now);
        double dt = lastTick == 0 ? TICK_MS / 1000.0 : Math.max(0.05, Math.min(1.0, (now - lastTick) / 1000.0));
        lastTick = now;
        DemoDrive.LoopInput in = drive.loopInput();
        if (loop.step(now, dt, in.damage, in.present, in.canFire, in.reloading)) {
            loopWritten = false;
        }
        put("LeadSmelter/TriggerValve/Open", (float) drive.triggerValve(now), when);
        put(TIC + "PV", (float) round(loop.pv(), 1), when);
        put(TIC + "SP", (float) loop.sp(), when);
        put(TIC + "HiLimit", (float) DemoLoop.HI, when);
        put(TIC + "Band", (float) DemoLoop.BAND, when);
        put(TIC + "Out", (float) Math.round(loop.out()), when);
        put(TIC + "PidOut", (float) Math.round(loop.pid()), when);
        put(TIC + "PidRate", (float) Math.round(loop.pid() * 3), when);   // 100 % is 300 pistol rounds a minute
        put(TIC + "Mode", loop.mode(), when);
        put(TIC + "Windup", loop.windup(), when);
        put(TIC + "NextStepIn", (int) loop.nextStepIn(now), when);
        if (!loopWritten) {
            p.updateValue("DemoPlant/" + TIC + "History", loopHistory(), QualityCode.Good, when);
            loopWritten = true;
        }
        if (now < nextSecond) {
            return;
        }
        nextSecond = now + 1000;
        second(p, now, when);
    }

    /** Once a second: the plant's values from the game, the manual trip on top, written when they changed. */
    private void second(ManagedTagProvider p, long now, Date when) {
        Map<String, Object> v = drive.step(now);
        // The manual trip overrides the Windup Furnace's Zone 3: up over 20 s, held, then down over
        // 30 s to the game's value
        String path = "WindupFurnace/Zone3/Temp";
        double game = ((Number) v.get(path)).doubleValue();
        double z3 = game;
        if (tripStart != 0) {
            if (now < tripStart + RAMP_MS && now < tripFall) {
                z3 = tripFrom + (TRIP_PEAK - tripFrom) * ((now - tripStart) / (double) RAMP_MS);
            } else if (now < tripFall) {
                z3 = TRIP_PEAK + Math.random() * 0.16 - 0.08;
            } else if (now < tripFall + FALL_MS) {
                double f = (now - tripFall) / (double) FALL_MS;
                z3 = Math.max(game, TRIP_PEAK + (game - TRIP_PEAK) * f);
            } else {
                tripStart = 0;
                tripFall = 0;
            }
            v.put(path, (float) round(z3, 2));
        }
        zone3 = z3;
        lineState = String.valueOf(v.get("Line/State"));
        manDown = Boolean.TRUE.equals(v.get("Line/ManDown"));
        for (Map.Entry<String, Object> e : v.entrySet()) {
            put(e.getKey(), e.getValue(), when);
        }
        put("WindupFurnace/Zone3/SP", (float) SP, when);
        put("WindupFurnace/Zone3/HiLimit", (float) HI, when);
        double[] s = loop.scores();
        put(TIC + "Iae", (float) Math.round(s[0]), when);
        put(TIC + "IaePid", (float) Math.round(s[1]), when);
        put(TIC + "InTol", (float) Math.round(s[2]), when);
        put(TIC + "InTolPid", (float) Math.round(s[3]), when);
        put("Trip/Active", tripStart != 0, when);
        put("Trip/Ends", tripStart == 0 ? null : new Date(tripEnds()), when);
        put("_Info/About", ABOUT, when);
        boolean due = now >= nextHistory;
        if (due) {
            nextHistory += HISTORY_STEP_MS;
            if (nextHistory < now) {
                nextHistory = now + HISTORY_STEP_MS;
            }
            record(v, now);
        }
        if (due || !written.containsKey("_history")) {
            for (Map.Entry<String, ArrayDeque<Object[]>> e : history.entrySet()) {
                p.updateValue("DemoPlant/" + e.getKey(), dataset(e.getValue()), QualityCode.Good, when);
            }
            written.put("_history", true);
        }
    }

    /** TIC-101's last two minutes, a row a second: PV, SP, the band's bottom and width, OUT (to 100). */
    private BasicDataset loopHistory() {
        ArrayDeque<Object[]> rows = loop.history();
        int n = rows.size();
        Object[][] cols = new Object[6][n];
        int i = 0;
        for (Object[] r : rows) {
            for (int c = 0; c < 6; c++) {
                cols[c][i] = r[c];
            }
            i++;
        }
        return new BasicDataset(new String[] {"t_stamp", "PV", "SP", "BandLo", "BandW", "OUT"},
                new Class<?>[] {Date.class, Double.class, Double.class, Double.class, Double.class, Double.class}, cols);
    }

    private void put(String path, Object value, Date when) {
        if (provider == null || written.containsKey(path) && Objects.equals(written.get(path), value)) {
            return;
        }
        provider.updateValue("DemoPlant/" + path, value, QualityCode.Good, when);
        written.put(path, value);
    }

    private static BasicDataset dataset(ArrayDeque<Object[]> rows) {
        int n = rows.size();
        Object[] t = new Object[n], v = new Object[n];
        int i = 0;
        for (Object[] r : rows) {
            t[i] = r[0];
            v[i] = r[1];
            i++;
        }
        return new BasicDataset(new String[] {"t_stamp", "value"}, new Class<?>[] {Date.class, Double.class}, new Object[][] {t, v});
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    /**
     * For the play page's mirror: TIC-101 as its faceplate shows it (PV, SP, the band and the High
     * limit, OUT, the PID's figure, WINDUP, the scores), the Windup Furnace's Zone 3, the manual trip
     * and the line's state.
     */
    synchronized String mirrorJson() {
        long now = System.currentTimeMillis();
        double[] s = loop.scores();
        long ends = tripEnds();
        return String.format(Locale.ROOT, "{\"tag\":\"[" + GameTags.PROVIDER + "]DemoPlant/" + TIC + "PV\",\"loop\":\"TIC-101\",\"name\":%s,"
                        + "\"mode\":%s,\"pv\":%.1f,\"sp\":%.1f,\"hi\":%.1f,\"band\":%.1f,\"out\":%.0f,\"pid\":%.0f,\"pidRate\":%.0f,\"windup\":%b,"
                        + "\"iae\":%.0f,\"iaePid\":%.0f,\"inTol\":%.0f,\"inTolPid\":%.0f,\"nextStepIn\":%d,\"windupZ3\":%.1f,"
                        + "\"trip\":%b,\"tripEndsInS\":%d,\"line\":%s,\"manDown\":%b}",
                Json.string(SMELTER), Json.string(loop.mode()), loop.pv(), loop.sp(), DemoLoop.HI, DemoLoop.BAND, loop.out(), loop.pid(),
                loop.pid() * 3, loop.windup(), s[0], s[1], s[2], s[3], loop.nextStepIn(now), zone3, tripStart != 0,
                ends == 0 ? 0 : Math.max(0, (ends - now) / 1000), Json.string(lineState), manDown);
    }
}
