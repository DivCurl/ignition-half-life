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
import com.inductiveautomation.ignition.common.config.BasicBoundPropertySet;
import com.inductiveautomation.ignition.common.config.PropertyValue;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.properties.WellKnownTagProps;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.gateway.tags.managed.ManagedTagProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Date;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Demo build only: the command tags in [GameHalfLife]DemoLink/, the only tags in the provider anyone
 * may write. Each has a write handler with one fixed meaning (trip or clear the Windup Furnace,
 * TIC-101's setpoint, a chat line, restart the map), refuses everything while demo mode is off, takes
 * one command per 2 seconds at most, and leaves its result in LastCommand, LastResult and LastTime.
 * Perspective can't send the
 * game any other console command through them: the chat text is kept to printable characters
 * without the console's separators and quotes, and the map to restart is the one the match itself
 * last reported, checked against a map name's characters.
 */
final class DemoLink {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Demo");
    static final String DOC = "Commands from Perspective to the game and the demo plant.";
    static final long MIN_GAP_MS = 2000;
    static final int CHAT_MAX = 80;
    /** Who a chat line from Perspective is from, in the game's chat area */
    static final String SPEAKER = "PLANT-GW-01";
    private static final java.util.regex.Pattern MAP = java.util.regex.Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private final DemoPlant plant;
    private final Supplier<GameServer> match;
    /** The map a match last reported, or "" */
    private final Function<GameServer, String> mapOf;
    private final BooleanSupplier on;
    private ManagedTagProvider provider;
    private long last;
    private long refused;

    DemoLink(DemoPlant plant, Supplier<GameServer> match, Function<GameServer, String> mapOf, BooleanSupplier on) {
        this.plant = plant;
        this.match = match;
        this.mapOf = mapOf;
        this.on = on;
    }

    void configure(ManagedTagProvider p) {
        provider = p;
        command("TripFurnace", DataType.Boolean);
        command("ClearTrip", DataType.Boolean);
        command("TIC101SP", DataType.Float4);
        command("Chat", DataType.String);
        command("RestartLevel", DataType.Boolean);
        status("LastCommand", DataType.String);
        status("LastResult", DataType.String);
        status("LastTime", DataType.DateTime);
        status("Refused", DataType.Int8);
        Date now = new Date();
        for (String n : new String[] {"TripFurnace", "ClearTrip", "RestartLevel"}) {
            p.updateValue("DemoLink/" + n, false, QualityCode.Good, now);
        }
        p.updateValue("DemoLink/Chat", "", QualityCode.Good, now);
        p.updateValue("DemoLink/TIC101SP", (float) DemoLoop.SP_START, QualityCode.Good, now);
        p.updateValue("DemoLink/LastCommand", "", QualityCode.Good, now);
        p.updateValue("DemoLink/LastResult", "No command yet", QualityCode.Good, now);
        p.updateValue("DemoLink/LastTime", now, QualityCode.Good, now);   // the module's start until a command comes
        p.updateValue("DemoLink/Refused", 0L, QualityCode.Good, now);
    }

    private void command(String name, DataType type) {
        provider.configureTag("DemoLink/" + name, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
        provider.registerWriteHandler("DemoLink/" + name, (TagPath target, Object value) -> write(name, value));
    }

    private void status(String name, DataType type) {
        provider.configureTag("DemoLink/" + name, new BasicBoundPropertySet(new PropertyValue(WellKnownTagProps.DataType, type),
                new PropertyValue(WellKnownTagProps.Documentation, DOC)));
    }

    /** A write to one of the command tags (the tag system's thread). */
    private synchronized QualityCode write(String name, Object value) {
        long now = System.currentTimeMillis();
        if (!on.getAsBoolean()) {
            return refuse(name, "Refused: demo mode is off");
        }
        // A momentary button writes true, then the module sets it back: false is no command
        boolean flag = value instanceof Boolean ? (Boolean) value : value != null && "true".equalsIgnoreCase(value.toString());
        String text = value == null ? "" : value.toString();
        if (isFlag(name) && !flag) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, new Date(now));
            return QualityCode.Good;
        }
        if (now - last < MIN_GAP_MS) {
            return refuse(name, "Refused: one command per 2 seconds");
        }
        String result;
        GameServer g = match.get();
        switch (name) {
            case "TripFurnace":
                result = plant.trip() ? "OK: " + DemoPlant.WINDUP + " overheating" : "Refused: tripped already";
                break;
            case "ClearTrip":
                result = plant.clear() ? "OK: trip cleared, " + DemoPlant.WINDUP + " cools down" : "Refused: nothing to clear";
                break;
            case "TIC101SP": {
                double v;
                try {
                    v = value instanceof Number ? ((Number) value).doubleValue() : Double.parseDouble(text.trim());
                } catch (NumberFormatException e) {
                    v = Double.NaN;
                }
                result = plant.writeSetpoint(v);
                text = result.startsWith("OK") ? String.valueOf(v) : text;
                break;
            }
            case "Chat": {
                String clean = chatText(text);
                if (clean.isEmpty()) {
                    result = "Refused: nothing to send";
                } else if (g == null) {
                    result = "Refused: no match running";
                } else {
                    // patch 15's ign_say: the line in every player's chat area, as the speaker's
                    g.command("ign_say " + SPEAKER + ": " + clean);
                    result = "OK: sent to the match";
                }
                break;
            }
            case "RestartLevel": {
                String map = g == null ? "" : mapOf.apply(g);
                if (g == null) {
                    result = "Refused: no match running";
                } else if (map == null || !MAP.matcher(map).matches()) {
                    result = "Refused: the match hasn't said its map yet";
                } else {
                    g.command("changelevel " + map);   // the same map again: everyone respawns, frags from 0
                    result = "OK: " + map + " restarts";
                }
                break;
            }
            default:
                return QualityCode.Bad_AccessDenied;
        }
        last = now;
        Date when = new Date(now);
        if (isFlag(name)) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, when);   // momentary
        } else if (name.equals("TIC101SP")) {
            provider.updateValue("DemoLink/" + name, (float) parse(text), QualityCode.Good, when);
        } else {
            provider.updateValue("DemoLink/" + name, chatText(text), QualityCode.Good, when);
        }
        String shown = name + (isFlag(name) ? " = true" : name.equals("TIC101SP") ? " = " + text.trim() : " = \"" + chatText(text) + "\"");
        provider.updateValue("DemoLink/LastCommand", shown, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastResult", result, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastTime", when, QualityCode.Good, when);
        logger.info("Half-Life demo: DemoLink/{}: {}", name, result);
        return result.startsWith("OK") ? QualityCode.Good : QualityCode.Bad_AccessDenied;
    }

    private QualityCode refuse(String name, String why) {
        refused++;
        Date when = new Date();
        provider.updateValue("DemoLink/LastCommand", name, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastResult", why, QualityCode.Good, when);
        provider.updateValue("DemoLink/LastTime", when, QualityCode.Good, when);
        provider.updateValue("DemoLink/Refused", refused, QualityCode.Good, when);
        if (isFlag(name)) {
            provider.updateValue("DemoLink/" + name, false, QualityCode.Good, when);
        }
        return QualityCode.Bad_AccessDenied;
    }

    private static boolean isFlag(String name) {
        return !name.equals("Chat") && !name.equals("TIC101SP");
    }

    private static double parse(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return DemoLoop.SP_START;
        }
    }

    /**
     * A chat line the server's console can only print: printable ASCII, without what the console
     * reads as a command separator or quoting (; " \ and line breaks) a cvar's value ($), or what the
     * game's chat would read as a format or a translation key (% #), at most 80 characters. "hi; quit"
     * becomes "hi quit".
     */
    static String chatText(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < CHAT_MAX; i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7e || c == ';' || c == '"' || c == '\\' || c == '$' || c == '%' || c == '#') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().replaceAll(" {2,}", " ").trim();
    }
}
