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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StatsTest {

    private static String folder(int i) {
        return String.format("%032x", i + 1);
    }

    private static List<String> names(List<String[]> board) {
        List<String> out = new ArrayList<>();
        for (String[] row : board) {
            out.add(row[1]);
        }
        return out;
    }

    @Test
    public void aLeaderboardToggleChangesOneRowWithoutReadingEveryFolder() throws Exception {
        Path root = Files.createTempDirectory("hl-stats");
        AtomicInteger writes = new AtomicInteger();
        Stats stats = new Stats(root, writes::incrementAndGet);
        for (int i = 0; i < 12; i++) {   // P0 has the most kills, P11 the fewest
            Path dir = Files.createDirectory(root.resolve(folder(i)));
            Files.writeString(dir.resolve(Players.INFO), "name=P" + i + "\n");
            Files.writeString(dir.resolve(Stats.FILE), "kills=" + (100 - i) + "\ndeaths=1\nmatches=1\nleaderboard=true\n");
        }
        Path late = Files.createDirectory(root.resolve(folder(20)));
        Files.writeString(late.resolve(Players.INFO), "name=Late\n");
        Files.writeString(late.resolve(Stats.FILE), "kills=500\nmatches=1\nleaderboard=false\n");

        List<String[]> board = stats.leaderboard();
        assertEquals(Stats.TOP, board.size());
        assertEquals("P0", board.get(0)[1]);
        assertFalse(names(board).contains("P10"));

        // A player read before (P3) loses their file: a rescan would drop them; the toggles don't rescan
        Files.delete(root.resolve(folder(3)).resolve(Stats.FILE));
        stats.setLeaderboard(folder(0), false);
        board = stats.leaderboard();
        assertFalse(names(board).contains("P0"));
        assertTrue(names(board).contains("P3"));
        assertTrue(names(board).contains("P10"));   // the next one moves up
        assertEquals("P1", board.get(0)[1]);

        stats.setLeaderboard(folder(20), true);
        board = stats.leaderboard();
        assertEquals("Late", board.get(0)[1]);
        assertEquals("500", board.get(0)[2]);
        assertFalse(names(board).contains("P10"));

        stats.setLeaderboard(folder(0), true);
        assertEquals(List.of("Late", "P0", "P1"), names(stats.leaderboard()).subList(0, 3));
        assertEquals(3, writes.get());
        stats.close();
    }
}
