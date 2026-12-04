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

import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.gateway.model.AbstractGatewayModuleHook;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;

/**
 * Module entry point: starts {@link HalfLifeModule} (which builds the browsers' game data packs in
 * the background) and registers the servlet at /system/halflife. The game itself runs in each
 * player's browser (route D); the gateway serves the pages, the client, the packs and keeps the
 * players' saves and settings.
 */
public class GatewayHook extends AbstractGatewayModuleHook {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.GatewayHook");

    static final String MODULE_ID = "com.halflife.perspective";

    /** Fallback when the gateway's module list can't be read. Keep in step with module.xml. */
    private static final String MODULE_VERSION = "1.1.1";

    private GatewayContext gatewayContext;
    private static volatile GatewayContext staticContext;
    private static volatile HalfLifeModule module;   // static for servlet access
    private static volatile String ignitionVersion, moduleVersion;
    /** The build's extension (the demo build's), or null: a release build has none */
    private static volatile Extension extension;

    @Override
    public void setup(GatewayContext context) {
        this.gatewayContext = context;
        staticContext = context;
    }

    /** The gateway's Ignition version without the build stamp, e.g. "8.3.1". */
    public static String getIgnitionVersion() {
        String v = ignitionVersion;
        if (v == null) {
            try {
                v = withoutBuild(com.inductiveautomation.ignition.common.BundleUtil.get().getPlatformVersion().toString());
            } catch (Throwable t) {
                v = "unknown";
            }
            ignitionVersion = v;
        }
        return v;
    }

    /** This module's installed version without the build stamp, from the gateway's module list. */
    public static String getModuleVersion() {
        String v = moduleVersion;
        if (v == null) {
            v = MODULE_VERSION;
            try {
                GatewayContext ctx = staticContext;
                if (ctx != null) {
                    for (com.inductiveautomation.ignition.common.modules.ModuleInfo mi : ctx.getModuleManager().getActiveModules()) {
                        if (MODULE_ID.equals(mi.getId())) {
                            v = withoutBuild(mi.getVersion().toString());
                            moduleVersion = v;
                            break;
                        }
                    }
                }
            } catch (Throwable t) {
                // keep the compiled-in version
            }
        }
        return v;
    }

    /** "8.3.1 (b2025102109)" becomes "8.3.1"; qualifiers such as "-rc1" are kept. */
    private static String withoutBuild(String version) {
        int i = version.indexOf(" (");
        return i > 0 ? version.substring(0, i) : version;
    }

    @Override
    public void startup(LicenseState activationState) {
        logger.info("── Ignition Half-Life | Mike Dillmann (DivCurl) ──");
        logger.info("Half-Life module startup BEGIN");

        try {
            // The game data and the module's own files live in <gateway user-lib>/halflife/,
            // wherever the gateway is installed (Docker, Linux, Windows, macOS).
            File dir = new File(gatewayContext.getSystemManager().getUserLibDir(), "halflife");
            module = new HalfLifeModule(dir);
            logger.info("Half-Life: data folder {}; preparing the game data packs in the background", dir);
        } catch (Exception e) {
            // Log but don't rethrow: the gateway stays up; /system/halflife/health shows the error.
            logger.error("Half-Life: module init failed: {}", e.getMessage(), e);
        }

        // Game events as tags in [GameHalfLife]: off until the admin turns them on (Admin Settings)
        HalfLifeModule m = module;
        if (m != null) {
            try {
                GameTags tags = new GameTags(gatewayContext, new File(m.dir, "game-tags.properties"));
                tags.start();
                m.events.tags(tags);
            } catch (Exception | LinkageError e) {
                logger.error("Half-Life: game event tags unavailable: {}", e.toString(), e);
            }
        }

        // An extension only some builds carry (the demo build's); a release build has none
        Extension x = m == null ? null : Extension.load();
        if (x != null) {
            try {
                x.start(gatewayContext, m, m.events.tags());
                extension = x;
            } catch (Exception | LinkageError e) {
                logger.error("Half-Life: extension {} failed to start: {}", x.getClass().getSimpleName(), e.toString(), e);
            }
        }

        try {
            gatewayContext.getWebResourceManager().addServlet("halflife", HalfLifeServlet.class);
            logger.info("Half-Life: servlet registered at /system/halflife");
            // Multiplayer: each play page's packets in a match (one WebSocket per page)
            gatewayContext.getWebResourceManager().addServlet("halflife-ws", HalfLifeWebSocketServlet.class);
            logger.info("Half-Life: WebSocket registered at /system/halflife-ws");
        } catch (Exception e) {
            logger.error("Half-Life: failed to register the servlet", e);
        }

        logger.info("Half-Life module startup COMPLETE");
    }

    @Override
    public void shutdown() {
        logger.info("Half-Life module shutdown BEGIN");
        Extension x = extension;
        extension = null;
        if (x != null) {
            try {
                x.stop();
            } catch (Exception e) {
                logger.warn("Half-Life: error stopping the extension", e);
            }
        }
        HalfLifeModule m = module;
        module = null;
        if (m != null) {
            try {
                m.shutdown();
            } catch (Exception e) {
                logger.warn("Half-Life: error shutting down", e);
            }
        }
        try {
            gatewayContext.getWebResourceManager().removeServlet("halflife");
            gatewayContext.getWebResourceManager().removeServlet("halflife-ws");
        } catch (Exception e) {
            logger.warn("Half-Life: error removing the servlet", e);
        }
        logger.info("Half-Life module shutdown COMPLETE");
    }

    @Override
    public boolean isFreeModule() {
        return true;
    }

    /** The build's extension, or null (always, in a release build). */
    static Extension extension() {
        return extension;
    }

    /** The module's state, or null if startup failed or the module isn't running. */
    public static HalfLifeModule getModule() {
        return module;
    }
}
