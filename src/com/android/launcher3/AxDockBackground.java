/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3;

import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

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
        if (LauncherPrefs.get(hotseat.getContext())
                .get(LauncherPrefsExt.WORKSPACE_DOCK_BACKGROUND)) {
            // Hotseat draws its own dock bar; two plates on top of each other look wrong.
            com.android.launcher3.axion.glass.AxGlass.clearBackground(icons);
            if (icons.getBackground() != null) icons.setBackground(null);
            return;
        }
        if (!hotseat.isHasVerticalHotseat()
                && com.android.launcher3.axion.glass.AxGlass.isEnabled(hotseat.getContext())) {
            android.graphics.drawable.Drawable glass =
                    com.android.launcher3.axion.glass.AxGlass.background(icons,
                            com.android.launcher3.axion.glass.AxGlassStyle.Companion.getDOCK());
            if (glass != null) {
                if (icons.getBackground() != glass) icons.setBackground(glass);
                return;
            }
        } else {
            com.android.launcher3.axion.glass.AxGlass.clearBackground(icons);
        }
        boolean enabled = !hotseat.isHasVerticalHotseat()
                && CosSettings.dockBackground(hotseat.getContext());
        if (!enabled) {
            if (icons.getBackground() != null) icons.setBackground(null);
            return;
        }
        boolean night = (hotseat.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        GradientDrawable panel = icons.getBackground() instanceof GradientDrawable g
                ? g : new GradientDrawable();
        // Lunaris appseat_color (wallpaper neutral 50 / 900) at its default 40 % opacity,
        // capsule shape and a 1dp light rim.
        int base = hotseat.getContext().getColor(night
                ? android.R.color.system_neutral2_900 : android.R.color.system_neutral2_50);
        panel.setColor(Color.argb(Math.round(255f * OPACITY / 100f),
                Color.red(base), Color.green(base), Color.blue(base)));
        float density = hotseat.getResources().getDisplayMetrics().density;
        panel.setStroke(Math.max(1, Math.round(density)), Color.argb(35, 255, 255, 255));
        // Larger than half of any dock height, so the ends are fully round.
        panel.setCornerRadius(CAPSULE_RADIUS_DP * density);
        if (icons.getBackground() != panel) icons.setBackground(panel);
    }
}
