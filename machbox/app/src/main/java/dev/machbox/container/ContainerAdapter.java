// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.imageview.ShapeableImageView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Uniform Material 3 card adapter for imported .ipa containers.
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
        Context ctx = h.itemView.getContext();

        h.title.setText(r.displayName);
        h.meta.setText("v" + r.version);
        h.configSummary.setText(r.config.summaryLine());

        File iconFile = r.iconFile(containersRoot);
        Bitmap bmp = iconFile.isFile() ? BitmapFactory.decodeFile(iconFile.getPath()) : null;
        if (bmp != null) {
            h.icon.setImageBitmap(bmp);
        } else {
            h.icon.setImageResource(R.drawable.ic_app_placeholder);
        }

        if (r.encrypted) {
            styleBadge(ctx, h.statusBadge, ctx.getString(R.string.badge_encrypted),
                    R.color.status_error_container, R.color.status_on_error_container);
        } else if (!r.arm64) {
            styleBadge(ctx, h.statusBadge, ctx.getString(R.string.badge_not_arm64),
                    R.color.status_warn_container, R.color.status_on_warn_container);
        } else {
            styleBadge(ctx, h.statusBadge, ctx.getString(R.string.badge_ready),
                    R.color.status_ok_container, R.color.status_on_ok_container);
        }

        h.btnLaunch.setOnClickListener(v -> listener.onLaunch(r));
        h.btnSettings.setOnClickListener(v -> listener.onSettings(r));
        h.itemView.setOnClickListener(v -> listener.onSettings(r));
    }

    static void styleBadge(Context ctx, TextView badge, String text,
                           @ColorRes int bgColor, @ColorRes int textColor) {
        badge.setText(text);
        badge.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColor)));
        badge.setTextColor(ContextCompat.getColor(ctx, textColor));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class VH extends RecyclerView.ViewHolder {
        final ShapeableImageView icon;
        final TextView title;
        final TextView meta;
        final TextView statusBadge;
        final TextView configSummary;
        final MaterialButton btnSettings;
        final MaterialButton btnLaunch;

        VH(@NonNull View v) {
            super(v);
            icon = v.findViewById(R.id.img_app_icon);
            title = v.findViewById(R.id.txt_app_name);
            meta = v.findViewById(R.id.txt_bundle_meta);
            statusBadge = v.findViewById(R.id.badge_container_status);
            configSummary = v.findViewById(R.id.txt_config_summary);
            btnSettings = v.findViewById(R.id.btn_container_settings);
            btnLaunch = v.findViewById(R.id.btn_container_launch);
        }
    }
}
