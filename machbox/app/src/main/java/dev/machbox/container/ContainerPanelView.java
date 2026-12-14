// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.nio.ByteBuffer;

/**
 * Display surface for a running Machbox container.
 * Uses zero-copy SurfaceControl via DisplayLink when PanVK GPU rendering is active,
 * and falls back seamlessly to Canvas bitmap blitting for CPU software rendering.
 */
public final class ContainerPanelView extends SurfaceView implements SurfaceHolder.Callback {
    private static final float DEFAULT_ASPECT = 1170f / 2532f;

    private final Paint blitPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect destRect = new Rect();
    private PanelLink panelLink;
    private Bitmap frameBitmap;
    private int frameW = 1170;
    private int frameH = 2532;
    private boolean surfaceReady;
    private boolean powerOn = true;

    public ContainerPanelView(Context context) {
        super(context);
        init();
    }

    public ContainerPanelView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        getHolder().addCallback(this);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    void attachPanelLink(PanelLink link) {
        this.panelLink = link;
    }

    void setPower(boolean on) {
        this.powerOn = on;
        if (surfaceReady) {
            DisplayLink.panel(this, destRect.left, destRect.top,
                    destRect.width(), destRect.height(), on);
        }
    }

    void setGuestRefreshRate(int hz) {
        if (surfaceReady && hz >= 15) {
            DisplayLink.frameRate(this, hz);
        }
    }

    void onSoftwareFrame(int width, int height, ByteBuffer rgba) {
        if (width <= 0 || height <= 0) return;
        if (frameW != width || frameH != height) {
            frameW = width;
            frameH = height;
            post(this::recomputeDestRect);
        }
        if (frameBitmap == null || frameBitmap.getWidth() != width || frameBitmap.getHeight() != height) {
            frameBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        rgba.rewind();
        frameBitmap.copyPixelsFromBuffer(rgba);
        if (!surfaceReady) return;
        Canvas canvas = null;
        try {
            canvas = getHolder().lockCanvas();
            if (canvas != null) {
                canvas.drawColor(Color.BLACK);
                if (powerOn) {
                    canvas.drawBitmap(frameBitmap, null, destRect, blitPaint);
                }
            }
        } finally {
            if (canvas != null) {
                try {
                    getHolder().unlockCanvasAndPost(canvas);
                } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    void layoutByFrameSize() {
        long packed = DisplayLink.frameSize();
        int w = (int) (packed >>> 32);
        int h = (int) (packed & 0xFFFFFFFFL);
        if (w > 0 && h > 0) {
            frameW = w;
            frameH = h;
            recomputeDestRect();
        }
    }

    void onLayerShown() {
        DisplayLink.alpha(this, 1f);
    }

    private void recomputeDestRect() {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;
        float aspect = (frameW > 0 && frameH > 0) ? ((float) frameW / frameH) : DEFAULT_ASPECT;
        int dw, dh;
        if ((float) vw / vh > aspect) {
            dh = vh;
            dw = Math.round(vh * aspect);
        } else {
            dw = vw;
            dh = Math.round(vw / aspect);
        }
        int left = (vw - dw) / 2;
        int top = (vh - dh) / 2;
        destRect.set(left, top, left + dw, top + dh);
        if (surfaceReady) {
            DisplayLink.panel(this, destRect.left, destRect.top,
                    destRect.width(), destRect.height(), powerOn);
            DisplayLink.alpha(this, 1f);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        recomputeDestRect();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        DisplayLink.surface(this, this, holder.getSurface());
        recomputeDestRect();
        DisplayLink.alpha(this, 1f);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        recomputeDestRect();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        DisplayLink.surface(this, this, null);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        PanelLink link = this.panelLink;
        if (link == null || destRect.isEmpty()) return super.onTouchEvent(event);

        int action = event.getActionMasked();
        long nanos = event.getEventTime() * 1_000_000L;
        if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < event.getPointerCount(); i++) {
                sendFinger(link, nanos, event.getPointerId(i), PanelLink.MOVE,
                        event.getX(i), event.getY(i));
            }
            return true;
        }
        int idx = event.getActionIndex();
        int phase;
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            phase = PanelLink.DOWN;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            phase = PanelLink.UP;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            phase = PanelLink.CANCEL;
        } else {
            return super.onTouchEvent(event);
        }
        sendFinger(link, nanos, event.getPointerId(idx), phase, event.getX(idx), event.getY(idx));
        return true;
    }

    private void sendFinger(PanelLink link, long nanos, int pointerId, int phase, float rawX, float rawY) {
        float nx = (rawX - destRect.left) / Math.max(1f, destRect.width());
        float ny = (rawY - destRect.top) / Math.max(1f, destRect.height());
        nx = Math.max(0f, Math.min(1f, nx));
        ny = Math.max(0f, Math.min(1f, ny));
        link.touch(nanos, pointerId, phase, nx, ny);
    }
}
