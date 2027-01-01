/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3;

import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View.OnLayoutChangeListener;
import android.view.View;
import android.view.ViewGroup;

import com.android.launcher3.folder.AxFolderStyle;
import com.android.launcher3.qsb.AxHomeRow;
import com.android.quickstep.cos.CosSettings;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Lunaris-style capsule behind the dock icons: wallpaper neutral colour at 40 % opacity. It is the background of the icon
 * container, so it fades and moves with the icons, and it is a plain fill (no blur), so it
 * adds no GPU work. Hooked into Hotseat#resetLayout.
 */
public final class AxDockBackground {

    private static final float CAPSULE_RADIUS_DP = 1000f;
    private static final int OPACITY = 40;

    private static final List<WeakReference<Hotseat>> sHotseats = new ArrayList<>();
    private static ComponentCallbacks sConfigCallbacks;

    private AxDockBackground() { }

    /** Called at the end of Hotseat#resetLayout. */
    public static void attach(Hotseat hotseat) {
        boolean known = false;
        for (int i = sHotseats.size() - 1; i >= 0; i--) {
            Hotseat h = sHotseats.get(i).get();
            if (h == null) sHotseats.remove(i);
            else if (h == hotseat) known = true;
        }
        if (!known) sHotseats.add(new WeakReference<>(hotseat));
        if (sConfigCallbacks == null) {
            Context app = hotseat.getContext().getApplicationContext();
            sConfigCallbacks = new ComponentCallbacks() {
                @Override
                public void onConfigurationChanged(Configuration newConfig) {
                    refreshAll();
                    com.android.launcher3.axion.glass.AxGlass.onTexturesChanged();
                }

                @Override
                public void onLowMemory() { }
            };
            app.registerComponentCallbacks(sConfigCallbacks);
        }
        update(hotseat);
    }

    /** Re-applies the panel, e.g. after the settings switch changed. */
    public static void refreshAll() {
        for (int i = sHotseats.size() - 1; i >= 0; i--) {
            Hotseat h = sHotseats.get(i).get();
            if (h == null) sHotseats.remove(i);
            else update(h);
        }
    }

