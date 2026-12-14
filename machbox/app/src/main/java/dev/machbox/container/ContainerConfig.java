// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Per-container runtime configuration with Helio G100 / Mali-G57 MC2 defaults.
 */
public final class ContainerConfig {
    public enum LaunchMode {
        KIOSK("Kiosk"),
        DIRECT_EXEC("Direct-Exec"),
        FULL_IOS("Full iOS");

        public final String shortLabel;
        LaunchMode(String shortLabel) { this.shortLabel = shortLabel; }

        public static LaunchMode fromString(String s) {
            if (s == null) return KIOSK;
            try { return valueOf(s); } catch (IllegalArgumentException e) { return KIOSK; }
        }
    }

    public enum GraphicsMode {
        AUTO_PANVK("PanVK"),
        CPU_SOFTWARE("CPU"),
        LLVMPIPE("llvmpipe");

        public final String shortLabel;
        GraphicsMode(String shortLabel) { this.shortLabel = shortLabel; }

        public static GraphicsMode fromString(String s) {
            if (s == null) return AUTO_PANVK;
            try { return valueOf(s); } catch (IllegalArgumentException e) { return AUTO_PANVK; }
        }
    }

    public LaunchMode launchMode = LaunchMode.KIOSK;
    public GraphicsMode graphicsMode = GraphicsMode.AUTO_PANVK;
    public boolean smallFloor = true;
    public int surfaceRamMb = 512;
    public int refreshHz = 60;

    public static ContainerConfig defaults() { return new ContainerConfig(); }

    public String summaryLine() {
        String gfx = graphicsMode.shortLabel;
        if (graphicsMode == GraphicsMode.AUTO_PANVK && smallFloor) gfx += " · small-floor";
        return launchMode.shortLabel + " · " + gfx + " · " + surfaceRamMb + "M · " + refreshHz + " Гц";
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("launchMode", launchMode.name());
        obj.put("graphicsMode", graphicsMode.name());
        obj.put("smallFloor", smallFloor);
        obj.put("surfaceRamMb", surfaceRamMb);
        obj.put("refreshHz", refreshHz);
        return obj;
    }

    public static ContainerConfig fromJson(JSONObject obj) {
        ContainerConfig cfg = new ContainerConfig();
        if (obj == null) return cfg;
        cfg.launchMode = LaunchMode.fromString(obj.optString("launchMode", LaunchMode.KIOSK.name()));
        cfg.graphicsMode = GraphicsMode.fromString(obj.optString("graphicsMode", GraphicsMode.AUTO_PANVK.name()));
        cfg.smallFloor = obj.optBoolean("smallFloor", true);
        cfg.surfaceRamMb = obj.optInt("surfaceRamMb", 512) == 256 ? 256 : 512;
        cfg.refreshHz = obj.optInt("refreshHz", 60) == 30 ? 30 : 60;
        return cfg;
    }
}
