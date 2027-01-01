/*
 * Copyright (C) 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.folder;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.animation.Interpolator;

import androidx.annotation.Nullable;

import com.android.launcher3.AxDockBackground;
import com.android.launcher3.ConstantItem;
import com.android.launcher3.LauncherPrefChangeListener;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherPrefsExt;
import com.android.launcher3.LauncherSettings.Favorites;
import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.util.Executors;

/**
 * The look of the folders on the home screen and of the dock, as chosen in the settings. Every
 * first value is the look the launcher always had. The values are kept, as they are read while
 * drawing.
 */
public final class AxFolderStyle {

    public static final String LAYOUT_GRID = "grid";
    public static final String LAYOUT_FEATURED = "featured";
    public static final String LAYOUT_ROW = "row";
    public static final String LAYOUT_COVER = "cover";

    public static final String SHAPE_DEFAULT = "default";
    public static final String SHAPE_ROUNDED = "rounded";
    public static final String SHAPE_CIRCLE = "circle";
    public static final String SHAPE_SQUIRCLE = "squircle";
    public static final String SHAPE_FLOWER = "flower";

    public static final String OPEN_FULL = "full";

    public static final String DOCK_CAPSULE = "capsule";
    public static final String DOCK_ROUNDED = "rounded";
    public static final String DOCK_FULL = "full";
    public static final String DOCK_SEARCH = "search";
    public static final String DOCK_CLEAR = "clear";

    /** Corner curve of the squircle, 2 is a circle. */
    static final float SQUIRCLE = 3f;
    /** How deep the waves of the flower are. The glass draws the same flower. */
    static final float PETALS = 0.045f;
    private static final float ROUNDED_RADIUS = 0.28f;
    private static final int STEPS = 96;

    private static volatile Values sValues;
    // Held here, the preferences keep only a weak one.
    private static LauncherPrefChangeListener sListener;

    private record Values(String layout, String shape, String open, String dock) { }

    private AxFolderStyle() { }

    private static Values values(Context context) {
        Values values = sValues;
        if (values != null) return values;
        synchronized (AxFolderStyle.class) {
            Context app = context.getApplicationContext();
            LauncherPrefs prefs = LauncherPrefs.get(app != null ? app : context);
            if (sListener == null) {
                sListener = key -> {
                    sValues = null;
                    if (LauncherPrefsExt.DOCK_STYLE.getSharedPrefKey().equals(key)) {
                        Executors.MAIN_EXECUTOR.execute(AxDockBackground::refreshAll);
                    }
                };
                prefs.addListener(sListener, LauncherPrefsExt.FOLDER_LAYOUT,
                        LauncherPrefsExt.FOLDER_SHAPE, LauncherPrefsExt.FOLDER_OPEN_STYLE,
                        LauncherPrefsExt.DOCK_STYLE);
            }
            values = new Values(read(prefs, LauncherPrefsExt.FOLDER_LAYOUT),
                    read(prefs, LauncherPrefsExt.FOLDER_SHAPE),
                    read(prefs, LauncherPrefsExt.FOLDER_OPEN_STYLE),
                    read(prefs, LauncherPrefsExt.DOCK_STYLE));
            sValues = values;
            return values;
        }
    }

    private static String read(LauncherPrefs prefs, ConstantItem<String> item) {
        String value = prefs.get(item);
        return value != null ? value : "";
    }

    /** Whether a folder icon has to be drawn again after the setting [key] changed. */
    static boolean isIconKey(String key) {
        return LauncherPrefsExt.FOLDER_LAYOUT.getSharedPrefKey().equals(key)
                || LauncherPrefsExt.FOLDER_SHAPE.getSharedPrefKey().equals(key);
    }

    static String layout(Context context) {
        return values(context).layout;
    }

    static boolean isGrid(Context context) {
        String layout = layout(context);
        return !LAYOUT_FEATURED.equals(layout) && !LAYOUT_ROW.equals(layout)
                && !LAYOUT_COVER.equals(layout);
    }

    static boolean isCover(Context context) {
        return LAYOUT_COVER.equals(layout(context));
    }

    public static String dock(Context context) {
        return values(context).dock;
    }

    private static boolean isHome(@Nullable FolderInfo info) {
        return info != null && (info.container == Favorites.CONTAINER_DESKTOP
                || info.container == Favorites.CONTAINER_HOTSEAT);
    }

    /** Whether the folder opens over the whole screen: only upright phones and the home screen. */
    public static boolean opensFull(Context context, @Nullable FolderInfo info) {
        Configuration config = context.getResources().getConfiguration();
        return isHome(info) && isFull(context)
                && config.orientation == Configuration.ORIENTATION_PORTRAIT
                && config.smallestScreenWidthDp < 600;
    }

    public static boolean isFull(Context context) {
        return OPEN_FULL.equals(values(context).open);
    }

    /** The chosen shape for a folder of this size, {@link #SHAPE_DEFAULT} for the old look. */
    static String shape(Context context, float width, float height, boolean multiSpan) {
        String shape = values(context).shape;
        switch (shape) {
            case SHAPE_ROUNDED:
                // Large folders have round corners already.
                return multiSpan ? SHAPE_DEFAULT : shape;
            case SHAPE_CIRCLE:
            case SHAPE_FLOWER:
                // A wide or a tall folder can not be a circle.
                return Math.max(width, height) > 1.15f * Math.min(width, height)
                        ? SHAPE_SQUIRCLE : shape;
            case SHAPE_SQUIRCLE:
                return shape;
            default:
                return SHAPE_DEFAULT;
        }
    }

