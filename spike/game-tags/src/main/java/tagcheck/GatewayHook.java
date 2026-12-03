/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
// Test helper only: a gateway module that looks at the Half-Life module's tag provider from
// outside, through the gateway's own tag manager, as a project would. /system/halflife-tagcheck/...
package tagcheck;

import com.inductiveautomation.ignition.common.licensing.LicenseState;
import com.inductiveautomation.ignition.gateway.model.AbstractGatewayModuleHook;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;

public class GatewayHook extends AbstractGatewayModuleHook {
    static volatile GatewayContext context;

    @Override
    public void setup(GatewayContext ctx) {
        context = ctx;
    }

    @Override
    public void startup(LicenseState activationState) {
        context.getWebResourceManager().addServlet("halflife-tagcheck", CheckServlet.class);
    }

    @Override
    public void shutdown() {
        context.getWebResourceManager().removeServlet("halflife-tagcheck");
    }

    @Override
    public boolean isFreeModule() {
        return true;
    }
}
