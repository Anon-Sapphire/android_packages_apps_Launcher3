/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.cos;

import android.app.ActivityThread;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.Log;

import androidx.compose.runtime.Composer;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotMutationPolicy;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.graphics.Color;
import androidx.compose.ui.graphics.vector.ImageVector;

import com.android.axion.compose.preferences.PreferencePosition;
import com.android.axion.compose.preferences.SwitchPreferenceKt;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

import java.lang.reflect.Method;

/**
 * ColorOS animation switches for the Compose launcher settings (Home > Behavior).
 *
 * Called from the Behavior group's composable at the dex level, with that group's composer.
 * Draws the rows with Axion's own SwitchPreference composable, so they look like the rest.
 */
public final class CosComposeSettings {

    private static final String TAG = "CosComposeSettings";
    // SwitchPreference(title, summary, checked, onCheckedChange, modifier, icon, customIcon,
    // drawable, enabled, color, color, position, composer, changed, changed1, default)
    private static final int DEFAULTS = 0xff0;

    private static Method sSwitch;
    private static boolean sBroken;
    private static MutableState sApp;
    private static MutableState sSpring;
    private static MutableState sUnlock;
    private static MutableState sOrigin;
    private static MutableState sDock;
    private static MutableState sPress;
    private static MutableState sGlass;

    private CosComposeSettings() { }

    /** Emits the switch rows into the current composition. */
    public static void rows(Composer composer) {
        if (sBroken) return;
        Context context = ActivityThread.currentApplication();
        if (context == null) return;
        try {
            if (sSwitch == null) {
                sSwitch = SwitchPreferenceKt.class.getMethod("SwitchPreference-2Q1LjcI",
                        String.class, String.class, boolean.class, Function1.class,
                        Modifier.class, ImageVector.class, Function2.class, Drawable.class,
                        boolean.class, Color.class, Color.class, PreferencePosition.class,
                        Composer.class, int.class, int.class, int.class);
            }
            if (sApp == null) {
                // mutableStateOf(value) with the default (structural) policy; the
                // $default bridge is synthetic, so javac cannot call it directly.
                Method state = SnapshotStateKt.class.getMethod("mutableStateOf$default",
                        Object.class, SnapshotMutationPolicy.class, int.class, Object.class);
                sApp = (MutableState) state.invoke(null,
                        CosSettings.appAnimations(context), null, 2, null);
                sSpring = (MutableState) state.invoke(null,
                        CosSettings.springOpen(context), null, 2, null);
                sUnlock = (MutableState) state.invoke(null,
                        CosSettings.unlockAnimation(), null, 2, null);
                sOrigin = (MutableState) state.invoke(null,
                        CosSettings.unlockOriginStyle(), null, 2, null);
                sDock = (MutableState) state.invoke(null,
                        CosSettings.dockBackground(context), null, 2, null);
                sPress = (MutableState) state.invoke(null,
                        CosSettings.iconPressFeedback(context), null, 2, null);
                sGlass = (MutableState) state.invoke(null,
                        CosSettings.liquidGlass(context), null, 2, null);
            }
            row(composer, "ColorOS app animations",
                    "Open, close, back and home motion. The home screen restarts.",
                    sApp, value -> {
                        CosSettings.setAppAnimations(context, value);
                    });
            row(composer, "Spring app opening",
                    "Apps grow out of their icon with a soft spring. Needs ColorOS app animations.",
                    sSpring, value -> CosSettings.setSpringOpen(context, value));
            row(composer, "ColorOS unlock animation",
                    "Home screen reveal after unlocking",
                    sUnlock, value -> CosSettings.setUnlockAnimation(context, value));
            row(composer, "OriginOS unlock style",
                    "Dock first, then rows rise from the bottom with a bounce",
                    sOrigin, value -> CosSettings.setUnlockOriginStyle(context, value));
            row(composer, "Lunaris dock plate",
                    "Translucent panel behind the dock icons",
                    sDock, value -> CosSettings.setDockBackground(context, value));
            row(composer, "Liquid glass",
                    "Glass dock and folders that refract the wallpaper",
                    sGlass, value -> CosSettings.setLiquidGlass(context, value));
            row(composer, "Icon press effect",
                    "Icons sink when held and spring back when released",
                    sPress, value -> CosSettings.setIconPressFeedback(context, value));
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Never take the settings screen down with us.
            Log.e(TAG, "Unable to show the ColorOS switches", e);
            sBroken = true;
        }
    }

    private interface Setter {
        void set(boolean value);
    }

    private static void row(Composer composer, String title, String summary, MutableState state,
            Setter setter) throws ReflectiveOperationException {
        boolean checked = (Boolean) state.getValue();
        Function1 onChange = value -> {
            state.setValue(value);
            setter.set((Boolean) value);
            return Unit.INSTANCE;
        };
        sSwitch.invoke(null, title, summary, checked, onChange, null, null, null, null, false,
                null, null, null, composer, 0, 0, DEFAULTS);
    }
}
