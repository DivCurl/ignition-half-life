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

import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The start page's Players table: which rows stay, the Data column, an away player's last seen. */
public class PlayerRowsTest {

    private static final String GAME = "0123456789abcdef0123456789abcdef";

    private static HalfLifeModule.Player player(String key) {
        HalfLifeModule.Player p = new HalfLifeModule.Player("browser");
        p.key = key;
        return p;
    }

    @Test
    public void anAnonymousGameThatEndedLeavesTheList() {
        HalfLifeModule.Player p = player("games/" + GAME);
        assertFalse("its game runs", p.ended(Set.of(GAME)::contains));
        assertTrue("its game ended", p.ended(g -> false));
    }

    @Test
    public void aSignedInPlayerStays() {
        HalfLifeModule.Player p = player("players/" + GAME);
        assertFalse(p.ended(g -> false));
        assertFalse("no store yet", player("").ended(g -> false));
    }

    @Test
    public void theDataTotalHasTheHdPackOnlyWhenTheBrowserTookIt() {
        HalfLifeModule.Player p = player("games/" + GAME);
        assertEquals(273_000_000L, p.dataTotal(273_000_000L, 7_000_000L));
        p.hd = true;
        assertEquals(280_000_000L, p.dataTotal(273_000_000L, 7_000_000L));
        assertEquals("no HD pack on the gateway", 273_000_000L, p.dataTotal(273_000_000L, 0));
    }

    @Test
    public void theDataNeverPassesTheTotal() {
        HalfLifeModule.Player p = player("games/" + GAME);
        p.dataBytes = 280_000_000L;   // the HD pack counted against a total without it, or old packs
        assertEquals(273_000_000L, p.dataShown(273_000_000L));
        p.hd = true;
        long total = p.dataTotal(273_000_000L, 7_000_000L);
        assertEquals(280_000_000L, p.dataShown(total));
        assertEquals("280 / 280", Pages.mbShort(p.dataShown(total)) + " / " + Pages.mbShort(total));
        p.dataBytes = 120_000_000L;
        assertEquals(120_000_000L, p.dataShown(total));
        p.dataBytes = -5;   // a page's odd report
        assertEquals(0, p.dataShown(total));
    }

    @Test
    public void anAwayPlayerShowsWhenLastSeen() {
        assertEquals("Last seen just now", Pages.lastSeen(20_000));
        assertEquals("Last seen 1 min ago", Pages.lastSeen(65_000));
        assertEquals("Last seen 4 min ago", Pages.lastSeen(4 * 60_000 + 10_000));
        assertEquals("Last seen 59 min ago", Pages.lastSeen(59 * 60_000));
        assertEquals("Last seen 1 h ago", Pages.lastSeen(60 * 60_000));
        assertEquals("Last seen just now", Pages.lastSeen(-1_000));   // a clock step back
    }
}
