// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.os.Build;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceView;

/**
 * Zero-copy AHardwareBuffer SurfaceControl bridge backed by machbox/app/jni/display.c
 * (libidroidpanel.so with Java_dev_machbox_container_DisplayLink_* symbols).
 */
final class DisplayLink {
    private static volatile ContainerPanelView owner;

    static final boolean LOADED = load();

    private static boolean load() {
        try {
            System.loadLibrary("idroidpanel");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static synchronized void surface(ContainerPanelView view, SurfaceView target, Surface surface) {
        if (!LOADED || (surface == null && owner != view)) return;
        owner = surface == null ? null : view;
        SurfaceControl parent = surface != null && target != null && Build.VERSION.SDK_INT >= 34
                ? target.getSurfaceControl() : null;
        setSurface(surface, parent != null && parent.isValid() ? parent : null);
    }

    static synchronized void panel(ContainerPanelView view, int left, int top, int width, int height, boolean on) {
        if (view == owner) setPanel(left, top, width, height, on);
    }

    static synchronized void alpha(ContainerPanelView view, float alpha) {
        if (view == owner) setAlpha(alpha);
    }

    static synchronized void frameRate(ContainerPanelView view, float hz) {
        if (view == owner) setFrameRate(hz);
    }

    static long frames() {
        return LOADED ? frameCount() : 0;
    }

    static long frameSize() {
        return LOADED ? frameSizeNative() : 0;
    }

    static synchronized boolean onScreen(ContainerPanelView view) {
        return LOADED && view == owner && onScreenNative();
    }

    @SuppressWarnings("unused")
    private static void onFrameSize() {
        ContainerPanelView view = owner;
        if (view != null) view.post(view::layoutByFrameSize);
    }

    @SuppressWarnings("unused")
    private static void onLayerShown() {
        ContainerPanelView view = owner;
        if (view != null) view.post(view::onLayerShown);
    }

    private static native void setPacing(long periodNanos, long durationNanos, boolean drag);
    private static native void setSurface(Surface surface, SurfaceControl parent);
    private static native void setFrameRate(float hz);
    private static native void setAlpha(float alpha);
    private static native long frameCount();
    private static native long frameSizeNative();
    private static native boolean onScreenNative();
    private static native void setPanel(int left, int top, int width, int height, boolean on);

    private DisplayLink() { }
}
