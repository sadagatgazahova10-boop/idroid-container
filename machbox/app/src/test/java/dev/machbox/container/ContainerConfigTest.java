// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ContainerConfigTest {

    @Test
    public void defaultsMatchHelioG100MaliG57Profile() {
        ContainerConfig cfg = ContainerConfig.defaults();
        assertEquals(ContainerConfig.LaunchMode.KIOSK, cfg.launchMode);
        assertEquals(ContainerConfig.GraphicsMode.AUTO_PANVK, cfg.graphicsMode);
        assertTrue(cfg.smallFloor);
        assertEquals(512, cfg.surfaceRamMb);
        assertEquals(60, cfg.refreshHz);
        assertTrue(cfg.summaryLine().contains("Kiosk"));
        assertTrue(cfg.summaryLine().contains("PanVK"));
    }

    @Test
    public void roundTripsThroughJson() throws Exception {
        ContainerConfig cfg = new ContainerConfig();
        cfg.launchMode = ContainerConfig.LaunchMode.DIRECT_EXEC;
        cfg.graphicsMode = ContainerConfig.GraphicsMode.CPU_SOFTWARE;
        cfg.smallFloor = false;
        cfg.surfaceRamMb = 256;
        cfg.refreshHz = 30;

        JSONObject json = cfg.toJson();
        ContainerConfig parsed = ContainerConfig.fromJson(json);

        assertEquals(ContainerConfig.LaunchMode.DIRECT_EXEC, parsed.launchMode);
        assertEquals(ContainerConfig.GraphicsMode.CPU_SOFTWARE, parsed.graphicsMode);
        assertFalse(parsed.smallFloor);
        assertEquals(256, parsed.surfaceRamMb);
        assertEquals(30, parsed.refreshHz);
    }
}
