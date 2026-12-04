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

import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * A part that only some builds carry, found by its class name at start ({@link #CLASS}). The
 * release build has none: its jar has no such class (the packaging scripts check), so nothing below
 * is ever called there. The demo build (Maven profile {@code demo}, docs/building.md) has one.
 */
interface Extension {

    /** The demo build's class: present in demo builds' jars only */
    String CLASS = "com.halflife.gateway.DemoExtension";

    /** At module start, after the module and its tags (tags: null when they couldn't be made). */
    void start(GatewayContext context, HalfLifeModule module, GameTags tags) throws Exception;

    /** At module shutdown. */
    void stop();

    /** A line of a match's console (a match's thread; never waits). */
    void consoleLine(String line);

    /** A play page's WebSocket joined a match: the browser's id and its address in the match. */
    void linked(String match, String browser, String address);

    /**
     * A request under /system/halflife/demo/ (path without that prefix). browser: the browser's id
     * or null; admin: an admin's request.
     */
    void handle(String path, boolean post, String browser, boolean admin, HttpServletRequest req, HttpServletResponse resp)
            throws IOException;

    /** HTML the play page gets before its end (a script tag), or "". */
    String playPageExtra();

    /** The build's extension, or null (always null in a release build). */
    static Extension load() {
        try {
            Class<?> c = Class.forName(CLASS, true, Extension.class.getClassLoader());
            return (Extension) c.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            org.slf4j.LoggerFactory.getLogger("HalfLife.Extension").warn("Half-Life: {} not loaded: {}", CLASS, e.toString());
            return null;
        }
    }
}
