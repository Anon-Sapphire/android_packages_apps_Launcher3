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

import static com.android.launcher3.folder.AxFolderStyle.LAYOUT_COVER;
import static com.android.launcher3.folder.AxFolderStyle.LAYOUT_FEATURED;
import static com.android.launcher3.folder.AxFolderStyle.LAYOUT_ROW;

import android.content.Context;
import android.graphics.RectF;

import com.android.launcher3.folder.FolderPreviewLayout.ItemPlacement;
import com.android.launcher3.folder.FolderPreviewLayout.ItemRole;
import com.android.launcher3.folder.FolderPreviewLayout.Snapshot;
import com.android.launcher3.model.data.ItemInfo;

import java.util.ArrayList;
import java.util.List;

/** Places the icons of a folder on the home screen for the layouts that are not a grid. */
final class AxFolderLayout {

    /** Middle and size of each icon, as parts of the folder, from the middle of the folder. */
    private static final float[][] FEATURED = {
            {-.15f, -.15f, .53f},
            {.295f, -.295f, .2f}, {.295f, -.02f, .2f},
            {-.295f, .295f, .2f}, {0f, .295f, .2f}, {.295f, .295f, .2f},
    };
    private static final float[][] ROW = {
            {-.2f, 0f, .46f}, {.08f, 0f, .36f}, {.245f, 0f, .28f}, {.36f, 0f, .2f},
    };
    /** Icons are round enough that their corners need less room. */
    private static final float ICON_CORNER = .8f;

    private AxFolderLayout() { }

    /** Whether the folder shows something else than the grid. */
    static boolean isStyled(Context context, RectF bounds) {
        String layout = AxFolderStyle.layout(context);
        if (LAYOUT_COVER.equals(layout) || LAYOUT_ROW.equals(layout)) return true;
        // One large icon and small ones around it need a folder that is about as wide as high.
        return LAYOUT_FEATURED.equals(layout)
                && Math.max(bounds.width(), bounds.height())
                        <= 1.3f * Math.min(bounds.width(), bounds.height());
    }

    static Snapshot place(Context context, List<ItemInfo> items, RectF bounds, boolean isRtl) {
        List<ItemPlacement> out = new ArrayList<>();
        String layout = AxFolderStyle.layout(context);
        if (!LAYOUT_COVER.equals(layout)) {
            boolean row = LAYOUT_ROW.equals(layout);
            float[][] spots = row ? ROW : FEATURED;
            float side = Math.min(bounds.width(), bounds.height());
            float shiftX = 0f;
            float shiftY = 0f;
            int count = Math.min(items.size(), spots.length);
            if (row && count > 0 && count < spots.length) {
                // Fewer icons stay in the middle.
                float[] last = spots[count - 1];
                float[] first = spots[0];
                shiftX = -((first[0] - first[2] / 2f) + (last[0] + last[2] / 2f)) / 2f;
            } else if (!row && count == 1) {
                shiftX = shiftY = .15f;
            }
            for (int i = 0; i < count; i++) {
                float[] spot = spots[i];
                float x = (spot[0] + shiftX) * side;
                float y = (spot[1] + shiftY) * side;
                if (isRtl) x = -x;
                float half = spot[2] * side / 2f;
                float cx = bounds.centerX() + x;
                float cy = bounds.centerY() + y;
                // The last one opens the folder if there are more apps than places.
                boolean more = i == count - 1 && items.size() > count;
                out.add(new ItemPlacement(items.get(i),
                        more ? ItemRole.OVERVIEW : ItemRole.DIRECT,
                        new RectF(cx - half, cy - half, cx + half, cy + half)));
            }
        }
        return new Snapshot(new RectF(bounds), null, out);
    }

    /** Makes all icons smaller together until none of them passes the edge of the shape. */
    static Snapshot fit(Snapshot snapshot, String shape, float round) {
        List<ItemPlacement> items = snapshot.getItems();
        RectF bounds = snapshot.getBackgroundBounds();
        if (items.isEmpty() || fits(items, bounds, shape, round, 1f)) return snapshot;
        float low = .5f;
        float high = 1f;
        for (int i = 0; i < 9; i++) {
            float middle = (low + high) / 2f;
            if (fits(items, bounds, shape, round, middle)) low = middle;
            else high = middle;
        }
        List<ItemPlacement> out = new ArrayList<>(items.size());
        for (ItemPlacement p : items) {
            out.add(new ItemPlacement(p.getItem(), p.getRole(),
                    scaled(p.getBounds(), bounds, low)));
        }
        RectF overview = snapshot.getOverviewBounds();
        return new Snapshot(bounds,
                overview == null ? null : scaled(overview, bounds, low), out);
    }

    private static RectF scaled(RectF r, RectF around, float by) {
        float cx = around.centerX();
        float cy = around.centerY();
        return new RectF(cx + (r.left - cx) * by, cy + (r.top - cy) * by,
                cx + (r.right - cx) * by, cy + (r.bottom - cy) * by);
    }

    private static boolean fits(List<ItemPlacement> items, RectF bounds, String shape,
            float round, float by) {
        for (ItemPlacement p : items) {
            RectF r = p.getBounds();
            float x = (r.centerX() - bounds.centerX()) * by;
            float y = (r.centerY() - bounds.centerY()) * by;
            float half = r.width() / 2f * by;
            float corner = half * ICON_CORNER;
            // The corner that is furthest out, and the two sides next to it.
            float sx = x < 0f ? -1f : 1f;
            float sy = y < 0f ? -1f : 1f;
            if (!in(shape, bounds, round, x + sx * corner, y + sy * corner)
                    || !in(shape, bounds, round, x + sx * half, y)
                    || !in(shape, bounds, round, x, y + sy * half)) {
                return false;
            }
        }
        return true;
    }

    private static boolean in(String shape, RectF bounds, float round, float x, float y) {
        return AxFolderStyle.contains(shape, bounds.width(), bounds.height(), round, x, y);
    }
}