    private static void update(Hotseat hotseat) {
        if (hotseat.getQsb() instanceof ViewGroup qsb && qsb.getChildAt(0) instanceof AxHomeRow row) {
            row.updateBackgrounds();
        }
        View icons = hotseat.getShortcutsAndWidgets();
        if (!(icons.getTag(R.id.dock_plate) instanceof OnLayoutChangeListener)) {
            // The plate can be larger than the row of icons, so it follows the whole dock.
            OnLayoutChangeListener moved = (v, l, t, r, b, ol, ot, or, ob) -> {
                if (l != ol || t != ot || r != or || b != ob) placePlate(hotseat);
            };
            icons.setTag(R.id.dock_plate, moved);
            icons.addOnLayoutChangeListener(moved);
            hotseat.addOnLayoutChangeListener(moved);
            if (hotseat.getQsb() != null) hotseat.getQsb().addOnLayoutChangeListener(moved);
        }
        if (LauncherPrefs.get(hotseat.getContext())
                .get(LauncherPrefsExt.WORKSPACE_DOCK_BACKGROUND)) {
            // Hotseat draws its own dock bar; two plates on top of each other look wrong.
            com.android.launcher3.axion.glass.AxGlass.clearBackground(icons);
            if (icons.getBackground() != null) icons.setBackground(null);
            icons.forceHasOverlappingRendering(true);
            return;
        }
        String style = style(hotseat);
        if (AxFolderStyle.DOCK_CLEAR.equals(style)) {
            com.android.launcher3.axion.glass.AxGlass.clearBackground(icons);
            if (icons.getBackground() != null) icons.setBackground(null);
            icons.forceHasOverlappingRendering(true);
            return;
        }
        if (!hotseat.isHasVerticalHotseat()
                && com.android.launcher3.axion.glass.AxGlass.isEnabled(hotseat.getContext())) {
            android.graphics.drawable.Drawable glass =
                    com.android.launcher3.axion.glass.AxGlass.background(icons,
                            com.android.launcher3.axion.glass.AxGlassStyle.Companion.getDOCK());
            if (glass != null) {
                if (icons.getBackground() != glass) icons.setBackground(glass);
                placePlate(hotseat);
                return;
            }
        } else {
            com.android.launcher3.axion.glass.AxGlass.clearBackground(icons);
        }
        boolean enabled = !hotseat.isHasVerticalHotseat()
                && CosSettings.dockBackground(hotseat.getContext());
        if (!enabled) {
            if (icons.getBackground() != null) icons.setBackground(null);
            icons.forceHasOverlappingRendering(true);
            return;
        }
        boolean night = (hotseat.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        Plate panel = icons.getBackground() instanceof Plate g ? g : new Plate();
        // Lunaris appseat_color (wallpaper neutral 50 / 900) at its default 40 % opacity,
        // capsule shape and a 1dp light rim.
        int base = hotseat.getContext().getColor(night
                ? android.R.color.system_neutral2_900 : android.R.color.system_neutral2_50);
        panel.setColor(Color.argb(Math.round(255f * OPACITY / 100f),
                Color.red(base), Color.green(base), Color.blue(base)));
        float density = hotseat.getResources().getDisplayMetrics().density;
        panel.setStroke(Math.max(1, Math.round(density)), Color.argb(35, 255, 255, 255));
        if (icons.getBackground() != panel) icons.setBackground(panel);
        placePlate(hotseat);
    }

    /** The chosen style, always the capsule in the upright dock of a phone on its side. */
    private static String style(Hotseat hotseat) {
        return hotseat.isHasVerticalHotseat()
                ? AxFolderStyle.DOCK_CAPSULE : AxFolderStyle.dock(hotseat.getContext());
    }

    /** Whether the search row lies on the plate of the dock. */
    public static boolean holdsSearch(Context context) {
        return AxFolderStyle.DOCK_SEARCH.equals(AxFolderStyle.dock(context))
                && !LauncherPrefs.get(context).get(LauncherPrefsExt.WORKSPACE_DOCK_BACKGROUND);
    }

    /** Sets the size and the corners of the plate for the style and the place of the icons. */
    private static void placePlate(Hotseat hotseat) {
        View icons = hotseat.getShortcutsAndWidgets();
        Drawable plate = icons.getBackground();
        int width = icons.getWidth();
        int height = icons.getHeight();
        if (plate == null || width <= 0 || height <= 0) return;
        float d = hotseat.getResources().getDisplayMetrics().density;
        // Larger than half of any dock height, so the ends are fully round.
        float radius = CAPSULE_RADIUS_DP * d;
        float curve = 0f;
        Rect more = new Rect();
        switch (style(hotseat)) {
            case AxFolderStyle.DOCK_ROUNDED -> {
                radius = 24f * d;
                curve = 2.6f;
            }
            case AxFolderStyle.DOCK_FULL -> {
                int out = Math.round(3f * d);
                int room = hotseat.getParent() instanceof View p && p.getWidth() > 0
                        ? p.getWidth() : hotseat.getWidth();
                int left = hotseat.getLeft() + icons.getLeft();
                more.set(Math.max(0, left + out), Math.round(11f * d),
                        Math.max(0, room - left - width + out),
                        Math.max(0, hotseat.getHeight() - icons.getBottom() + Math.round(8f * d)));
                radius = 28f * d;
                curve = 2.6f;
            }
            case AxFolderStyle.DOCK_SEARCH -> {
                View search = hotseat.getQsb();
                radius = 32f * d;
                curve = 2.6f;
                if (search != null && search.getVisibility() == View.VISIBLE
                        && search.getHeight() > 0) {
                    int top = search.getTop();
                    int bottom = search.getBottom();
                    if (search instanceof ViewGroup g && g.getChildAt(0) instanceof AxHomeRow) {
                        // The pills are in the middle of a row that can be higher.
                        int pill = AxHomeRow.getPillHeight(
                                hotseat.getResources().getDisplayMetrics());
                        int spare = Math.max(0, (bottom - top - pill) / 2);
                        top += spare;
                        bottom -= spare;
                    }
                    int edge = Math.round(12f * d);
                    more.top = Math.max(0, icons.getTop() - top + edge);
                    more.bottom = Math.max(0, bottom - icons.getBottom() + edge);
                    more.left = Math.max(0, icons.getLeft() - search.getLeft());
                    more.right = Math.max(0, search.getRight() - icons.getRight());
                }
            }
            default -> { }
        }
        if (plate instanceof Plate p) {
            p.setCornerRadius(radius);
            p.setMore(more, width, height);
        } else {
            com.android.launcher3.axion.glass.AxGlass.setPlate(icons, radius, curve, more);
        }
        // While the icons fade, they are put together in a picture of their own size. A larger
        // plate would be cut off in it.
        icons.forceHasOverlappingRendering(more.left + more.top + more.right + more.bottom == 0);
        icons.invalidate();
    }

    /** A plain plate that can be larger than the view it is the background of. */
    private static final class Plate extends GradientDrawable {
        private final Rect mMore = new Rect();

        void setMore(Rect more, int width, int height) {
            if (mMore.equals(more)) return;
            mMore.set(more);
            setBounds(0, 0, width, height);
        }

        @Override
        public void setBounds(int left, int top, int right, int bottom) {
            super.setBounds(left - mMore.left, top - mMore.top,
                    right + mMore.right, bottom + mMore.bottom);
        }
    }
}