    /** Corner radius that is closest to the shape, for what can only draw round corners. */
    static float radius(String shape, RectF bounds) {
        float half = Math.min(bounds.width(), bounds.height()) / 2f;
        return switch (shape) {
            case SHAPE_ROUNDED -> 2f * half * ROUNDED_RADIUS;
            case SHAPE_SQUIRCLE -> half * 0.72f;
            default -> half;
        };
    }

    /** The outline of a folder that is dragged, null for the old look. Any thread. */
    @Nullable
    public static Path dragMask(Context context, Object item, Rect bounds) {
        if (!(item instanceof FolderInfo info) || !isHome(info)) return null;
        RectF b = new RectF(bounds);
        String shape = shape(context, b.width(), b.height(), info.spanX > 1 || info.spanY > 1);
        if (SHAPE_DEFAULT.equals(shape)) return null;
        Path path = new Path();
        addToPath(path, shape, b);
        return path;
    }

    static void addToPath(Path path, String shape, RectF bounds) {
        float half = Math.min(bounds.width(), bounds.height()) / 2f;
        switch (shape) {
            case SHAPE_ROUNDED, SHAPE_CIRCLE -> {
                float r = radius(shape, bounds);
                path.addRoundRect(bounds, r, r, Path.Direction.CW);
            }
            default -> {
                boolean flower = SHAPE_FLOWER.equals(shape);
                // What a longer side has more than the shorter one stays straight.
                float moreX = flower ? 0f : bounds.width() / 2f - half;
                float moreY = flower ? 0f : bounds.height() / 2f - half;
                for (int i = 0; i < STEPS; i++) {
                    double a = 2 * Math.PI * (i + 0.5) / STEPS;
                    double cos = Math.cos(a);
                    double sin = Math.sin(a);
                    double x;
                    double y;
                    if (flower) {
                        double r = half * (1 - PETALS + PETALS * Math.cos(8 * a));
                        x = r * cos;
                        y = r * sin;
                    } else {
                        x = Math.signum(cos)
                                * (half * Math.pow(Math.abs(cos), 2 / SQUIRCLE) + moreX);
                        y = Math.signum(sin)
                                * (half * Math.pow(Math.abs(sin), 2 / SQUIRCLE) + moreY);
                    }
                    float px = bounds.centerX() + (float) x;
                    float py = bounds.centerY() + (float) y;
                    if (i == 0) path.moveTo(px, py);
                    else path.lineTo(px, py);
                }
                path.close();
            }
        }
    }

    /**
     * Whether the point, from the middle of the folder, lies in the shape with a little room to
     * its edge. [round] is the corner radius of {@link #SHAPE_DEFAULT}.
     */
    static boolean contains(String shape, float width, float height, float round,
            float x, float y) {
        float half = Math.min(width, height) / 2f;
        float room = half * 0.08f;
        float px = Math.abs(x) + room;
        float py = Math.abs(y) + room;
        if (px > width / 2f || py > height / 2f) return false;
        if (SHAPE_FLOWER.equals(shape)) {
            double a = Math.atan2(y, x);
            return Math.hypot(x, y) + room <= half * (1 - PETALS + PETALS * Math.cos(8 * a));
        }
        float r = switch (shape) {
            case SHAPE_ROUNDED -> 2f * half * ROUNDED_RADIUS;
            case SHAPE_CIRCLE, SHAPE_SQUIRCLE -> half;
            default -> Math.min(round, half);
        };
        float curve = SHAPE_SQUIRCLE.equals(shape) ? SQUIRCLE : 2f;
        float cx = Math.abs(x) - (width / 2f - r);
        float cy = Math.abs(y) - (height / 2f - r);
        if (cx <= 0f || cy <= 0f) return true;
        return Math.pow(cx, curve) + Math.pow(cy, curve) <= Math.pow(r - room, curve);
    }

    /** Corner curve for the liquid glass, 0 is its own one. */
    static float glassCurve(String shape) {
        return switch (shape) {
            case SHAPE_DEFAULT -> 0f;
            case SHAPE_SQUIRCLE -> SQUIRCLE;
            default -> 2f;
        };
    }

    /** Corner radius for the liquid glass, below 0 is its own one. */
    static float glassRadius(String shape, RectF bounds) {
        if (SHAPE_DEFAULT.equals(shape)) return -1f;
        return SHAPE_ROUNDED.equals(shape) ? radius(shape, bounds)
                : Math.min(bounds.width(), bounds.height()) / 2f;
    }

    /**
     * A spring that comes to rest without passing its end, so it is safe for colours and alpha.
     * [speed] is its frequency times the duration.
     */
    static Interpolator spring(float speed) {
        double end = 1 - (1 + speed) * Math.exp(-speed);
        return t -> t >= 1f ? 1f : (float) ((1 - (1 + speed * t) * Math.exp(-speed * t)) / end);
    }

    /** Passes its end a little and comes back, for the icons in a folder. */
    static final Interpolator ICON_SPRING = t -> {
        if (t >= 1f) return 1f;
        // Stiffness 300, damping 0.8, over 400 ms.
        double w = 17.32 * 0.4;
        double d = w * 0.6;
        return (float) (1 - Math.exp(-0.8 * w * t)
                * (Math.cos(d * t) + 0.8 / 0.6 * Math.sin(d * t)) * (1 - t * t * t));
    };
}
