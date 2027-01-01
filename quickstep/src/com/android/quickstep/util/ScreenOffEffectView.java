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

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.systemui.shared.system.QuickStepContract;

/**
 * One frame of a screen-off animation from Lunaris: a picture of the screen that burns, shatters or
 * is sucked into the tapped point. Used by {@link ScreenOffSuctionAnimator} and by the previews in
 * the settings.
 *
 * The looks are those of Lunaris with less work for the graphics chip: the noise comes from a small
 * picture, the blurred parts of Suction are drawn small, Shatter is a mesh and not a search through
 * 18 triangles for each pixel, and what is black or outside is left out early.
 */
public final class ScreenOffEffectView extends FrameLayout {

    public static final int STYLE_SUCTION = 0;
    public static final int STYLE_BURN = 1;
    public static final int STYLE_PULSE = 2;
    public static final int STYLE_SHATTER = 3;
    public static final int STYLE_NEON = 4;
    public static final int STYLE_HALFTONE = 5;
    public static final int STYLE_FLASH = 6;
    public static final int STYLE_THERMAL = 7;
    public static final int STYLE_PEEL = 8;
    public static final int STYLE_RIPPLE = 9;

    private static final long DURATION_MS = 500L;
    private static final long BURN_DURATION_MS = 650L;
    private static final long PULSE_DURATION_MS = 520L;
    private static final long SHATTER_DURATION_MS = 700L;
    private static final long FLASH_DURATION_MS = 450L;
    private static final long FX_DURATION_MS = 600L;

    private static final float PINCH = 0.32f;
    private static final float TWIST = 0.15f;
    private static final float STREAK = 0.03f;
    private static final float DEPTH = 0.55f;
    private static final float FEATHER_DP = 1.5f;
    private static final float CORE_BLUR_DP = 5f;
    private static final float HALO_BLUR_DP = 40f;
    private static final float CORE_INSET = 0.22f;
    private static final float END_RADIUS = 0.4f;
    private static final float EDGE_BLEND = 0.25f;
    private static final float EDGE_SOFTNESS = 0.35f;
    private static final float GRAIN_DP = 0.75f;
    private static final float GRAIN_DENSITY = 0.85f;
    private static final float GRAIN_DRIFT = 0.18f;

    private static final int LAYER_HALO = 0;
    private static final int LAYER_CORE = 1;
    private static final int LAYER_GRAIN = 2;

    private static final Interpolator COLLAPSE = new PathInterpolator(0.35f, 0.05f, 0.3f, 1f);
    private static final float PEAK_VELOCITY = peakVelocity();
    private static final Interpolator PULSE_CURVE =
            new PathInterpolator(0.45f, 0.05f, 0.55f, 0.95f);

    private static final float BURN_FRONT_START = 1.28f;
    private static final float BURN_FRONT_END = -0.52f;
    private static final float PULSE_WIDTH_START = 0.02f;
    private static final float PULSE_WIDTH_GROWTH = 0.03f;
    private static final float PULSE_BEND = 0.06f;
    private static final float PULSE_CHROMA = 0.012f;
    private static final float PEEL_RADIUS = 0.08f;
    private static final int DEFAULT_ACCENT = 0xFFFF6E40;

    /**
     * The values of the noise are in a small picture that repeats. One read gives what would
     * otherwise need four long calculations.
     */
    private static final String NOISE = ""
            + "uniform shader uNoise;\n"
            + "float hash(float2 cell) {\n"
            + "    return float(uNoise.eval(cell + 0.5).r);\n"
            + "}\n"
            + "float vnoise(float2 q) {\n"
            + "    float2 i = floor(q);\n"
            + "    float2 f = q - i;\n"
            + "    return float(uNoise.eval(i + f * f * (3.0 - 2.0 * f) + 0.5).r);\n"
            + "}\n"
            + "float fbm(float2 q) {\n"
            + "    float v = 0.0;\n"
            + "    float a = 0.5;\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "        v += a * vnoise(q);\n"
            + "        q = q * 2.03 + float2(17.1, 9.7);\n"
            + "        a *= 0.5;\n"
            + "    }\n"
            + "    return v / 0.9375;\n"
            + "}\n";

