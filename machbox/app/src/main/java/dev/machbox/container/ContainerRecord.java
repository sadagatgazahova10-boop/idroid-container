// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/**
 * Persistent metadata record for an imported .ipa container.
 */
public final class ContainerRecord {
    public String id;
    public String displayName;
    public String bundleId;
    public String version;
    public String executableName;
    public String appBundleDirName;
    public boolean encrypted;
    public int cryptId;
    public boolean arm64;
    public String machOSummary;
    public String minOsVersion;
    public long importedAtMs;
    public ContainerConfig config = ContainerConfig.defaults();

    public File containerDir(File containersRoot) {
        return new File(containersRoot, id);
    }

    public File appBundleDir(File containersRoot) {
        return new File(new File(containerDir(containersRoot), "Payload"), appBundleDirName);
    }

    public File executableFile(File containersRoot) {
        return new File(appBundleDir(containersRoot), executableName);
    }

    public File dataDir(File containersRoot) {
        return new File(containerDir(containersRoot), "data");
    }

    public File iconFile(File containersRoot) {
        return new File(containerDir(containersRoot), "icon.png");
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("displayName", displayName);
        obj.put("bundleId", bundleId);
        obj.put("version", version);
        obj.put("executableName", executableName);
        obj.put("appBundleDirName", appBundleDirName);
        obj.put("encrypted", encrypted);
        obj.put("cryptId", cryptId);
        obj.put("arm64", arm64);
        obj.put("machOSummary", machOSummary != null ? machOSummary : "");
        obj.put("minOsVersion", minOsVersion != null ? minOsVersion : "");
        obj.put("importedAtMs", importedAtMs);
        obj.put("config", (config != null ? config : ContainerConfig.defaults()).toJson());
        return obj;
    }

    public static ContainerRecord fromJson(JSONObject obj) {
        ContainerRecord r = new ContainerRecord();
        r.id = obj.optString("id", "");
        r.displayName = obj.optString("displayName", "iOS App");
        r.bundleId = obj.optString("bundleId", "unknown.bundle");
        r.version = obj.optString("version", "1.0");
        r.executableName = obj.optString("executableName", "");
        r.appBundleDirName = obj.optString("appBundleDirName", "");
        r.encrypted = obj.optBoolean("encrypted", false);
        r.cryptId = obj.optInt("cryptId", 0);
        r.arm64 = obj.optBoolean("arm64", true);
        r.machOSummary = obj.optString("machOSummary", "");
        r.minOsVersion = obj.optString("minOsVersion", "");
        r.importedAtMs = obj.optLong("importedAtMs", 0L);
        r.config = ContainerConfig.fromJson(obj.optJSONObject("config"));
        return r;
    }
}
