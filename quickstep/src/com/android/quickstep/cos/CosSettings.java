/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.cos;

import android.app.ActivityThread;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemProperties;

import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;

import com.android.axion.preference.AxSwitchPreference;
import com.android.launcher3.LauncherPrefChangeListener;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherPrefsExt;
import com.android.launcher3.axion.glass.AxGlass;
import com.android.launcher3.util.Executors;

/**
 * Launcher settings switches for the ColorOS animations (Home screen page).
 *
 * The launcher cannot set persist.sys properties, so the switches live in device protected
 * shared preferences (readable before the first unlock). Until a switch is used, the old
 * properties decide, so the KernelSU module action keeps working as a default.
 */
public final class CosSettings {

    public static final String KEY_APP = "pref_cos_app_animations";
    public static final String KEY_SPRING_OPEN = "pref_spring_app_open";
    public static final String KEY_UNLOCK = "pref_cos_unlock_animation";
    public static final String KEY_UNLOCK_ORIGIN = "pref_unlock_origin_style";
    public static final String KEY_DOCK = "pref_dock_background";
    public static final String KEY_PRESS = "pref_icon_press_feedback";
    public static final String KEY_GLASS = "pref_liquid_glass";

    private static final String PREFS = "cos_animations";
    private static final String PROP_UNLOCK = "persist.sys.ax.unlock_anim";
    private static final String SCREEN_HOME = "settings_screen_home";

    private static volatile SharedPreferences sPrefs;
    // Read on every icon press, so kept in memory.
    private static volatile Boolean sPress;
    // Read for every glass that is drawn. Below 0: not read yet.
    private static volatile int sGlassAmount = -1;
    // Held here, the preferences keep only a weak one.
    private static LauncherPrefChangeListener sGlassListener;

    private CosSettings() { }

    private static SharedPreferences prefs(Context context) {
        SharedPreferences prefs = sPrefs;
        if (prefs == null) {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            prefs = app.createDeviceProtectedStorageContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sPrefs = prefs;
        }
        return prefs;
    }

    /** Whether the ColorOS app open / close / back / home motion is on. */
    public static boolean appAnimations(Context context) {
        boolean def = SystemProperties.getBoolean(CosAppAnimation.PROP_ENABLED, false);
        if (context == null) return def;
        return prefs(context).getBoolean(KEY_APP, def);
    }

    /** Whether the ColorOS home reveal after unlocking is on. */
    public static boolean unlockAnimation() {
        boolean def = SystemProperties.getBoolean(PROP_UNLOCK, true);
        Context context = ActivityThread.currentApplication();
        if (context == null) return def;
        return prefs(context).getBoolean(KEY_UNLOCK, def);
    }

    /**
     * Whether the unlock reveal uses the OriginOS style (dock first, then the rows rise from
     * the bottom with a bounce). Works on its own, without the ColorOS unlock switch.
     */
    public static boolean unlockOriginStyle() {
        Context context = ActivityThread.currentApplication();
        if (context == null) return false;
        return prefs(context).getBoolean(KEY_UNLOCK_ORIGIN, false);
    }

