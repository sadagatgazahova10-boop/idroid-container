// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.imageview.ShapeableImageView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Material 3 card adapter for the Machbox container library.
 */
final class ContainerAdapter extends RecyclerView.Adapter<ContainerAdapter.VH> {
    interface Listener {
        void onLaunch(ContainerRecord record);
        void onSettings(ContainerRecord record);
    }

    private final File containersRoot;
    private final Listener listener;
    private final List<ContainerRecord> items = new ArrayList<>();

    ContainerAdapter(File containersRoot, Listener listener) {
        this.containersRoot = containersRoot;
        this.listener = listener;
    }

    void submitList(List<ContainerRecord> records) {
        items.clear();
        items.addAll(records);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_container_card, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        ContainerRecord r = items.get(position);
        h.title.setText(r.displayName);
        h.meta.setText(r.bundleId + " · v" + r.version);
        h.configSummary.setText(r.config.summaryLine());

        File iconFile = r.iconFile(containersRoot);
        if (iconFile.isFile()) {
            Bitmap bmp = BitmapFactory.decodeFile(iconFile.getPath());
            if (bmp != null) {
                h.icon.setImageBitmap(bmp);
            } else {
                h.icon.setImageResource(R.drawable.ic_launcher_foreground);
            }
        } else {
            h.icon.setImageResource(R.drawable.ic_launcher_foreground);
        }

        if (r.encrypted || !r.arm64) {
            h.fairplayBanner.setVisibility(View.VISIBLE);
            h.fairplayText.setText(r.machOSummary != null && !r.machOSummary.isEmpty()
                    ? r.machOSummary
                    : h.itemView.getContext().getString(R.string.badge_encrypted));
        } else {
            h.fairplayBanner.setVisibility(View.GONE);
        }

        h.btnLaunch.setOnClickListener(v -> listener.onLaunch(r));
        h.btnSettings.setOnClickListener(v -> listener.onSettings(r));
        h.itemView.setOnClickListener(v -> listener.onSettings(r));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class VH extends RecyclerView.ViewHolder {
        final ShapeableImageView icon;
        final TextView title;
        final TextView meta;
        final TextView configSummary;
        final View fairplayBanner;
        final TextView fairplayText;
        final MaterialButton btnSettings;
        final MaterialButton btnLaunch;

        VH(@NonNull View v) {
            super(v);
            icon = v.findViewById(R.id.img_app_icon);
            title = v.findViewById(R.id.txt_app_name);
            meta = v.findViewById(R.id.txt_bundle_meta);
            configSummary = v.findViewById(R.id.txt_config_summary);
            fairplayBanner = v.findViewById(R.id.banner_fairplay);
            fairplayText = v.findViewById(R.id.txt_fairplay_warning);
            btnSettings = v.findViewById(R.id.btn_container_settings);
            btnLaunch = v.findViewById(R.id.btn_container_launch);
        }
    }
}