    private static final String BURN_SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uMinDim;\n"
            + "uniform float uFront;\n"
            + "uniform float uTime;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + NOISE
            + "half4 main(float2 p) {\n"
            + "    float dt = length(p - uCenter);\n"
            + "    float de = max(min(min(p.x, uSize.x - p.x), min(p.y, uSize.y - p.y)), 0.0);\n"
            + "    float base = dt / max(dt + de, 0.0001);\n"
            + "    base *= base;\n"
            + "    if (base - uFront > 0.5) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    if (base - uFront < -0.27) {\n"
            + "        return half4(uContent.eval(p).rgb, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float2 np = p / uMinDim;\n"
            + "    float s = base + (fbm(np * 4.0) - 0.5) * 0.24\n"
            + "            + (vnoise(np * 26.0) - 0.5) * 0.05;\n"
            + "    float e = s - uFront;\n"
            + "    if (e > 0.34) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float3 c;\n"
            + "    if (e < 0.0) {\n"
            + "        float heat = smoothstep(-0.12, 0.0, e);\n"
            + "        float2 src = p;\n"
            + "        if (heat > 0.0) {\n"
            + "            float2 warp = float2(vnoise(np * 18.0 + float2(0.0, uTime * 3.0)),\n"
            + "                    vnoise(np * 18.0 + float2(7.3, -uTime * 3.0))) - 0.5;\n"
            + "            src = clamp(p + warp * (0.006 * heat * uMinDim), float2(0.0), uSize);\n"
            + "        }\n"
            + "        c = float3(uContent.eval(src).rgb);\n"
            + "        c = mix(c, c * 0.55 + accent * 0.12, heat * 0.7);\n"
            + "        c *= 1.0 - 0.85 * smoothstep(-0.035, -0.004, e);\n"
            + "        c += accent * (exp(e / 0.006) * 0.9);\n"
            + "    } else {\n"
            + "        float rim = exp(-e / 0.010);\n"
            + "        float glow = exp(-e / 0.045) * 0.55;\n"
            + "        float flick = 0.65 + 0.7 * vnoise(np * 30.0 + float2(0.0, uTime * 8.0));\n"
            + "        c = accent * ((rim * 1.3 + glow) * flick);\n"
            + "        c = mix(c, float3(1.0, 0.96, 0.88),\n"
            + "                clamp(rim * flick - 0.6, 0.0, 1.0) * 0.8);\n"
            + "        float2 cg = np * 60.0;\n"
            + "        float2 cell = floor(cg);\n"
            + "        float h = hash(cell);\n"
            + "        if (h > 0.965) {\n"
            + "            float spark = smoothstep(0.38, 0.08, length(fract(cg) - 0.5));\n"
            + "            float life = 1.0 - smoothstep(0.0, 0.12 + 0.2 * hash(cell + float2(31.0, 77.0)), e);\n"
            + "            float tw = 0.6 + 0.4 * sin(uTime * 40.0 + h * 90.0);\n"
            + "            c += accent * (spark * life * tw * 1.6);\n"
            + "        }\n"
            + "    }\n"
            + "    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    private static final String PULSE_SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uRadius;\n"
            + "uniform float uWidth;\n"
            + "uniform float uBend;\n"
            + "uniform float uChroma;\n"
            + "uniform float uGlow;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + "half4 main(float2 p) {\n"
            + "    float2 d = p - uCenter;\n"
            + "    float r = length(d);\n"
            + "    float x = (r - uRadius) / uWidth;\n"
            + "    if (x > 8.0) {\n"
            + "        return half4(uContent.eval(p).rgb, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float tail = exp(x * 0.6) * 0.35;\n"
            + "    if (x < -8.0) {\n"
            + "        return half4(half3(clamp(accent * (tail * uGlow), 0.0, 1.0)), 1.0);\n"
            + "    }\n"
            + "    float3 c = float3(0.0);\n"
            + "    if (x > -0.3) {\n"
            + "        float2 dir = r > 0.0001 ? d / r : float2(0.0);\n"
            + "        float wave = x * exp(-x * x * 0.5);\n"
            + "        float2 src = p - dir * (uBend * wave);\n"
            + "        float2 ca = dir * (uChroma * exp(-x * x * 0.25));\n"
            + "        c.r = float(uContent.eval(clamp(src + ca, float2(0.0), uSize)).r);\n"
            + "        c.g = float(uContent.eval(clamp(src, float2(0.0), uSize)).g);\n"
            + "        c.b = float(uContent.eval(clamp(src - ca, float2(0.0), uSize)).b);\n"
            + "        c *= smoothstep(-0.3, 0.6, x);\n"
            + "    }\n"
            + "    float core = exp(-x * x * 2.0);\n"
            + "    float halo = x < 0.0 ? tail : exp(-x * 1.6) * 0.35;\n"
            + "    c += accent * ((core * 1.4 + halo) * uGlow);\n"
            + "    c = mix(c, float3(1.0), core * core * core * 0.5 * uGlow);\n"
            + "    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);\n"
            + "}\n";

    private static final String FX_HEADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uMinDim;\n"
            + "uniform float uReach;\n"
            + "uniform float uT;\n"
            + "uniform float2 uCorner;\n"
            + "uniform float2 uDir;\n"
            + "uniform float uFront;\n"
            + "uniform float uRadius;\n"
            + "layout(color) uniform half4 uAccent;\n"
            + NOISE
            + "float3 tex(float2 q) {\n"
            + "    return float3(uContent.eval(clamp(q, float2(0.0), uSize)).rgb);\n"
            + "}\n"
            + "float luma(float3 c) {\n"
            + "    return dot(c, float3(0.2126, 0.7152, 0.0722));\n"
            + "}\n"
            + "float outward(float2 q) {\n"
            + "    return clamp(length(q - uCenter) / uReach, 0.0, 1.0);\n"
            + "}\n";

    private static final String NEON_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    float lt = clamp((uT - (1.0 - outward(p)) * 0.35) / 0.65, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float k = max(1.5, uMinDim / 540.0);\n"
            + "    float glow = smoothstep(0.0, 0.25, lt) * (1.0 - smoothstep(0.55, 1.0, lt));\n"
            + "    float a = luma(tex(p + float2(-k, -k)));\n"
            + "    float b = luma(tex(p + float2(k, -k)));\n"
            + "    float d = luma(tex(p + float2(-k, k)));\n"
            + "    float e = luma(tex(p + float2(k, k)));\n"
            + "    float gx = 1.7 * (b + e - a - d);\n"
            + "    float gy = 1.7 * (d + e - a - b);\n"
            + "    float edge = clamp(length(float2(gx, gy)) * 1.6, 0.0, 1.0);\n"
            + "    float fill = 1.0 - smoothstep(0.0, 0.4, lt);\n"
            + "    float flick = 0.85 + 0.15 * sin(uT * 60.0 + p.y * 0.05);\n"
            + "    float3 col = c * fill + accent * (edge * glow * 1.6 * flick)\n"
            + "            + float3(edge * edge * edge * glow * 0.6);\n"
            + "    return half4(half3(min(col, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String HALFTONE_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    if (uT <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    float g = max(6.0, uMinDim / 46.0);\n"
            + "    float2 q = float2(0.8660254 * p.x + 0.5 * p.y,\n"
            + "            -0.5 * p.x + 0.8660254 * p.y) / g;\n"
            + "    float2 cell = floor(q) + 0.5;\n"
            + "    float2 center = float2(0.8660254 * cell.x - 0.5 * cell.y,\n"
            + "            0.5 * cell.x + 0.8660254 * cell.y) * g;\n"
            + "    float lt = clamp((uT - (1.0 - outward(center)) * 0.4) / 0.6, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float3 cc = tex(center);\n"
            + "    float l = luma(cc);\n"
            + "    float radius = (0.15 + 0.85 * sqrt(l)) * 0.62\n"
            + "            * (1.0 - smoothstep(0.35, 1.0, lt));\n"
            + "    float aa = 1.2 / g;\n"
            + "    float dist = length(fract(q) - 0.5);\n"
            + "    float mask = 1.0 - smoothstep(radius - aa, radius + aa, dist);\n"
            + "    float3 ink = mix(cc, float3(uAccent.rgb) * (0.35 + 0.9 * l), 0.55)\n"
            + "            * (mask * (1.0 - smoothstep(0.85, 1.0, lt)));\n"
            + "    float3 col = mix(c, min(ink, float3(1.0)), smoothstep(0.0, 0.3, lt));\n"
            + "    return half4(half3(col), 1.0);\n"
            + "}\n";

    private static final String FLASH_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    if (uT <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    float3 accent = float3(uAccent.rgb);\n"
            + "    float lt = clamp((uT - outward(p) * 0.3) / 0.7, 0.0, 1.0);\n"
            + "    float expo = smoothstep(0.0, 0.4, lt);\n"
            + "    float3 col = 1.0 - pow(max(1.0 - c, float3(0.0)), float3(1.0 + 7.0 * expo));\n"
            + "    col = mix(col, float3(1.0), expo * expo);\n"
            + "    col = mix(col, accent, smoothstep(0.4, 0.7, lt));\n"
            + "    float r = length(p - uCenter) / uMinDim;\n"
            + "    float pop = sin(clamp(uT / 0.6, 0.0, 1.0) * 3.14159265);\n"
            + "    col += accent * (exp(-r * 3.0) * pop * 0.5);\n"
            + "    col *= 1.0 - smoothstep(0.55, 1.0, lt);\n"
            + "    return half4(half3(min(col, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String THERMAL_SHADER = FX_HEADER
            + "float3 thermal(float h) {\n"
            + "    float3 a = mix(float3(0.0), float3(0.32, 0.0, 0.45), smoothstep(0.0, 0.2, h));\n"
            + "    a = mix(a, float3(0.85, 0.05, 0.25), smoothstep(0.2, 0.45, h));\n"
            + "    a = mix(a, float3(1.0, 0.5, 0.0), smoothstep(0.45, 0.7, h));\n"
            + "    a = mix(a, float3(1.0, 0.92, 0.3), smoothstep(0.7, 0.88, h));\n"
            + "    return mix(a, float3(1.0), smoothstep(0.88, 1.0, h));\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float3 c = tex(p);\n"
            + "    float lt = clamp((uT - (1.0 - outward(p)) * 0.3) / 0.7, 0.0, 1.0);\n"
            + "    if (lt <= 0.0) {\n"
            + "        return half4(half3(c), 1.0);\n"
            + "    }\n"
            + "    if (lt >= 1.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float cool = smoothstep(0.25, 1.0, lt);\n"
            + "    float2 np = p / (uMinDim * 0.02) + float2(0.0, uT * 4.0);\n"
            + "    float shimmer = (vnoise(np) - 0.5) * 0.06;\n"
            + "    float heat = max((luma(c) * 0.85 + 0.15 + shimmer) * (1.0 - cool), 0.0);\n"
            + "    return half4(half3(mix(c, thermal(heat), smoothstep(0.0, 0.3, lt))), 1.0);\n"
            + "}\n";

    private static final String PEEL_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float s = dot(p - uCorner, uDir);\n"
            + "    float x = s - uFront;\n"
            + "    float r = uRadius;\n"
            + "    if (x >= r) {\n"
            + "        float shadow = 1.0 - 0.45 * (1.0 - smoothstep(0.0, r * 1.5, x - r));\n"
            + "        return half4(half3(tex(p) * shadow), 1.0);\n"
            + "    }\n"
            + "    if (x <= -r) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float phi = 3.14159265 - asin(clamp(x / r, -1.0, 1.0));\n"
            + "    float u = uFront - r * phi;\n"
            + "    if (u < 0.0) {\n"
            + "        return half4(half3(x > 0.0 ? tex(p) * 0.55 : float3(0.0)), 1.0);\n"
            + "    }\n"
            + "    float3 c = tex(p + (u - s) * uDir);\n"
            + "    float shade = 0.35 + 0.65 * (-cos(phi));\n"
            + "    c = c * shade * 0.9 + float3(uAccent.rgb) * (0.1 * shade);\n"
            + "    return half4(half3(min(c, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String RIPPLE_SHADER = FX_HEADER
            + "half4 main(float2 p) {\n"
            + "    float2 dv = p - uCenter;\n"
            + "    float r = length(dv);\n"
            + "    float rn = r / uReach;\n"
            + "    float front = uT * 1.6;\n"
            + "    if (rn >= front) {\n"
            + "        return half4(half3(tex(p)), 1.0);\n"
            + "    }\n"
            + "    float k = front - rn;\n"
            + "    float sink = 1.0 - smoothstep(0.0, 0.5, k);\n"
            + "    if (sink <= 0.0) {\n"
            + "        return half4(0.0, 0.0, 0.0, 1.0);\n"
            + "    }\n"
            + "    float2 dir = r > 0.0001 ? dv / r : float2(0.0);\n"
            + "    float amp = uMinDim * 0.018 * exp(-k * 2.5) * smoothstep(0.0, 0.04, k);\n"
            + "    float ph = rn * 46.0 - uT * 30.0;\n"
            + "    float3 c = tex(p + dir * (sin(ph) * amp));\n"
            + "    float spec = pow(max(cos(ph), 0.0), 6.0) * exp(-k * 3.0) * 0.35\n"
            + "            * smoothstep(0.0, 0.04, k);\n"
            + "    c = (c + mix(float3(1.0), float3(uAccent.rgb), 0.5) * spec) * sink;\n"
            + "    return half4(half3(min(c, float3(1.0))), 1.0);\n"
            + "}\n";

    private static final String SUCTION_SHADER = ""
            + "uniform shader uContent;\n"
            + "uniform float2 uSize;\n"
            + "uniform float2 uCenter;\n"
            + "uniform float uReach;\n"
            + "uniform float uCollapse;\n"
            + "uniform float uPinch;\n"
            + "uniform float uTwist;\n"
            + "uniform float uStreak;\n"
            + "uniform float uFade;\n"
            + "uniform float uDepth;\n"
            + "uniform float uFeather;\n"
            + "uniform float uRound;\n"
            + "uniform float uRadius;\n"
            + "uniform float uBlend;\n"
            + "uniform float uSoft;\n"
            + "uniform float uInset;\n"
            + "uniform float uLayer;\n"
            + "uniform float uGrain;\n"
            + "uniform float uGrainSize;\n"
            + "uniform float uGrainDensity;\n"
            + "uniform float uTime;\n"
            + "uniform float uDrift;\n"
            + "float hash(float2 q) {\n"
            + "    float3 p3 = fract(float3(q.xyx) * 0.1031);\n"
            + "    p3 += dot(p3, p3.yzx + 33.33);\n"
            + "    return fract((p3.x + p3.y) * p3.z);\n"
            + "}\n"
            + "float coverage(float2 q, float feather) {\n"
            + "    float2 h = uSize * 0.5;\n"
            + "    float2 k = abs(q - h) - (h - uRound);\n"
            + "    float sdr = length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - uRound;\n"
            + "    float sdc = length(q - h) - uRadius;\n"
            + "    float m = clamp(0.5 + 0.5 * (sdc - sdr) / uBlend, 0.0, 1.0);\n"
            + "    float sd = mix(sdr, sdc, m) + uBlend * m * (1.0 - m) + uInset;\n"
            + "    return smoothstep(0.0, 1.0, clamp(-sd / feather, 0.0, 1.0));\n"
            + "}\n"
            + "float4 tap(float2 q, float feather) {\n"
            + "    float c = coverage(q, feather);\n"
            + "    return float4(float4(uContent.eval(q)).rgb * c, c);\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "    float s = max(1.0 - uCollapse, 0.0005);\n"
            + "    float2 d = p - uCenter;\n"
            + "    float r = length(d);\n"
            + "    float v = r / (uReach * s);\n"
            + "    float w = clamp(1.0 - v, 0.0, 1.0);\n"
            + "    float rs = v * (1.0 + uPinch * w * w);\n"
            + "    float a = uTwist * w * w;\n"
            + "    float ca = cos(a);\n"
            + "    float sa = sin(a);\n"
            + "    float2 dir = r > 0.0001 ? d / r : float2(0.0);\n"
            + "    dir = float2(dir.x * ca - dir.y * sa, dir.x * sa + dir.y * ca);\n"
            + "    float2 src = uCenter + dir * (rs * uReach);\n"
            + "    float2 off = abs(src - uSize * 0.5) - uSize * 0.5;\n"
            + "    if (max(off.x, off.y) > 0.0) {\n"
            + "        return half4(0.0);\n"
            + "    }\n"
            + "    float feather = max(uFeather / s, uSoft + 0.001);\n"
            + "    float shade = 1.0 - uDepth * exp(-3.0 * v);\n"
            + "    if (uLayer > 1.5) {\n"
            + "        float4 c = tap(src, feather);\n"
            + "        float band = smoothstep(0.0, 0.2, c.a)\n"
            + "                * (1.0 - smoothstep(0.6, 1.0, c.a));\n"
            + "        float2 nrm = r > 0.0001 ? d / r : float2(0.0);\n"
            + "        float den = band * uGrainDensity * 0.65;\n"
            + "        if (den < 0.04) {\n"
            + "            return half4(0.0);\n"
            + "        }\n"
            + "        float2 cell = floor((p + nrm * uDrift) / uGrainSize);\n"
            + "        float th = 0.1 + 0.9 * hash(cell);\n"
            + "        float2 cell2 = floor((p + nrm * (uDrift * 0.6)) / uGrainSize) + 41.0;\n"
            + "        float th2 = 0.1 + 0.9 * hash(cell2);\n"
            + "        float vis = max(smoothstep(th - 0.06, th + 0.06, den),\n"
            + "                smoothstep(th2 - 0.06, th2 + 0.06, den));\n"
            + "        float k = vis * uGrain * uFade;\n"
            + "        float glint = 0.85 + 0.3 * (0.5 + 0.5 * sin(uTime * 9.0\n"
            + "                + hash(cell + 17.0) * 6.2831));\n"
            + "        float3 base = c.rgb / max(c.a, 0.0001);\n"
            + "        float3 grain = clamp(base * (1.15 * glint) + 0.08, 0.0, 1.0) * shade;\n"
            + "        return half4(half3(grain * k), half(k));\n"
            + "    }\n"
            + "    float4 col;\n"
            + "    if (uStreak < 0.5) {\n"
            + "        col = tap(src, feather);\n"
            + "    } else {\n"
            + "        float4 acc = float4(0.0);\n"
            + "        float total = 0.0;\n"
            + "        for (int i = 0; i < 6; i++) {\n"
            + "            float f = float(i) / 5.0;\n"
            + "            float wt = 1.0 - 0.7 * f;\n"
            + "            acc += tap(src + dir * (f * uStreak), feather) * wt;\n"
            + "            total += wt;\n"
            + "        }\n"
            + "        col = acc / total;\n"
            + "    }\n"
            + "    float3 rgb = col.rgb * (shade * uFade);\n"
            + "    return half4(half3(rgb), half(col.a * uFade));\n"
            + "}\n";

    private static Bitmap sNoise;

    private final int mStyle;
    private final Bitmap mContent;
    private final BitmapShader mContentShader;
    /** 1 on the real screen, smaller in a preview. */
    private final float mScale;
    private final float mDensity;
    private final int[] mLocation = new int[2];
    private float mTapX;
    private float mTapY;
    private boolean mTapOnScreen;
    private float mProgress;

    // Every style but Suction.
    @Nullable private RuntimeShader mEffect;
    @Nullable private ScreenOffShards mShards;
    private final Paint mPaint = new Paint();
    private final Paint mLightPaint = new Paint();
    private int mAccent;

    // Suction. The sharp core gives way to a half size one as soon as it is blurred.
    @Nullable private SuctionView mHalo;
    @Nullable private SuctionView mCore;
    @Nullable private SuctionView mSoftCore;
    @Nullable private SuctionView mGrain;

    /** @param scale size of this view compared with the screen */
    public ScreenOffEffectView(@NonNull Context context, @NonNull Bitmap content, int style,
            float scale) {
        super(context);
        mStyle = style;
        mContent = content;
        mScale = scale;
        mDensity = context.getResources().getDisplayMetrics().density * scale;
        mContentShader = contentShader();
        setBackgroundColor(Color.BLACK);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (style == STYLE_SUCTION) {
            addView(mHalo = new SuctionView(context, LAYER_HALO, 0.25f));
            addView(mCore = new SuctionView(context, LAYER_CORE, 1f));
            addView(mSoftCore = new SuctionView(context, LAYER_CORE, 0.5f));
            addView(mGrain = new SuctionView(context, LAYER_GRAIN, 1f));
            showSuctionLayers();
            return;
        }
        setWillNotDraw(false);
        mAccent = resolveAccent(context);
        if (style == STYLE_SHATTER) {
            mShards = new ScreenOffShards();
            mPaint.setShader(mContentShader);
            mLightPaint.setBlendMode(BlendMode.PLUS);
            return;
        }
        mEffect = new RuntimeShader(shaderFor(style));
        mEffect.setColorUniform("uAccent", mAccent);
        if (style != STYLE_PULSE) {
            BitmapShader noise = new BitmapShader(noise(), Shader.TileMode.REPEAT,
                    Shader.TileMode.REPEAT);
            noise.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            mEffect.setInputBuffer("uNoise", noise);
        }
        mPaint.setShader(mEffect);
    }

    /** The point everything starts from or falls into, on the screen. */
    public void setTapOnScreen(float x, float y) {
        mTapX = x;
        mTapY = y;
        mTapOnScreen = true;
    }

    /** The same point as a part of the width and the height of this view. */
    public void setTapInView(float x, float y) {
        mTapX = x;
        mTapY = y;
        mTapOnScreen = false;
    }

    public void setProgress(float progress) {
        mProgress = progress;
        if (mStyle == STYLE_SUCTION) {
            showSuctionLayers();
        } else {
            invalidate();
        }
    }

    private BitmapShader contentShader() {
        BitmapShader shader = new BitmapShader(mContent, Shader.TileMode.CLAMP,
                Shader.TileMode.CLAMP);
        shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        return shader;
    }

    private float tapX(float width) {
        float x = mTapX * getWidth();
        if (mTapOnScreen) {
            getLocationOnScreen(mLocation);
            x = mTapX - mLocation[0];
        }
        return Math.max(0f, Math.min(getWidth(), x)) * width / getWidth();
    }

    private float tapY(float height) {
        float y = mTapY * getHeight();
        if (mTapOnScreen) {
            getLocationOnScreen(mLocation);
            y = mTapY - mLocation[1];
        }
        return Math.max(0f, Math.min(getHeight(), y)) * height / getHeight();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        Matrix matrix = new Matrix();
        matrix.setScale((float) w / mContent.getWidth(), (float) h / mContent.getHeight());
        mContentShader.setLocalMatrix(matrix);
        if (mEffect != null) mEffect.setInputShader("uContent", mContentShader);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        final int w = right - left;
        final int h = bottom - top;
        for (int i = 0; i < getChildCount(); i++) {
            SuctionView layer = (SuctionView) getChildAt(i);
            int lw = Math.max(1, Math.round(w * layer.mSize));
            int lh = Math.max(1, Math.round(h * layer.mSize));
            layer.layout(0, 0, lw, lh);
            layer.setPivotX(0f);
            layer.setPivotY(0f);
            layer.setScaleX((float) w / lw);
            layer.setScaleY((float) h / lh);
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        final int w = getWidth();
        final int h = getHeight();
        // Without the chip there are no shaders, for example in a picture of this view.
        if (w <= 0 || h <= 0 || !canvas.isHardwareAccelerated()) return;
        final float cx = tapX(w);
        final float cy = tapY(h);
        if (mShards != null) {
            mShards.build(w, h, cx, cy, mProgress, mAccent);
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, mShards.pictureCount * 2,
                    mShards.picture, 0, mShards.source, 0, mShards.pictureColors, 0, null, 0, 0,
                    mPaint);
            if (mShards.lightCount > 0) {
                canvas.drawVertices(Canvas.VertexMode.TRIANGLES, mShards.lightCount * 2,
                        mShards.light, 0, null, 0, mShards.lightColors, 0, null, 0, 0,
                        mLightPaint);
            }
            return;
        }
        final RuntimeShader shader = mEffect;
        if (shader == null) return;
        setEffectUniforms(shader, w, h, cx, cy);
        canvas.drawPaint(mPaint);
    }

    private void setEffectUniforms(RuntimeShader shader, int w, int h, float cx, float cy) {
        final float minDim = Math.min(w, h);
        final float t = mProgress;

        shader.setFloatUniform("uSize", w, h);
        shader.setFloatUniform("uCenter", cx, cy);
        if (mStyle == STYLE_BURN) {
            shader.setFloatUniform("uMinDim", minDim);
            shader.setFloatUniform("uFront",
                    BURN_FRONT_START + (BURN_FRONT_END - BURN_FRONT_START) * t);
            shader.setFloatUniform("uTime", t * BURN_DURATION_MS / 1000f);
        } else if (mStyle != STYLE_PULSE) {
            final float reach = Math.max(1f, farthest(cx, cy, w, h));
            shader.setFloatUniform("uMinDim", minDim);
            shader.setFloatUniform("uReach", reach);
            shader.setFloatUniform("uT", t);
            if (mStyle == STYLE_PEEL) {
                final float cornerX = cx < w * 0.5f ? w : 0f;
                final float cornerY = cy < h * 0.5f ? h : 0f;
                final float dx = w - 2f * cornerX;
                final float dy = h - 2f * cornerY;
                final float span = Math.max(1f, (float) Math.hypot(dx, dy));
                final float radius = Math.max(2f, PEEL_RADIUS * minDim);
                final float start = -2.5f * radius - 1f;
                shader.setFloatUniform("uCorner", cornerX, cornerY);
                shader.setFloatUniform("uDir", dx / span, dy / span);
                shader.setFloatUniform("uRadius", radius);
                shader.setFloatUniform("uFront", start + (span + radius + 1f - start) * t);
            }
        } else {
            final float reach = Math.max(1f, farthest(cx, cy, w, h));
            final float width = Math.max(1f,
                    (PULSE_WIDTH_START + PULSE_WIDTH_GROWTH * t) * minDim);
            final float radius = -2f * width
                    + (reach + 10f * width) * PULSE_CURVE.getInterpolation(t);
            shader.setFloatUniform("uRadius", radius);
            shader.setFloatUniform("uWidth", width);
            shader.setFloatUniform("uBend", PULSE_BEND * minDim * (1f - 0.5f * t)
                    * smootherstep(0f, 0.08f, t));
            shader.setFloatUniform("uChroma", PULSE_CHROMA * minDim
                    * smootherstep(0f, 0.08f, t));
            shader.setFloatUniform("uGlow",
                    smootherstep(0f, 0.08f, t) * (1f - smootherstep(0.8f, 1f, t)));
        }
    }

    /** Only the layers that show something are drawn. */
    private void showSuctionLayers() {
        final float t = mProgress;
        final float blur = CORE_BLUR_DP * mDensity * smootherstep(0.18f, 0.85f, t);
        final boolean soft = blur > 3f;
        show(mHalo, t > 0.03f, HALO_BLUR_DP * mDensity * smootherstep(0.05f, 0.85f, t));
        show(mCore, !soft, blur);
        show(mSoftCore, soft, blur);
        show(mGrain, t > 0.05f, 0f);
    }

    private static void show(SuctionView layer, boolean visible, float blur) {
        layer.setVisibility(visible ? VISIBLE : INVISIBLE);
        if (visible) layer.setBlur(blur * layer.mSize);
    }

    private static Bitmap noise() {
        if (sNoise == null) {
            final int size = 256;
            final int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    final int v = Math.round(ScreenOffShards.hash(x, y) * 255f);
                    pixels[y * size + x] = Color.rgb(v, v, v);
                }
            }
            sNoise = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        }
        return sNoise;
    }

    public static int styleFromPref(@Nullable String value) {
        if (value == null) {
            return STYLE_SUCTION;
        }
        switch (value) {
            case "burn":
                return STYLE_BURN;
            case "pulse":
                return STYLE_PULSE;
            case "shatter":
                return STYLE_SHATTER;
            case "neon":
                return STYLE_NEON;
            case "halftone":
                return STYLE_HALFTONE;
            case "flash":
                return STYLE_FLASH;
            case "thermal":
                return STYLE_THERMAL;
            case "peel":
                return STYLE_PEEL;
            case "ripple":
                return STYLE_RIPPLE;
            default:
                return STYLE_SUCTION;
        }
    }

    public static long durationFor(int style) {
        switch (style) {
            case STYLE_BURN:
                return BURN_DURATION_MS;
            case STYLE_PULSE:
                return PULSE_DURATION_MS;
            case STYLE_SHATTER:
                return SHATTER_DURATION_MS;
            case STYLE_FLASH:
                return FLASH_DURATION_MS;
            case STYLE_NEON:
            case STYLE_HALFTONE:
            case STYLE_THERMAL:
            case STYLE_PEEL:
            case STYLE_RIPPLE:
                return FX_DURATION_MS;
            default:
                return DURATION_MS;
        }
    }

    private static String shaderFor(int style) {
        switch (style) {
            case STYLE_BURN:
                return BURN_SHADER;
            case STYLE_PULSE:
                return PULSE_SHADER;
            case STYLE_NEON:
                return NEON_SHADER;
            case STYLE_HALFTONE:
                return HALFTONE_SHADER;
            case STYLE_FLASH:
                return FLASH_SHADER;
            case STYLE_THERMAL:
                return THERMAL_SHADER;
            case STYLE_PEEL:
                return PEEL_SHADER;
            default:
                return RIPPLE_SHADER;
        }
    }

    private static int resolveAccent(Context context) {
        try {
            return context.getColor(android.R.color.system_accent1_500) | 0xFF000000;
        } catch (RuntimeException e) {
            return DEFAULT_ACCENT;
        }
    }

    private static float velocity(float t) {
        final float h = 0.01f;
        final float a = Math.max(t - h, 0f);
        final float b = Math.min(t + h, 1f);
        return (COLLAPSE.getInterpolation(b) - COLLAPSE.getInterpolation(a)) / (b - a);
    }

    private static float peakVelocity() {
        float peak = 0.0001f;
        for (int i = 0; i <= 100; i++) {
            peak = Math.max(peak, velocity(i / 100f));
        }
        return peak;
    }

    private static float farthest(float x, float y, float w, float h) {
        return Math.max(Math.max((float) Math.hypot(x, y), (float) Math.hypot(w - x, y)),
                Math.max((float) Math.hypot(x, h - y), (float) Math.hypot(w - x, h - y)));
    }

    private static float smootherstep(float edge0, float edge1, float x) {
        final float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * t * (t * (t * 6f - 15f) + 10f);
    }

    private final class SuctionView extends View {

        private final int mLayer;
        /** Size of this layer compared with the whole view. */
        private final float mSize;
        private final RuntimeShader mShader = new RuntimeShader(SUCTION_SHADER);
        private final BitmapShader mBitmapShader = contentShader();
        private final Paint mPaint = new Paint();
        private final float mCorner;
        private float mBlur;

        SuctionView(Context context, int layer, float size) {
            super(context);
            mLayer = layer;
            mSize = size;
            mCorner = QuickStepContract.getWindowCornerRadius(context) * mScale;
            mPaint.setShader(mShader);
        }

        void setBlur(float blur) {
            if (Math.abs(blur - mBlur) > 0.05f) {
                mBlur = blur;
                setRenderEffect(blur < 0.5f ? null
                        : RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL));
            }
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            Matrix matrix = new Matrix();
            matrix.setScale((float) w / mContent.getWidth(), (float) h / mContent.getHeight());
            mBitmapShader.setLocalMatrix(matrix);
            mShader.setInputShader("uContent", mBitmapShader);
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            final int w = getWidth();
            final int h = getHeight();
            if (w <= 0 || h <= 0 || !canvas.isHardwareAccelerated()) return;
            final float density = mDensity * mSize;
            final float cx = tapX(w);
            final float cy = tapY(h);
            final float reach = Math.max(1f, Math.max(
                    Math.max((float) Math.hypot(cx, cy), (float) Math.hypot(w - cx, cy)),
                    Math.max((float) Math.hypot(cx, h - cy), (float) Math.hypot(w - cx, h - cy))));

            final float t = mProgress;
            final float collapse = COLLAPSE.getInterpolation(t);
            final float speed = velocity(t) / PEAK_VELOCITY;
            final float minDim = Math.min(w, h);
            final float halfDiagonal = (float) Math.hypot(w, h) * 0.5f + 2f;
            final float corner = Math.min(mCorner * mSize, minDim * 0.5f);
            final float edge = smootherstep(0.03f, 0.6f, t);

            mShader.setFloatUniform("uSize", w, h);
            mShader.setFloatUniform("uCenter", cx, cy);
            mShader.setFloatUniform("uReach", reach);
            mShader.setFloatUniform("uCollapse", collapse);
            mShader.setFloatUniform("uPinch", PINCH * smootherstep(0f, 0.6f, t));
            mShader.setFloatUniform("uTwist", TWIST * collapse * collapse);
            final boolean core = mLayer == LAYER_CORE;
            mShader.setFloatUniform("uStreak", core && t > 0f ? STREAK * minDim * speed : 0f);
            mShader.setFloatUniform("uFade",
                    (float) Math.sqrt(smootherstep(0f, 1f, 1f - collapse)));
            mShader.setFloatUniform("uDepth", DEPTH * collapse);
            mShader.setFloatUniform("uFeather", 0.001f
                    + FEATHER_DP * density * smootherstep(0f, 0.1f, collapse)
                    * (1f + 4f * collapse));
            mShader.setFloatUniform("uRound",
                    corner + (minDim * 0.5f - corner) * smootherstep(0.05f, 0.6f, t));
            mShader.setFloatUniform("uRadius", halfDiagonal
                    + (END_RADIUS * minDim - halfDiagonal) * smootherstep(0f, 0.6f, t));
            mShader.setFloatUniform("uBlend", 1f + EDGE_BLEND * minDim * smootherstep(0f, 0.5f, t));
            mShader.setFloatUniform("uSoft", EDGE_SOFTNESS * minDim * edge);
            mShader.setFloatUniform("uInset", core ? CORE_INSET * minDim * edge : 0f);
            mShader.setFloatUniform("uLayer", mLayer);
            mShader.setFloatUniform("uGrain", mLayer == LAYER_GRAIN ? edge : 0f);
            mShader.setFloatUniform("uGrainSize", Math.max(1f, Math.round(GRAIN_DP * density)));
            mShader.setFloatUniform("uGrainDensity", GRAIN_DENSITY);
            mShader.setFloatUniform("uTime", t * DURATION_MS / 1000f);
            mShader.setFloatUniform("uDrift", GRAIN_DRIFT * minDim * collapse);
            canvas.drawPaint(mPaint);
        }
    }
}