    /** Saves the OriginOS unlock style switch (read on every unlock). */
    public static void setUnlockOriginStyle(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_UNLOCK_ORIGIN, on).commit();
    }

    /** Whether the translucent dock panel is on (default on). */
    public static boolean dockBackground(Context context) {
        if (context == null) return true;
        return prefs(context).getBoolean(KEY_DOCK, true);
    }

    /** Whether the dock and folder icons use liquid glass (default off). */
    public static boolean liquidGlass(Context context) {
        if (context == null) return false;
        return prefs(context).getBoolean(KEY_GLASS, false);
    }

    /** From 0 (clear) to 100 (tinted). Main thread. */
    public static int glassAmount(Context context) {
        int amount = sGlassAmount;
        if (amount >= 0) return amount;
        Context app = context.getApplicationContext();
        LauncherPrefs prefs = LauncherPrefs.get(app != null ? app : context);
        if (sGlassListener == null) {
            sGlassListener = key -> {
                if (!LauncherPrefsExt.LIQUID_GLASS_TINT.getSharedPrefKey().equals(key)) return;
                Executors.MAIN_EXECUTOR.execute(() -> {
                    sGlassAmount = -1;
                    AxGlass.onTexturesChanged();
                });
            };
            prefs.addListener(sGlassListener, LauncherPrefsExt.LIQUID_GLASS_TINT);
        }
        amount = Math.max(0, Math.min(100, prefs.get(LauncherPrefsExt.LIQUID_GLASS_TINT)));
        sGlassAmount = amount;
        return amount;
    }

    /** Saves the liquid glass switch and redraws the dock and folders right away. */
    public static void setLiquidGlass(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_GLASS, on).commit();
        if (on) com.android.launcher3.axion.glass.AxGlass.refresh(context);
        else com.android.launcher3.axion.glass.AxGlass.onTexturesChanged();
        com.android.launcher3.AxDockBackground.refreshAll();
    }

    /** Whether icons sink and spring back when pressed (default on). */
    public static boolean iconPressFeedback(Context context) {
        Boolean press = sPress;
        if (press == null) {
            press = context == null || prefs(context).getBoolean(KEY_PRESS, true);
            sPress = press;
        }
        return press;
    }

    /** Saves the icon press switch; the next press uses it. */
    public static void setIconPressFeedback(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_PRESS, on).commit();
        sPress = on;
    }

    /** Saves the dock panel switch and applies it right away. */
    public static void setDockBackground(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_DOCK, on).commit();
        com.android.launcher3.AxDockBackground.refreshAll();
    }

    /** Saves the app animation switch and restarts the home screen to apply it. */
    public static void setAppAnimations(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_APP, on).commit();
        // The transition manager reads the switch once, when the launcher is created.
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> Process.killProcess(Process.myPid()), 400);
    }

    /** Whether apps open with a spring, on top of the ColorOS animations (default on). */
    public static boolean springOpen(Context context) {
        return prefs(context).getBoolean(KEY_SPRING_OPEN, true);
    }

    /** Saves the spring opening switch; the next app launch uses it. */
    public static void setSpringOpen(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_SPRING_OPEN, on).commit();
    }

    /** Saves the unlock animation switch (read on every unlock). */
    public static void setUnlockAnimation(Context context, boolean on) {
        prefs(context).edit().putBoolean(KEY_UNLOCK, on).commit();
    }

    /** Adds the switches to the launcher's Home screen settings page. */
    public static void addTo(PreferenceFragmentCompat fragment) {
        Context context = fragment.getContext();
        PreferenceScreen screen = fragment.getPreferenceScreen();
        if (context == null || screen == null) return;
        PreferenceGroup home = SCREEN_HOME.equals(screen.getKey())
                ? screen : (PreferenceGroup) screen.findPreference(SCREEN_HOME);
        if (home == null || home.findPreference(KEY_APP) != null) return;

        add(home, context, KEY_APP, "ColorOS app animations",
                "Open, close, back and home motion from ColorOS. The home screen restarts.",
                appAnimations(context), true);
        add(home, context, KEY_SPRING_OPEN, "Spring app opening",
                "Apps grow out of their icon with a soft spring. Needs ColorOS app animations.",
                springOpen(context), false);
        add(home, context, KEY_UNLOCK, "ColorOS unlock animation",
                "Home screen reveal after unlocking",
                unlockAnimation(), false);
        add(home, context, KEY_UNLOCK_ORIGIN, "OriginOS unlock style",
                "Dock first, then rows rise from the bottom with a bounce",
                unlockOriginStyle(), false);
        add(home, context, KEY_DOCK, "Lunaris dock plate",
                "Translucent panel behind the dock icons",
                dockBackground(context), false);
        add(home, context, KEY_GLASS, "Liquid glass",
                "Glass dock and folders that refract the wallpaper",
                liquidGlass(context), false);
        add(home, context, KEY_PRESS, "Icon press effect",
                "Icons sink when held and spring back when released",
                iconPressFeedback(context), false);
    }

    private static void add(PreferenceGroup group, Context context, String key, String title,
            String summary, boolean checked, boolean restart) {
        AxSwitchPreference pref = new AxSwitchPreference(context);
        pref.setKey(key);
        pref.setPersistent(false);
        pref.setTitle(title);
        pref.setSummary(summary);
        pref.setChecked(checked);
        pref.setOnPreferenceChangeListener((Preference p, Object value) -> {
            if (KEY_GLASS.equals(key)) {
                setLiquidGlass(context, (Boolean) value);
            } else if (KEY_DOCK.equals(key)) {
                setDockBackground(context, (Boolean) value);
            } else if (KEY_PRESS.equals(key)) {
                setIconPressFeedback(context, (Boolean) value);
            } else if (KEY_SPRING_OPEN.equals(key)) {
                setSpringOpen(context, (Boolean) value);
            } else if (KEY_UNLOCK_ORIGIN.equals(key)) {
                setUnlockOriginStyle(context, (Boolean) value);
            } else if (restart) {
                setAppAnimations(context, (Boolean) value);
            } else {
                setUnlockAnimation(context, (Boolean) value);
            }
            return true;
        });
        group.addPreference(pref);
    }
}
