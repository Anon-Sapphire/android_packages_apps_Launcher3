/*
 * Copyright (C) 2026 The Axion Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.uioverrides.touchcontrollers;

import android.graphics.PointF;
import android.util.SparseArray;
import android.view.MotionEvent;

/**
 * StatusBarTouchController notices a pull from the top of the home screen only after the finger has moved
 * 2 * touch slop. It then turns that MOVE into an ACTION_DOWN and hands it to SystemUI, so SystemUI sees the DOWN at
 * where the finger is NOW, not where it first touched. On a fast diagonal swipe that is ~100 px off, which can flip
 * which half of the screen the shade side is chosen from (SystemUI decides it once, from the DOWN's rawX).
 *
 * This builds the DOWN with the x of the real touch-down (kept by the controller in mDownEvents) and the current y
 * (the pull still starts from where the finger is, as before). It never throws; null means "use the stock event".
 */
public final class AxPullDown {
    private AxPullDown() {}

    public static MotionEvent downAtTouchDownX(MotionEvent ev, SparseArray<PointF> downs) {
        try {
            if (ev == null || downs == null || ev.getPointerCount() != 1) return null;
            final PointF down = downs.get(ev.getPointerId(0));
            if (down == null) return null;
            // window x -> screen x (zero for a full-screen window, kept for safety)
            final float rawOffsetX = ev.getRawX() - ev.getX();
            final MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
            final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
            ev.getPointerProperties(0, props[0]);
            ev.getPointerCoords(0, coords[0]);
            coords[0].x = down.x + rawOffsetX;
            coords[0].y = ev.getRawY();
            return MotionEvent.obtain(
                    ev.getDownTime(), ev.getEventTime(), MotionEvent.ACTION_DOWN,
                    1, props, coords,
                    ev.getMetaState(), ev.getButtonState(),
                    ev.getXPrecision(), ev.getYPrecision(),
                    ev.getDeviceId(), ev.getEdgeFlags(), ev.getSource(), ev.getFlags());
        } catch (Throwable t) {
            return null;
        }
    }
}
