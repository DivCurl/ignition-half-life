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

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Demo build only: how the featured player's game runs the demo plant. Every binding of game to
 * plant is in this class, and nowhere else, and each device is named for what it follows: the
 * Stride Pump and the Cardio Fans run while the player moves, Footwork Flow is their speed, the
 * Ammo Vat the magazine in hand, the Blood Bank their health; the Lead Smelter is TIC-101's process,
 * heated by each shot they fire ({@link DemoLoop}: the player is the loop's final control element,
 * the Trigger Valve TV-101 open while they fire), and the Windup Furnace integrates the damage they
 * take (its Pain Valve open while they're hurt). {@link #BINDINGS} says what drives each plant tag
 * (it becomes the tag's documentation, which the dashboard's tooltips show), {@link #step} turns the
 * player's state into the plant's values once a second, and {@link #loopInput} hands the loop the
 * player's fire four times a second. {@link DemoPlant} only writes what this computes (and runs the
 * loop and the manual trip).
 * <p>
 * Inputs come from {@link DemoFeatured}: a sample of the featured player 5 times a second
 * ({@link #sample}), nobody featured ({@link #none}), the cause of the player's death ({@link
 * #cause}) and a new map ({@link #newMap}). With nobody featured the plant idles: everything
 * stopped, levels steady, TIC-101 in AUTO, "Waiting for a player".
 */
final class DemoDrive {

    // ---------------------------------------------------------------- the bindings

    /** The furnaces' folders: the Lead Smelter (the shots fired, TIC-101) and the Windup Furnace (the damage taken) */
    static final String[] FURNACES = {"LeadSmelter", "WindupFurnace"};
    /** TIC-101's folder */
    static final String TIC = "LeadSmelter/TIC101/";

    /** Plant tag (under DemoPlant/) -> what drives it, for its documentation and the dashboard's tooltips */
    static final Map<String, String> BINDINGS = new LinkedHashMap<>();

    static {
        BINDINGS.put("StridePump/Running", "Runs while the player moves");
        for (String f : FURNACES) {
            BINDINGS.put(f + "/CardioFan/Running", "Runs while the player moves, and runs down 3 s after they stop");
            BINDINGS.put(f + "/CardioFan/Speed", "Full while the player moves, down to a stop over 3 s after");
            BINDINGS.put(f + "/CardioFan/Amps", "The player's speed");
            BINDINGS.put(f + "/CardioFan/Load", "The player's speed");
        }
        BINDINGS.put("FootworkFlow/Rate", "The player's speed, in map units a second");
        BINDINGS.put("AmmoVat/Level", "The magazine in hand: drains as the player fires, refills on reload");
        BINDINGS.put("BloodBank/Level", "The player's health");
        BINDINGS.put("LeadSmelter/TriggerValve/Open", "TV-101, TIC-101's final control element: open while the player fires");
        BINDINGS.put("WindupFurnace/PainValve/Open", "Open while the player takes damage");
        BINDINGS.put(TIC + "PV", "TT-101: heated by each shot the player fires, by its weapon's damage (a 9mm round is one,"
                + " a .357 five); it cools on its own");
        BINDINGS.put(TIC + "SP", "From the dashboard's stepper, 64 to 74 °C; left alone for 2 minutes, it steps on its own every 45 s");
        BINDINGS.put(TIC + "Out", "The player's rate of fire: 100 % is 300 pistol rounds a minute; 0 while reloading");
        BINDINGS.put(TIC + "PidOut", "What AUTO would output now (PI: Kc 4.6 %/°C, Ti 9 s)");
        BINDINGS.put(TIC + "PidRate", "What AUTO would output now, in pistol rounds a minute");
        BINDINGS.put(TIC + "Mode", "MAN: PLAYER while a player is featured (their fire is the output), AUTO without one");
        BINDINGS.put(TIC + "Windup", "Lit while the player reloads: the output is stuck at 0 while the controller asks for more");
        BINDINGS.put(TIC + "Iae", "|SP - PV| integrated over the last 2 minutes: the player's");
        BINDINGS.put(TIC + "IaePid", "|SP - PV| integrated over the last 2 minutes: the PID's, on its own furnace");
        BINDINGS.put(TIC + "InTol", "Time within ±2 °C of SP over the last 2 minutes: the player's");
        BINDINGS.put(TIC + "InTolPid", "Time within ±2 °C of SP over the last 2 minutes: the PID's");
        for (int z = 1; z <= 4; z++) {
            BINDINGS.put("WindupFurnace/Zone" + z + "/Temp", "Damage taken, integrated. Mind the windup.");
        }
        BINDINGS.put("Kpi/FragsShipped", "Frags on this map");
        BINDINGS.put("Kpi/ManDowns", "Deaths on this map");
        BINDINGS.put("Line/State", "The player's life: a death trips the line, a respawn starts it up");
        BINDINGS.put("Line/ManDown", "From the player's death until the respawn");
        BINDINGS.put("Line/DownCause", "How the player died (the weapon, never a name)");
    }

    // ---------------------------------------------------------------- the numbers

    static final double SPEED_MOVING = 30;         // map units a second: moving at all
    static final double SPEED_FULL = 270;          // running speed: the game data's server.cfg sets sv_maxspeed 270 (320 without it)
    static final long FAN_RUNDOWN_MS = 3000;
    static final long FIRING_MS = 1200;            // a shot keeps the Trigger Valve open this long
    static final long HURT_MS = 1200;              // a hit keeps the Pain Valve open this long
    static final double HEAT_PER_DAMAGE = 0.035;   // °C a point of damage taken adds to the Windup Furnace's Zone 3
    static final double COOL_PER_S = 0.05;         // the share of the gap to the setpoint closed each second
    static final double[] ZONE_SHARE = {0.15, 0.45, 1.0, 0.45};
    static final long STARTUP_FANS_MS = 1000, STARTUP_HEAT_MS = 2000, STARTUP_DONE_MS = 3000;
    /** How long a new map waits for the featured player before the line says nobody is there */
    static final long NEW_MAP_GRACE_MS = 10_000;

    /** The Windup Furnace's zones' setpoints (Zone 3: DemoPlant.SP) */
    static final double[] ZONE_SP = {65.1, 70.2, DemoPlant.SP, 67.0};

    /** A magazine's size by weapon (the game's class name without "weapon_"); the rest count their reserve */
    private static final Map<String, Integer> CLIP = Map.of("9mmhandgun", 17, "glock", 17, "357", 6, "python", 6,
            "9mmar", 50, "mp5", 50, "shotgun", 8, "crossbow", 5, "rpg", 1);
    private static final Map<String, Integer> RESERVE = Map.of("gauss", 100, "egon", 100, "hornetgun", 8,
            "handgrenade", 10, "satchel", 5, "tripmine", 5, "snark", 15);
    /** A shot's damage by weapon, as the game's multiplayer defaults have it (a shotgun shell's pellets together) */
    private static final Map<String, Integer> DAMAGE = Map.ofEntries(Map.entry("9mmhandgun", 8), Map.entry("glock", 8),
            Map.entry("357", 40), Map.entry("python", 40), Map.entry("9mmar", 5), Map.entry("mp5", 5), Map.entry("shotgun", 20),
            Map.entry("crossbow", 120), Map.entry("rpg", 100), Map.entry("gauss", 20), Map.entry("egon", 12), Map.entry("hornetgun", 7),
            Map.entry("handgrenade", 100), Map.entry("satchel", 150), Map.entry("tripmine", 150), Map.entry("snark", 10));

    /** One look at the featured player. */
    static final class Sample {
        int userid, health, armor, frags, deaths, clip, reserve;
        boolean alive, reloading;
        String weapon = "";
        double speed;
        /** The level's clock (seconds in the map): it goes back when the map restarts */
        double mapTime;
    }

    /** What TIC-101 gets from the game each step: the fire since the last one, and whether the player could fire. */
    static final class LoopInput {
        double damage;
        boolean present, canFire, reloading;
    }

    enum Line { WAITING, STARTING, RUNNING, DOWN, NEW_MAP, MAP_OVER }

    // ---------------------------------------------------------------- state (guarded by this)

    private final Random random = new Random();
    private Sample last;
    private Line line = Line.WAITING;
    private long lineSince = System.currentTimeMillis();
    private String cause = "";
    private long lastMoving, lastShot, lastHurt;
    private double damageThisSecond, loopDamage;
    private double speedEma;
    // The plant as it is (held steady while idle)
    private final double[] temp = new double[4];
    private double ammo = 65, blood = 100;
    private int frags, deaths;

    DemoDrive() {
        System.arraycopy(ZONE_SP, 0, temp, 0, 4);
    }

    // ---------------------------------------------------------------- inputs

    /** The featured player now (5 times a second, a match's thread). */
    synchronized void sample(Sample s) {
        long now = System.currentTimeMillis();
        Sample p = last;
        last = s;
        if (line == Line.MAP_OVER) {   // the map's limit reached: idle until the next map
            return;
        }
        if (p != null && p.userid == s.userid && s.mapTime < p.mapTime - 2) {
            p = null;   // the level's clock went back: the map restarted, so nothing to compare with
            line = Line.NEW_MAP;
        }
        if (p == null || p.userid != s.userid) {   // a new player featured, or a new map: nothing to compare with
            if (s.alive) {
                line = Line.STARTING;
                cause = "";
            } else if (line != Line.NEW_MAP) {
                line = Line.WAITING;   // not a death we saw: the line waits for them to spawn
            }
            lineSince = now;
            return;
        }
        // Life: a death (the game counted it) is an emergency stop, a respawn starts the line up;
        // gone from play without a death (a spectator, a map changing) only idles it
        if (p.alive && !s.alive) {
            line = s.deaths > p.deaths ? Line.DOWN : Line.WAITING;
            lineSince = now;
        } else if (!p.alive && s.alive || s.alive && (line == Line.WAITING || line == Line.NEW_MAP)) {
            line = Line.STARTING;
            lineSince = now;
            cause = "";
        }
        if (!s.alive) {
            return;
        }
        // Shots: the magazine going down (not a reload, not a weapon change); a weapon without one,
        // its reserve. Each shot's damage heats the Lead Smelter (TIC-101)
        if (p.alive && p.weapon.equals(s.weapon)) {
            int fired = s.clip >= 0 && p.clip >= 0 ? p.clip - s.clip : s.clip < 0 && p.clip < 0 ? p.reserve - s.reserve : 0;
            if (fired > 0 && fired <= 50) {
                loopDamage += fired * DAMAGE.getOrDefault(s.weapon.toLowerCase(Locale.ROOT), 8);
                lastShot = now;
            }
            int hurt = (p.health + p.armor) - (s.health + s.armor);
            if (hurt > 0 && hurt <= 500) {
                damageThisSecond += hurt;
                lastHurt = now;
            }
        }
        if (s.speed > SPEED_MOVING) {
            lastMoving = now;
        }
    }

    /** Nobody featured (no match, or nobody in it). */
    synchronized void none() {
        last = null;
        if (line == Line.NEW_MAP && System.currentTimeMillis() - lineSince < NEW_MAP_GRACE_MS) {
            return;   // a map loading lists nobody for a moment: the player is on their way back
        }
        if (line != Line.WAITING && line != Line.MAP_OVER) {
            line = Line.WAITING;
            lineSince = System.currentTimeMillis();
        }
    }

    /** How the featured player died, from the match's log ("killed by a player with crossbow"). */
    synchronized void cause(String text) {
        cause = text;
    }

    /** The map's frag or time limit reached (the intermission): the line idles until the next map. */
    synchronized void mapOver() {
        if (line != Line.MAP_OVER) {
            line = Line.MAP_OVER;
            lineSince = System.currentTimeMillis();
        }
    }

    /** A new map (or the same one restarted): the line idles until the player is in it. */
    synchronized void newMap() {
        line = Line.NEW_MAP;
        lineSince = System.currentTimeMillis();
        last = null;
    }

    // ---------------------------------------------------------------- TIC-101, four times a second

    /** The player's fire since the last call (each round's damage), and whether they could fire and are reloading. */
    synchronized LoopInput loopInput() {
        LoopInput in = new LoopInput();
        Sample s = last;
        boolean on = line == Line.STARTING || line == Line.RUNNING;
        // A new map keeps the loop in MAN (the player is on their way back): nobody fires meanwhile,
        // and the smelter doesn't jump to the twin's temperature for the moment the map takes
        in.present = s != null || line == Line.NEW_MAP;
        in.canFire = s != null && s.alive && on;
        in.reloading = in.canFire && s.reloading;
        in.damage = in.canFire ? loopDamage : 0;
        loopDamage = 0;
        return in;
    }

    /** TV-101's opening (%): open while the player fires. */
    synchronized double triggerValve(long now) {
        boolean on = line == Line.STARTING || line == Line.RUNNING;
        return on && now - lastShot < FIRING_MS ? 85 : 0;
    }

    // ---------------------------------------------------------------- the plant, once a second

    /** The plant's values (paths under DemoPlant/) for this second, but TIC-101's (DemoPlant runs the loop). */
    synchronized Map<String, Object> step(long now) {
        Sample s = last;
        if (line == Line.STARTING && now - lineSince >= STARTUP_DONE_MS) {
            line = Line.RUNNING;
            lineSince = now;
        }
        boolean on = line == Line.STARTING || line == Line.RUNNING;
        long sinceStart = line == Line.STARTING ? now - lineSince : Long.MAX_VALUE;
        double speed = on && s != null ? s.speed : 0;
        speedEma += (speed - speedEma) * 0.5;
        if (speedEma < 1) {
            speedEma = 0;
        }
        double frac = Math.min(1.1, speedEma / SPEED_FULL);
        boolean moving = on && s != null && s.speed > SPEED_MOVING;
        boolean fans = on && sinceStart >= STARTUP_FANS_MS && now - lastMoving < FAN_RUNDOWN_MS + 200;
        boolean hurt = on && now - lastHurt < HURT_MS;
        // The fans' speed: full while the player moves, down to a stop over the run-down
        long still = now - lastMoving;
        double fanSpeed = !fans ? 0 : still <= 200 ? 100 : Math.max(0, 100.0 * (1 - (still - 200) / (double) FAN_RUNDOWN_MS));
        boolean heat = on && sinceStart >= STARTUP_HEAT_MS;

        // The Windup Furnace: damage taken heats it, it cools back to its setpoints
        double in = heat ? damageThisSecond * HEAT_PER_DAMAGE : 0;
        for (int z = 0; z < 4; z++) {
            double t = temp[z];
            t += in * ZONE_SHARE[z];
            t += (ZONE_SP[z] - t) * COOL_PER_S;
            if (on) {
                t += random.nextGaussian() * 0.04;
            }
            temp[z] = Math.max(40, Math.min(95, t));
        }
        damageThisSecond = 0;
        // The Ammo Vat: the magazine; the Blood Bank: health, drained by a death. Held where they are
        // while the line idles
        if (s != null && s.alive) {
            Double m = magazineLevel(s);
            if (m != null) {
                ammo = m;
            }
            blood = Math.max(0, Math.min(100, s.health));
        } else if (line == Line.DOWN) {
            blood = 0;
        }

        Map<String, Object> v = new LinkedHashMap<>();
        for (int z = 0; z < 4; z++) {
            v.put("WindupFurnace/Zone" + (z + 1) + "/Temp", (float) round(temp[z], 2));
        }
        for (String f : FURNACES) {
            v.put(f + "/CardioFan/Running", fans);
            v.put(f + "/CardioFan/Speed", (float) Math.round(fanSpeed));
            v.put(f + "/CardioFan/Amps", (float) round(fans ? 30 + 12 * frac + random.nextGaussian() * 0.2 : 0, 1));
            v.put(f + "/CardioFan/Load", (float) round(fans ? 55 + 35 * frac : 0, 0));
        }
        v.put("StridePump/Running", moving);
        v.put("FootworkFlow/Rate", (float) Math.round(on ? speedEma : 0));
        v.put("BloodBank/Level", (float) round(blood, 1));
        v.put("AmmoVat/Level", (float) round(ammo, 1));
        v.put("WindupFurnace/PainValve/Open", (float) (hurt ? 80 : 0));
        v.put("Kpi/FragsShipped", (float) (s == null ? frags : (frags = Math.max(0, s.frags))));
        v.put("Kpi/ManDowns", (float) (s == null ? deaths : (deaths = s.deaths)));
        v.put("Line/State", state());
        // How before whether: the Man Down toast's script reads the cause when ManDown changes
        v.put("Line/DownCause", line == Line.DOWN ? (cause.isEmpty() ? "Man down" : cause) : "");
        v.put("Line/ManDown", line == Line.DOWN);
        return v;
    }

    /** The line's state in words, for the dashboard and the play page's mirror. */
    synchronized String state() {
        switch (line) {
            case STARTING:
                return "Starting up";
            case RUNNING:
                return "Running";
            case DOWN:
                return "Tripped: man down";
            case NEW_MAP:
                return "Idle: new map";
            case MAP_OVER:
                return "Idle: map over";
            default:
                return "Waiting for a player";
        }
    }

    /** The magazine's fill in percent, or null for a weapon without ammo (the crowbar): the Ammo Vat holds. */
    private static Double magazineLevel(Sample s) {
        String w = s.weapon.toLowerCase(Locale.ROOT);
        Integer c = CLIP.get(w);
        if (c != null && s.clip >= 0) {
            return Math.min(100.0, s.clip * 100.0 / c);
        }
        Integer r = RESERVE.get(w);
        if (r != null) {
            return Math.min(100.0, s.reserve * 100.0 / r);
        }
        return null;
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }
}
