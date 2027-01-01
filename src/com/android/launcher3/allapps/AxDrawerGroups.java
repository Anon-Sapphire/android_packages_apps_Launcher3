/*
 * Copyright (C) 2027 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.allapps;

import static com.android.launcher3.LauncherPrefsExt.ALL_APPS_GROUPED_HIDDEN;
import static com.android.launcher3.LauncherPrefsExt.ALL_APPS_GROUPED_LAYOUT;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import androidx.annotation.WorkerThread;

import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.model.data.AppInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Sorts the apps into the groups of the grouped drawer and keeps the arrangement of the user. */
final class AxDrawerGroups {
    private static final String TAG = "AxDrawerGroups";
    private static final String USE_FILE = "ax_drawer_use";
    private static final double DAY_MS = 86400000d;
    private static final int MAX_SUGGESTIONS = 8;
    private static final int MAX_NEW = 12;

    static final int FULL = 4;
    static final int HALF = 2;
    static final int MAX_ROWS = 3;

    /** One group. Width is counted in icons: {@link #FULL} or {@link #HALF}. */
    static final class Group {
        final String id;
        final CharSequence title;
        int cols;
        int rows;
        boolean removed;
        List<String> keys;

        Group(String id, CharSequence title, int cols, int rows, List<String> keys) {
            this.id = id;
            this.title = title;
            this.cols = cols;
            this.rows = rows;
            this.keys = keys;
        }
    }

    private static final String SOCIAL = "social";
    private static final String FUN = "entertainment";
    private static final String TOOLS = "utilities";
    private static final String CREATE = "creativity";
    private static final String WORK = "work";
    private static final String TRAVEL = "travel";
    private static final String CONTACT = "contact";
    private static final String GAMES = "games";
    private static final String SHOP = "shopping";
    private static final String NEWS = "news";
    private static final String OTHER = "others";

    private static final List<String> ORDER = Arrays.asList(SOCIAL, FUN, TOOLS, CREATE, WORK,
            TRAVEL, CONTACT, GAMES, SHOP, NEWS, OTHER);
    private static final int[] TITLES = {R.string.grouped_drawer_social,
            R.string.grouped_drawer_entertainment, R.string.grouped_drawer_utilities,
            R.string.grouped_drawer_creativity, R.string.grouped_drawer_work,
            R.string.grouped_drawer_travel, R.string.grouped_drawer_contact,
            R.string.grouped_drawer_games, R.string.grouped_drawer_shopping,
            R.string.grouped_drawer_news, R.string.grouped_drawer_others};

    /** Many apps declare no category, so known words in the package name come first. */
    private static final String[][] WORDS = {
            {CONTACT, "dialer", "contacts", "messaging", "whatsapp", "telegram", "signal", ".mms",
                    "truecaller", ".orca", "imo.android", "viber"},
            {SOCIAL, "facebook", "instagram", "twitter", "snapchat", "reddit", "pinterest",
                    "musically", "discord", "linkedin", "barcelona"},
            {CREATE, "camera", "gallery", "photo", "canva", "capcut", "videoeditor", "lightroom",
                    "picsart", "snapseed", "inshot", "aperture", "glimpse"},
            {TRAVEL, ".maps", "uber", "careem", "indrive", "booking", "airbnb", "weather",
                    "foodpanda"},
            {SHOP, "shopping", "daraz", "aliexpress", "amazon.mshop", "temu"},
            {WORK, "docs", "office", "calendar", ".gm", "outlook", "meetings", "zoom", "slack",
                    "bank", "easypaisa", "jazzcash", "keep", "notes", "chatgpt", "claude"},
            {FUN, "youtube", "spotify", "netflix", "music", "video", "player", "twelve",
                    "primevideo"},
            {TOOLS, "settings", "calculator", "clock", "filemanager", "documentsui", ".files",
                    "recorder", "vending", "termux", "chrome", "browser", "translate", "manager"}};

    private AxDrawerGroups() { }

    private static SharedPreferences useFile(Context context) {
        return context.getSharedPreferences(USE_FILE, Context.MODE_PRIVATE);
    }

    /** Counts an app that was opened from the launcher. Half the weight is gone after five days. */
    @WorkerThread
    static void noteOpened(Context context, String pkg) {
        if (pkg == null) return;
        long now = System.currentTimeMillis();
        SharedPreferences file = useFile(context);
        double[] old = read(file.getString(pkg, ""));
        double weight = old == null ? 0 : old[0] * fresh(now - old[1]);
        file.edit().putString(pkg, (weight + 1) + " " + now).commit();
    }

