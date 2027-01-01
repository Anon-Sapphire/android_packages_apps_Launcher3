/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.quickstep.util;

/**
 * The pieces of the Shatter animation: a grid with moved corners, two triangles in each cell. Each
 * piece turns, shrinks and drifts away from the tapped point. Same places and times as the shader
 * of Lunaris, calculated once for each piece and not for each pixel.
 */
final class ScreenOffShards {

    /** Corners on the screen, and where they lie on the picture. */
    float[] picture = new float[0];
    float[] source = new float[0];
    int[] pictureColors = new int[0];
    int pictureCount;
    /** Light along the cracks. */
    float[] light = new float[0];
    int[] lightColors = new int[0];
    int lightCount;

    private static final float LINE_PX = 2f;
    private static final float GLINT_PX = 6f;

    private final float[] mX = new float[3];
    private final float[] mY = new float[3];

    /** The hash of the shaders. */
    static float hash(float x, float y) {
        float a = fract(x * 0.1031f);
        float b = fract(y * 0.1031f);
        float c = fract(x * 0.1031f);
        final float d = a * (b + 33.33f) + b * (c + 33.33f) + c * (a + 33.33f);
        a += d;
        b += d;
        c += d;
        return fract((a + b) * c);
    }

    private static float fract(float v) {
        return v - (float) Math.floor(v);
    }

    private static float cornerX(int x, int y, float g) {
        return (x + (hash(x, y) - 0.5f) * 0.6f) * g;
    }

    private static float cornerY(int x, int y, float g) {
        return (y + (hash(x + 41.7f, y + 41.7f) - 0.5f) * 0.6f) * g;
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float smoothstep(float a, float b, float v) {
        final float t = clamp((v - a) / (b - a));
        return t * t * (3f - 2f * t);
    }

    void build(float w, float h, float cx, float cy, float t, int accent) {
        final float g = Math.min(w, h) / 6f;
        final int cols = (int) Math.ceil(w / g) + 2;
        final int rows = (int) Math.ceil(h / g) + 2;
        final int triangles = cols * rows * 2;
        if (picture.length < triangles * 6) {
            picture = new float[triangles * 6];
            source = new float[triangles * 6];
            pictureColors = new int[triangles * 3];
            light = new float[triangles * 3 * 2 * 12];
            lightColors = new int[triangles * 3 * 2 * 6];
        }
        pictureCount = 0;
        lightCount = 0;
        final float reach = Math.max(1f, (float) Math.hypot(
                Math.max(cx, w - cx), Math.max(cy, h - cy)));
        for (int y = -1; y < rows - 1; y++) {
            for (int x = -1; x < cols - 1; x++) {
                final boolean flip = hash(x + 7.3f, y + 7.3f) < 0.5f;
                for (int k = 0; k < 2; k++) {
                    // 00, 10, 01 and 10, 11, 01, or cut the other way.
                    final int ax = k == 0 || flip ? x : x + 1;
                    final int bx = x + 1;
                    final int by = k == 0 ? y : y + 1;
                    final int dx = k == 0 && flip ? x + 1 : x;
                    mX[0] = cornerX(ax, y, g);
                    mY[0] = cornerY(ax, y, g);
                    mX[1] = cornerX(bx, by, g);
                    mY[1] = cornerY(bx, by, g);
                    mX[2] = cornerX(dx, y + 1, g);
                    mY[2] = cornerY(dx, y + 1, g);
                    piece(x, y, k, g, cx, cy, reach, t, accent);
                }
            }
        }
    }

    private void piece(int x, int y, int k, float g, float cx, float cy, float reach, float t,
            int accent) {
        final float mx = (mX[0] + mX[1] + mX[2]) / 3f;
        final float my = (mY[0] + mY[1] + mY[2]) / 3f;
        final float r0 = hash(x * 1.37f + k * 3.1f, y * 1.37f + k * 3.1f);
        final float r1 = hash(x * 2.11f + k * 5.7f, y * 2.11f + k * 5.7f);
        final float away = (float) Math.hypot(mx - cx, my - cy);
        final float d = clamp(away / reach);
        final float gone = clamp((t - (0.12f + d * 0.38f + r0 * 0.1f)) / 0.4f);
        if (gone >= 1f) return;

        final float angle = (r1 - 0.5f) * 3f * gone * gone;
        final float scale = 1f - 0.55f * gone;
        final float push = g * (0.15f + 0.35f * r1) * gone;
        final float px = away > 0.001f ? mx + (mx - cx) / away * push : mx;
        final float py = away > 0.001f ? my + (my - cy) / away * push : my;
        final float cos = (float) Math.cos(angle) * scale;
        final float sin = (float) Math.sin(angle) * scale;
        final int grey = Math.round((1f - gone) * (1f - 0.25f * gone) * 255f);
        final int color = 0xFF000000 | grey << 16 | grey << 8 | grey;
        for (int i = 0; i < 3; i++) {
            final float sx = mX[i];
            final float sy = mY[i];
            final int at = pictureCount * 2;
            source[at] = sx;
            source[at + 1] = sy;
            final float ox = sx - mx;
            final float oy = sy - my;
            mX[i] = px + ox * cos - oy * sin;
            mY[i] = py + ox * sin + oy * cos;
            picture[at] = mX[i];
            picture[at + 1] = mY[i];
            pictureColors[pictureCount] = color;
            pictureCount++;
        }

        final float crack = smoothstep(d * 0.35f, d * 0.35f + 0.1f, t) * (1f - gone);
        if (crack <= 0.004f) return;
        final int line = scaled(0xFFFFFF, 0.85f * crack);
        final int glint = scaled(accent, 0.25f * crack);
        final float ix = (mX[0] + mX[1] + mX[2]) / 3f;
        final float iy = (mY[0] + mY[1] + mY[2]) / 3f;
        for (int i = 0; i < 3; i++) {
            final int j = (i + 1) % 3;
            strip(i, j, ix, iy, GLINT_PX * scale, glint);
            strip(i, j, ix, iy, LINE_PX * scale, line);
        }
    }

    private static int scaled(int color, float by) {
        final int r = Math.round((color >> 16 & 0xFF) * by);
        final int g = Math.round((color >> 8 & 0xFF) * by);
        final int b = Math.round((color & 0xFF) * by);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** Light along one side of a piece that fades towards the middle of the piece. */
    private void strip(int i, int j, float mx, float my, float width, int color) {
        final float ex = mX[j] - mX[i];
        final float ey = mY[j] - mY[i];
        final float length = (float) Math.hypot(ex, ey);
        if (length < 0.5f) return;
        final float deep = Math.abs(ex * (my - mY[i]) - ey * (mx - mX[i])) / length;
        final float part = Math.min(1f, width / Math.max(deep, 0.001f));
        // The inner corners lie on the way to the middle, so the strips of a piece never overlap.
        final float ax = mX[i] + (mx - mX[i]) * part;
        final float ay = mY[i] + (my - mY[i]) * part;
        final float bx = mX[j] + (mx - mX[j]) * part;
        final float by = mY[j] + (my - mY[j]) * part;
        corner(mX[i], mY[i], color);
        corner(mX[j], mY[j], color);
        corner(ax, ay, 0xFF000000);
        corner(mX[j], mY[j], color);
        corner(bx, by, 0xFF000000);
        corner(ax, ay, 0xFF000000);
    }

    private void corner(float x, float y, int color) {
        light[lightCount * 2] = x;
        light[lightCount * 2 + 1] = y;
        lightColors[lightCount] = color;
        lightCount++;
    }
}
