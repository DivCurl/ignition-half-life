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

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MatchEventsTest {

    private static final String MATCH = "0123abcd", ADDRESS = "10.0.0.7:27005";
    private static final String FOLDER = "0123456789abcdef0123456789abcdef";

    private static void log(String text) {
        MatchEvents.accept("[match " + MATCH + "] L 12/02/2026 - 10:00:00: " + text);
    }

    private static void join(int userid) {
        log("\"Mike<" + userid + "><" + (userid - 1) + "><>\" connected, address \"" + ADDRESS + "\"");
        log("\"Mike<" + userid + "><STEAM_ID_LAN><" + userid + ">\" entered the game");
    }

    @Test
    public void aReloadFromTheSameAddressDoesNotCountTimeTwice() throws Exception {
        Path root = Files.createTempDirectory("hl-events");
        Path dir = Files.createDirectory(root.resolve(FOLDER));
        Files.writeString(dir.resolve(Players.INFO), "name=Mike\n");
        Stats stats = new Stats(root, () -> { });
        // No running list: the tick leaves the match alone
        MatchEvents events = new MatchEvents(stats, () -> {
            throw new IllegalStateException("no games in this test");
        });
        long t0 = System.currentTimeMillis();
        events.linked(MATCH, ADDRESS, FOLDER, "Mike");
        log("Started map \"crossfire\" (CRC \"0\")");
        join(1);
        Thread.sleep(1300);
        join(2);   // the page reloaded: the engine reuses the client, with a new userid and no "disconnected"
        Thread.sleep(1300);
        join(3);
        Thread.sleep(1300);
        log("\"Mike<3><STEAM_ID_LAN><3>\" killed \"Bot<9><BOT><9>\" with \"crowbar\"");
        events.close();
        long elapsed = (System.currentTimeMillis() - t0) / 1000;
        stats.close();
        Stats.Record r = new Stats(root, () -> { }).read(FOLDER);
        long seconds = r.totals.get(Stats.Counts.SECONDS);
        assertTrue("time played " + seconds + " s in " + elapsed + " s", seconds >= 3 && seconds <= elapsed);
        assertEquals(1, r.totals.get(Stats.Counts.MATCHES));
        assertEquals(1, r.totals.get(Stats.Counts.KILLS));
    }
}
