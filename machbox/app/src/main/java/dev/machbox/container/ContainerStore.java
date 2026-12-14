// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * JSON-backed persistence for imported Machbox containers under files/containers/.
 */
final class ContainerStore {
    private static final String INDEX_NAME = "containers.json";

    private final File root;
    private final File indexFile;

    ContainerStore(Context context) {
        this.root = new File(context.getApplicationContext().getFilesDir(), "containers");
        this.root.mkdirs();
        this.indexFile = new File(this.root, INDEX_NAME);
    }

    File containersRoot() {
        root.mkdirs();
        return root;
    }

    synchronized List<ContainerRecord> list() {
        List<ContainerRecord> out = new ArrayList<>();
        if (!indexFile.isFile()) return out;
        try {
            String raw = new String(Files.readAllBytes(indexFile.toPath()), StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                ContainerRecord rec = ContainerRecord.fromJson(obj);
                if (rec.id != null && !rec.id.isEmpty()) {
                    out.add(rec);
                }
            }
        } catch (IOException | JSONException ignored) { }
        out.sort(Comparator.comparingLong((ContainerRecord r) -> r.importedAtMs).reversed());
        return out;
    }

    synchronized ContainerRecord findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (ContainerRecord r : list()) {
            if (id.equals(r.id)) return r;
        }
        return null;
    }

    synchronized void upsert(ContainerRecord record) throws IOException {
        List<ContainerRecord> all = list();
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (record.id.equals(all.get(i).id)) {
                all.set(i, record);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            all.add(0, record);
        }
        save(all);
    }

    synchronized void delete(String id) throws IOException {
        if (id == null || id.isEmpty()) return;
        List<ContainerRecord> all = list();
        List<ContainerRecord> kept = new ArrayList<>(all.size());
        for (ContainerRecord r : all) {
            if (!id.equals(r.id)) kept.add(r);
        }
        save(kept);
        deleteTree(new File(containersRoot(), id));
    }

    private void save(List<ContainerRecord> records) throws IOException {
        root.mkdirs();
        JSONArray arr = new JSONArray();
        String json;
        try {
            for (ContainerRecord r : records) {
                arr.put(r.toJson());
            }
            json = arr.toString(2);
        } catch (JSONException e) {
            throw new IOException("Ошибка сериализации списка контейнеров", e);
        }
        File tmp = new File(root, INDEX_NAME + ".tmp");
        Files.write(tmp.toPath(), json.getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), indexFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static boolean deleteTree(File target) {
        if (target == null || !target.exists()) return true;
        if (!Files.isSymbolicLink(target.toPath()) && target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteTree(child);
                }
            }
        }
        return target.delete();
    }
}
