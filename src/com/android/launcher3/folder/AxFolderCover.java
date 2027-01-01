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

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;

import androidx.annotation.Nullable;
import androidx.core.graphics.PathParser;

import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.ItemInfoWithIcon;

import java.util.Locale;

/** Front of a folder that hides its icons: the colour of the first app and a white sign. */
final class AxFolderCover {

    private static final String HEART = "M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 "
            + "4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 "
            + "22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z";
    private static final String NOTE = "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 "
            + "-4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z";
    private static final String CHAT = "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 "
            + "2,-2V4c0,-1.1 -0.9,-2 -2,-2z";
    private static final String PAD = "M21,6H3c-1.1,0 -2,0.9 -2,2v8c0,1.1 0.9,2 2,2h18c1.1,0 "
            + "2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2zM11,13H8v3H6v-3H3v-2h3V8h2v3h3v2zM15.5,15c-0.83,0 "
            + "-1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"
            + "M19.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S18.67,9 19.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 "
            + "-1.5,1.5z";
    private static final String BAG = "M20,6h-4V4c0,-1.11 -0.89,-2 -2,-2h-4c-1.11,0 -2,0.89 "
            + "-2,2v2H4c-1.11,0 -2,0.89 -2,2v11c0,1.11 0.89,2 2,2h16c1.11,0 2,-0.89 2,-2V8c0,-1.11 "
            + "-0.89,-2 -2,-2zM14,6h-4V4h4v2z";
    private static final String STAR = "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 "
            + "9.19,8.63 2,9.24l5.46,4.73L5.82,21z";

    private static final int TOP = 0xFFFF8FB1;
    private static final int BOTTOM = 0xFFA63A78;

    private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mSign = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mPath = new Path();
    private final RectF mShaded = new RectF();
    private int mColor;
    private boolean mReady;
    private String mData;
    private Path mSignPath;

    AxFolderCover() {
        mSign.setColor(Color.WHITE);
    }

    /** Fills [shape]. [alpha] 0..255. */
    void drawFill(Canvas canvas, @Nullable FolderInfo info, RectF bounds, @Nullable Path shape,
            int alpha) {
        int color = color(info);
        if (!mReady || color != mColor || !bounds.equals(mShaded)) {
            mReady = true;
            mColor = color;
            mShaded.set(bounds);
            int top = TOP;
            int bottom = BOTTOM;
            float[] hsv = new float[3];
            Color.colorToHSV(color, hsv);
            // Grey and black icons have no colour of their own.
            if (color != 0 && hsv[1] > 0.18f && hsv[2] > 0.15f) {
                float strong = Math.max(0.5f, Math.min(0.8f, hsv[1]));
                top = Color.HSVToColor(new float[] {hsv[0], strong * 0.7f, 1f});
                bottom = Color.HSVToColor(
                        new float[] {(hsv[0] + 345f) % 360f, Math.min(1f, strong * 1.1f), 0.62f});
            }
            mFill.setShader(new LinearGradient(bounds.left, bounds.top, bounds.right,
                    bounds.bottom, top, bottom, Shader.TileMode.CLAMP));
        }
        mFill.setAlpha(alpha);
        if (shape != null) canvas.drawPath(shape, mFill);
        else canvas.drawRect(bounds, mFill);
    }

    void drawSign(Canvas canvas, @Nullable FolderInfo info, RectF bounds) {
        String data = sign(info);
        if (mSignPath == null || !data.equals(mData)) {
            mData = data;
            mSignPath = PathParser.createPathFromPathData(data);
        }
        mPath.set(mSignPath);
        float size = Math.min(bounds.width(), bounds.height()) * 0.46f;
        canvas.save();
        canvas.translate(bounds.centerX() - size / 2f, bounds.centerY() - size / 2f);
        canvas.scale(size / 24f, size / 24f);
        canvas.drawPath(mPath, mSign);
        canvas.restore();
    }

    private static int color(@Nullable FolderInfo info) {
        if (info == null) return 0;
        for (ItemInfo item : info.getContents()) {
            if (item instanceof ItemInfoWithIcon icon && icon.bitmap != null) {
                return icon.bitmap.color | 0xFF000000;
            }
        }
        return 0;
    }

    private static String sign(@Nullable FolderInfo info) {
        String title = info == null || info.title == null ? ""
                : info.title.toString().toLowerCase(Locale.ROOT);
        if (has(title, "game", "play")) return PAD;
        if (has(title, "music", "audio", "song")) return NOTE;
        if (has(title, "social", "chat", "messag", "talk")) return CHAT;
        if (has(title, "work", "office", "tool", "util", "business")) return BAG;
        if (has(title, "google", "best", "star")) return STAR;
        return HEART;
    }

    private static boolean has(String title, String... words) {
        for (String word : words) {
            if (title.contains(word)) return true;
        }
        return false;
    }
}
