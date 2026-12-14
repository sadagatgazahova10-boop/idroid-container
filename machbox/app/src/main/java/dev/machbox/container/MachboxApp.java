// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.app.Application;

import com.google.android.material.color.DynamicColors;

public final class MachboxApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        DynamicColors.applyToActivitiesIfAvailable(this);
    }
}