    private static double[] read(Object value) {
        String[] v = String.valueOf(value).split(" ");
        if (v.length != 2) return null;
        try {
            return new double[] {Double.parseDouble(v[0]), Long.parseLong(v[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double fresh(double age) {
        return Math.pow(.5, Math.max(0, age) / DAY_MS / 5);
    }

    /** All groups in the order of the user, the removed ones included. */
    @WorkerThread
    static List<Group> build(Context context, Map<String, AppInfo> apps, List<String> predicted) {
        Set<String> hidden = LauncherPrefs.get(context).get(ALL_APPS_GROUPED_HIDDEN);
        Map<String, AppInfo> shown = new LinkedHashMap<>(apps);
        shown.keySet().removeAll(hidden);

        Map<String, Double> lastUsed = new HashMap<>();
        Map<String, Double> score = new HashMap<>();
        readUse(context, lastUsed, score);

        PackageManager pm = context.getPackageManager();
        Map<String, Double> installed = new HashMap<>();
        Map<String, String> category = new HashMap<>();
        for (AppInfo app : shown.values()) {
            String pkg = app.getTargetPackage();
            if (pkg == null || category.containsKey(pkg)) continue;
            boolean system = false;
            int declared = ApplicationInfo.CATEGORY_UNDEFINED;
            try {
                PackageInfo info = pm.getPackageInfo(pkg, 0);
                if (info.applicationInfo != null) {
                    declared = info.applicationInfo.category;
                    system = (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                }
                if (!system) installed.put(pkg, (double) info.firstInstallTime);
            } catch (PackageManager.NameNotFoundException e) {
                // An app of another profile: sort it by its name.
            }
            category.put(pkg, categoryOf(pkg.toLowerCase(Locale.ROOT), declared, system));
        }

        List<Group> groups = new ArrayList<>();
        groups.add(new Group("recent", context.getText(R.string.grouped_drawer_recents), FULL, 1,
                top(shown, lastUsed, FULL)));

        List<String> best = new ArrayList<>();
        addAll(best, predicted, shown.keySet());
        addAll(best, top(shown, score, MAX_SUGGESTIONS), shown.keySet());
        // The first days have little to go by: fill up with the newest apps.
        addAll(best, top(shown, installed, MAX_SUGGESTIONS), shown.keySet());
        groups.add(new Group("suggested", context.getText(R.string.grouped_drawer_suggestions),
                FULL, 2, best));

        Map<String, List<String>> byCategory = new HashMap<>();
        for (Map.Entry<String, AppInfo> e : shown.entrySet()) {
            String name = category.getOrDefault(e.getValue().getTargetPackage(), OTHER);
            byCategory.computeIfAbsent(name, k -> new ArrayList<>()).add(e.getKey());
        }
        for (int i = 0; i < ORDER.size(); i++) {
            List<String> keys = byCategory.get(ORDER.get(i));
            if (keys == null) continue;
            // Most used first, so that the large icons are the useful ones.
            keys.sort((a, b) -> Double.compare(
                    score.getOrDefault(shown.get(b).getTargetPackage(), 0d),
                    score.getOrDefault(shown.get(a).getTargetPackage(), 0d)));
            groups.add(new Group("cat:" + ORDER.get(i), context.getText(TITLES[i]), HALF, 2, keys));
        }
        groups.add(new Group("new", context.getText(R.string.grouped_drawer_new), HALF, 2,
                top(shown, installed, MAX_NEW)));
        groups.removeIf(g -> g.keys.isEmpty());
        return arrange(groups, LauncherPrefs.get(context).get(ALL_APPS_GROUPED_LAYOUT));
    }

    private static void addAll(List<String> to, Collection<String> from, Set<String> known) {
        for (String key : from) {
            if (to.size() >= MAX_SUGGESTIONS) return;
            if (known.contains(key) && !to.contains(key)) to.add(key);
        }
    }

    private static void readUse(Context context, Map<String, Double> last,
            Map<String, Double> score) {
        double now = System.currentTimeMillis();
        for (Map.Entry<String, ?> e : useFile(context).getAll().entrySet()) {
            double[] use = read(e.getValue());
            if (use == null) continue;
            last.put(e.getKey(), use[1]);
            score.put(e.getKey(), use[0] * fresh(now - use[1]));
        }
        try {
            ActivityManager am = context.getSystemService(ActivityManager.class);
            int n = 0;
            for (ActivityManager.RecentTaskInfo task : am.getRecentTasks(20,
                    ActivityManager.RECENT_IGNORE_UNAVAILABLE)) {
                ComponentName c = task.baseActivity != null ? task.baseActivity
                        : task.baseIntent == null ? null : task.baseIntent.getComponent();
                if (c == null) continue;
                // Newest first. Only the order counts.
                last.merge(c.getPackageName(), now - 1000d * n, Math::max);
                score.merge(c.getPackageName(), .5 - n * .02, Double::sum);
                n++;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "No recent apps", e);
        }
    }

    /** One icon for each app; a second copy of it has its own place in the groups. */
    private static List<String> top(Map<String, AppInfo> apps, Map<String, Double> by, int max) {
        List<String> keys = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, AppInfo> e : apps.entrySet()) {
            String pkg = e.getValue().getTargetPackage();
            if (by.containsKey(pkg) && seen.add(pkg)) keys.add(e.getKey());
        }
        keys.sort((a, b) -> Double.compare(by.get(apps.get(b).getTargetPackage()),
                by.get(apps.get(a).getTargetPackage())));
        return new ArrayList<>(keys.subList(0, Math.min(max, keys.size())));
    }

    private static String categoryOf(String pkg, int declared, boolean system) {
        if (declared == ApplicationInfo.CATEGORY_GAME) return GAMES;
        for (String[] words : WORDS) {
            for (int i = 1; i < words.length; i++) {
                if (pkg.contains(words[i])) return words[0];
            }
        }
        switch (declared) {
            case ApplicationInfo.CATEGORY_AUDIO:
            case ApplicationInfo.CATEGORY_VIDEO:
                return FUN;
            case ApplicationInfo.CATEGORY_IMAGE:
                return CREATE;
            case ApplicationInfo.CATEGORY_SOCIAL:
                return SOCIAL;
            case ApplicationInfo.CATEGORY_NEWS:
                return NEWS;
            case ApplicationInfo.CATEGORY_MAPS:
                return TRAVEL;
            case ApplicationInfo.CATEGORY_PRODUCTIVITY:
                return WORK;
            default:
                return system ? TOOLS : OTHER;
        }
    }

    /** Puts the groups into the saved order. Groups that are new since then come last. */
    static List<Group> arrange(List<Group> groups, String saved) {
        Map<String, Group> byId = new LinkedHashMap<>();
        for (Group g : groups) byId.put(g.id, g);
        List<Group> out = new ArrayList<>();
        try {
            JSONArray list = saved == null || saved.isEmpty() ? new JSONArray()
                    : new JSONArray(saved);
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                Group g = byId.remove(o.optString("id"));
                if (g == null) continue;
                g.cols = o.optInt("cols", g.cols) >= FULL ? FULL : HALF;
                g.rows = Math.max(1, Math.min(MAX_ROWS, o.optInt("rows", g.rows)));
                g.removed = o.optBoolean("removed");
                out.add(g);
            }
        } catch (JSONException e) {
            Log.w(TAG, "Saved drawer layout not readable", e);
        }
        out.addAll(byId.values());
        return out;
    }

    /**
     * Groups that have no app right now, for example recents after a restart, keep what was saved
     * for them.
     */
    static void save(Context context, List<Group> groups) {
        LauncherPrefs prefs = LauncherPrefs.get(context);
        JSONArray list = new JSONArray();
        Set<String> ids = new HashSet<>();
        try {
            for (Group g : groups) {
                ids.add(g.id);
                list.put(new JSONObject().put("id", g.id).put("cols", g.cols).put("rows", g.rows)
                        .put("removed", g.removed));
            }
            String old = prefs.get(ALL_APPS_GROUPED_LAYOUT);
            if (old != null && !old.isEmpty()) {
                JSONArray was = new JSONArray(old);
                for (int i = 0; i < was.length(); i++) {
                    JSONObject o = was.getJSONObject(i);
                    if (ids.add(o.optString("id"))) list.put(o);
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "Drawer layout not fully saved", e);
        }
        prefs.put(ALL_APPS_GROUPED_LAYOUT, list.toString());
    }
}
