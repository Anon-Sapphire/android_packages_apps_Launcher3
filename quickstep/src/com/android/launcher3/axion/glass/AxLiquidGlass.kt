/*
 * Copyright (C) 2026 AxionOS sapphire
 * SPDX-License-Identifier: Apache-2.0
 *
 * Liquid glass for Launcher3: dock, folders, search row and the category drawer.
 *
 * There is no live blur. Small pictures of the wallpaper are made once when it changes:
 *   - [AxGlassWallpaper.soft]   : a little soft, for the bent edge
 *   - [AxGlassWallpaper.frosted]: blurred with strong colours, for the pane
 *   - [AxGlassWallpaper.crisp]  : sharp, for the clear cards of the drawer
 * Each element is one shader pass over its own bounds. It is drawn again only when it changes.
 */
package com.android.launcher3.axion.glass

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The pane: a softly blurred picture of the wallpaper, an edge that bends it like a lens, a thin
 * light line over a fine dark one. [ready] = 0 leaves only tint and light, so nothing wrong shows
 * before the picture is there or with a live wallpaper.
 */
object AxLiquidGlassShader {

    const val SRC = """
uniform shader soft;         // wallpaper, a little soft: for the bent edge
uniform shader frosted;      // wallpaper, blurred, with strong colours: for the pane
uniform float  texScale;     // screen px -> texture px
uniform float  ready;        // 0: no picture yet or a live wallpaper, only tint and light

uniform float2 boxSize;      // element size px
uniform float2 boxPos;       // element top-left on the picture, screen px
uniform float  viewScale;    // element px -> screen px
uniform float  radius;       // corner radius px
uniform float  squircle;     // 2.0 = circle corners, ~2.6 = smooth
uniform float  petals;       // 0 = box, else how deep the waves of a flower are

uniform float  bevel;        // width of the curved edge px
uniform float  refraction;   // how far the edge pulls the picture inward px
uniform float  sharp;        // how much of the soft picture the pane shows
uniform float  edge;         // how much of the soft picture the edge shows
uniform float  saturation;
uniform float4 tintColor;    // rgb + strength
uniform float  lift;         // brightens the pane
uniform float  inner;        // thin dark line inside the edge
uniform float  rim;          // strength of the light line
uniform float  unit;         // px of the thin lines, about 0.4 dp
uniform float2 light;        // unit vector to the light, y down

uniform float  shadowSize;   // px
uniform float  shadowDrop;   // px down
uniform float  shadowAlpha;
uniform float4 press;        // finger: x, y local px, amount 0..1, radius px

// Distance to the outline, negative inside, and the outward normal.
float outline(float2 p, out float2 n) {
    float2 hs = boxSize * 0.5;
    if (petals > 0.0) {
        float l = max(length(p), 0.001);
        float a = 8.0 * atan(p.y, p.x);
        float r = min(hs.x, hs.y);
        float2 e = p / l;
        float2 g = e + float2(-e.y, e.x) * (8.0 * r * petals * sin(a) / l);
        float k = length(g);
        n = g / k;
        return (l - r * (1.0 - petals + petals * cos(a))) / k;
    }
    float r = min(radius, min(hs.x, hs.y));
    float2 q = abs(p) - (hs - r);
    float2 sgn = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (q.x <= 0.0 || q.y <= 0.0) {
        if (q.x > q.y) { n = float2(sgn.x, 0.0); return q.x - r; }
        n = float2(0.0, sgn.y);
        return q.y - r;
    }
    float2 t = q / r;
    float m = pow(pow(t.x, squircle) + pow(t.y, squircle), 1.0 / squircle);
    float2 g = pow(t, float2(squircle - 1.0)) * pow(m, 1.0 - squircle);
    float gl = max(length(g), 0.0001);
    n = sgn * g / gl;
    return (m - 1.0) * r / gl;
}

float3 softAt(float2 uv) {
    float3 c = float3(soft.eval(uv).rgb);
    return clamp(mix(float3(dot(c, float3(0.299, 0.587, 0.114))), c, saturation), 0.0, 1.0);
}

// Tint and light over the picture. The result is premultiplied.
float4 pane(float3 c, float dark, float glow) {
    c = mix(c, tintColor.rgb, tintColor.a);
    c = (c + (1.0 - c) * lift) * (1.0 - dark);
    c = mix(tintColor.rgb * tintColor.a, c, ready);
    float a = mix(tintColor.a, 1.0, ready);
    return float4(c * (1.0 - glow) + glow, a + glow - a * glow);
}

half4 main(float2 local) {
    float2 n;
    float d = outline(local - boxSize * 0.5, n);
    float inside = max(-d, 0.0);
    float2 uv = (boxPos + local * viewScale) * texScale;
    float touch = 0.0;
    if (press.z > 0.0) {
        float spot = 1.0 - smoothstep(press.w * 0.35, press.w, distance(local, press.xy));
        touch = press.z * (0.08 + 0.15 * spot);
    }

    // The flat middle: one texture read, two when the pane is clear.
    if (inside > bevel && inside > 22.0 * unit) {
        float3 c = float3(0.0);
        if (ready > 0.0) {
            c = float3(frosted.eval(uv).rgb);
            if (sharp > 0.0) c = mix(c, softAt(uv), sharp);
        }
        return half4(pane(c, 0.0, touch));
    }

    float cover = clamp(0.5 - d, 0.0, 1.0);
    float shade = 0.0;
    if (cover < 1.0) {
        float2 m;
        float f = clamp(1.0 - outline(local - float2(0.0, shadowDrop) - boxSize * 0.5, m)
                / shadowSize, 0.0, 1.0);
        float line = 1.0 - smoothstep(0.5 * unit, 3.0 * unit, d);
        shade = (shadowAlpha * f * f * f + 0.16 * line) * (1.0 - cover);
        if (cover <= 0.0) return half4(0.0, 0.0, 0.0, half(shade));
    }

    // The edge is curved like a lens and pulls the picture inward.
    float x = 1.0 - clamp(inside / bevel, 0.0, 1.0);
    float slope = 1.0 - sqrt(max(1.0 - x * x, 0.0));
    float3 c = float3(0.0);
    if (ready > 0.0) {
        float2 bent = uv - n * (slope * refraction * viewScale * texScale);
        float3 s = softAt(bent);
        c = mix(float3(frosted.eval(bent).rgb), s, sharp);
        c = mix(c, s, edge * smoothstep(0.25, 0.9, x));
    }

    // A thin light line, strongest towards the light and on the far side, over a fine dark one.
    float face = dot(n, light);
    float nearSide = pow(max(face, 0.0), 2.2);
    float farSide = pow(max(-face, 0.0), 2.2);
    float line = (1.0 - smoothstep(1.6 * unit, 4.0 * unit, inside))
            * smoothstep(-0.2 * unit, 1.2 * unit, inside);
    float halo = 1.0 - smoothstep(0.0, 22.0 * unit, inside);
    halo *= halo * halo;
    float glow = clamp(rim * (line * (0.12 + 1.1 * nearSide + 0.8 * farSide)
            + halo * (0.3 * nearSide + 0.2 * farSide)) + touch, 0.0, 1.0);
    float dark = 1.0 - smoothstep(2.0 * unit, 15.0 * unit, inside);
    float4 o = pane(c, inner * dark * dark, glow);
    return half4(half3(o.rgb * cover), half(o.a * cover + shade));
}
"""
}

/**
 * Clear glass. The body is see-through, the real wallpaper shows. The curved edge bends the picture
 * of the wallpaper like a drop of water. [bend] fades it in when that picture is ready. Before that,
 * and with a live wallpaper, there are only tint, edge light, rim and shadow. One texture read per
 * pixel, three where the colours are split.
 */
object AxClearGlassShader {

    const val SRC = """
uniform shader crisp;        // wallpaper, sharp
uniform float  texScale;     // screen px -> texture px
uniform float2 boxPos;       // element top-left on screen px
uniform float  viewScale;    // element px -> screen px
uniform float  refraction;   // how far the edge pulls the picture inward px
uniform float  bend;         // 0: see-through edge, 1: bent picture on the edge
uniform float  edgeTint;     // part of the tint that is left at the edge
uniform float  dispersion;   // 0..1 colour split where the picture is bent most
uniform float  saturation;   // how strong the colours are at the edge, 1 = as they are
uniform float4 press;        // finger: x, y local px, amount 0..1, radius px
uniform float2 pressGlowAmt; // light on the whole element, extra light below the finger

uniform float2 boxSize;      // element size px
uniform float  radius;       // corner radius px
uniform float  squircle;     // 2.0 = circle corners, ~2.7 = smooth
uniform float  bevel;        // width of the curved edge px
uniform float4 tintColor;    // rgba overlay
uniform float4 rimColor;     // rgb + strength
uniform float  rimWidth;     // px
uniform float  rimBack;      // rim on the side away from the light
uniform float  rimAmbient;   // rim light that does not depend on direction
uniform float  rimFalloff;   // how tightly the rim follows the light direction
uniform float  edgeLight;    // soft light on the curved edge
uniform float2 light;        // unit vector to the light, y down
uniform float  shadowSize;   // px
uniform float  shadowDrop;   // px down
uniform float  shadowAlpha;

float glassDist(float2 p, out float2 nrm) {
    float2 hs = boxSize * 0.5;
    float r = min(radius, min(hs.x, hs.y));
    float2 q = abs(p) - (hs - r);
    float2 sgn = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    if (q.x <= 0.0 || q.y <= 0.0) {
        if (q.x > q.y) { nrm = float2(sgn.x, 0.0); return q.x - r; }
        nrm = float2(0.0, sgn.y); return q.y - r;
    }
    float2 t = q / r;
    float k = squircle;
    float m = pow(pow(t.x, k) + pow(t.y, k), 1.0 / k);
    float2 grad = pow(t, float2(k - 1.0)) * pow(m, 1.0 - k);
    float gl = max(length(grad), 1e-4);
    nrm = sgn * grad / gl;
    return (m - 1.0) * r / gl;
}

half4 main(float2 local) {
    float2 nrm;
    float d = glassDist(local - boxSize * 0.5, nrm);
    float inside = -d;
    float2 scr = boxPos + local * viewScale;
    float touch = 0.0;
    if (press.z > 0.0) {
        float spot = 1.0 - smoothstep(press.w * 0.35, press.w, distance(local, press.xy));
        touch = press.z * (pressGlowAmt.x + pressGlowAmt.y * spot);
    }
    if (inside > bevel && inside > rimWidth) {
        float3 m = tintColor.rgb * tintColor.a;
        float ma = tintColor.a;
        return half4(half3(m * (1.0 - touch) + touch), half(ma + touch - ma * touch));
    }
    float cover = clamp(0.5 - d, 0.0, 1.0);
    float sh = 0.0;
    if (cover < 1.0) {
        float2 nn;
        float ds = glassDist(local - float2(0.0, shadowDrop) - boxSize * 0.5, nn);
        float f = clamp(1.0 - ds / shadowSize, 0.0, 1.0);
        sh = shadowAlpha * f * f * (1.0 - cover);
        if (cover <= 0.0) return half4(0.0, 0.0, 0.0, half(sh));
    }
    inside = max(inside, 0.0);
    float x = 1.0 - clamp(inside / bevel, 0.0, 1.0);       // 0 inner, 1 at edge
    float slope = 1.0 - sqrt(max(1.0 - x * x, 0.0));
    float face = dot(nrm, light);
    float lit = pow(max(face, 0.0), rimFalloff) + rimBack * pow(max(-face, 0.0), rimFalloff);
    float ring = 1.0 - clamp(inside / rimWidth, 0.0, 1.0);
    float glow = clamp(rimColor.a * ring * ring * (rimAmbient + lit)
            + edgeLight * slope * (0.35 + 0.65 * lit) + touch, 0.0, 1.0);

    // What lies below the light: the tint alone, or the tinted picture where it is bent.
    float t = tintColor.a * mix(1.0, edgeTint, smoothstep(0.0, 1.0, x));
    float3 c = tintColor.rgb * t;
    float a = t;
    float show = bend * smoothstep(0.0, 0.25, x);
    if (show > 0.0) {
        float2 uv = (scr - nrm * (slope * refraction * viewScale)) * texScale;
        float3 p = float3(crisp.eval(uv).rgb);
        if (dispersion > 0.0 && slope > 0.15) {
            float2 off = nrm * ((slope - 0.15) / 0.85 * refraction * viewScale * texScale
                    * dispersion);
            p.r = float(crisp.eval(uv + off).r);
            p.b = float(crisp.eval(uv - off).b);
        }
        float lum = dot(p, float3(0.299, 0.587, 0.114));
        p = clamp(mix(float3(lum), p, mix(1.0, saturation, smoothstep(0.0, 1.0, x))), 0.0, 1.0);
        c += p * ((1.0 - t) * show);
        a = mix(t, 1.0, show);
    }
    c = c * (1.0 - glow) + rimColor.rgb * glow;
    a = a + glow - a * glow;
    return half4(half3(clamp(c, 0.0, 1.0) * cover), half(a * cover + sh));
}
"""
}

/** Shape of a glass element, and for the clear cards also their look. Values are in dp. */
data class AxGlassStyle(
    val radiusDp: Float = 28f,
    val squircle: Float = 2.6f,
    val bevelDp: Float = 14f,
    val refractionDp: Float = 20f,
    /** Clear cards: see-through body, only the edge shows the picture. */
    val clearBody: Boolean = false,
    /** The open folder: darker behind the names of the apps. */
    val deep: Boolean = false,
    val dispersion: Float = 0.08f,
    val saturation: Float = 1.6f,
    /** Part of the tint that is left at the edge, so that the bend is seen. */
    val edgeTint: Float = 0.55f,
    val edgeLight: Float = 0.12f,
    val rimAmbient: Float = 0.45f,
    val rimFalloff: Float = 2.0f,
    val tint: Int = 0x38000000,
    val rim: Int = 0x99FFFFFF.toInt(),
    val rimWidthDp: Float = 1.6f,
    val rimBack: Float = 0.8f,
    val shadowDp: Float = 16f,
    val shadowDropDp: Float = 4f,
    val shadowAlpha: Float = 0.2f,
) {
    companion object {
        val FOLDER = AxGlassStyle()
        // Capsule: the shader limits the radius to half the height.
        val DOCK = AxGlassStyle(radiusDp = 999f, squircle = 2f)
        /** Search and music row above the dock. */
        val ROW = AxGlassStyle(radiusDp = 999f, squircle = 2f, bevelDp = 9f, refractionDp = 12f)
        val PANEL = AxGlassStyle(
            radiusDp = 32f, bevelDp = 18f, refractionDp = 28f, deep = true, shadowDp = 24f,
        )
        // Category cards and the search bar of the app drawer, straight over the wallpaper.
        val CARD = AxGlassStyle(
            radiusDp = 32f, squircle = 2.7f, bevelDp = 30f, refractionDp = 60f, clearBody = true,
            shadowDp = 14f, shadowAlpha = 0f,
        )
        val DRAWER_SEARCH = CARD.copy(
            radiusDp = 999f, squircle = 2f, bevelDp = 18f, refractionDp = 36f,
        )
    }
}

/** How the pane looks: from clear to tinted, for the light and the dark theme. */
class AxGlassLook private constructor(
    val sharp: Float,
    val edge: Float,
    val saturation: Float,
    val lift: Float,
    val inner: Float,
    val rim: Float,
    /** Red, green, blue, strength. */
    val tint: FloatArray,
) {
    companion object {
        private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

        /** [amount] 0 is clear, 0.5 normal, 1 tinted. */
        fun of(amount: Float, dark: Boolean): AxGlassLook {
            val v = amount.coerceIn(0f, 1f)
            val a = (v * 2f).coerceAtMost(1f)
            val b = (v * 2f - 1f).coerceAtLeast(0f)
            val soft = 1f - mix(0.12f, 0.86f, a.pow(0.7f))
            // The blurred picture has a part of the soft one in it already.
            val sharp = ((soft - AxGlassWallpaper.KEEP_SOFT) / (1f - AxGlassWallpaper.KEEP_SOFT))
            val white = mix(mix(0.05f, 0.2f, a), 0.8f, b)
            return AxGlassLook(
                sharp = if (sharp < 0.03f) 0f else sharp,
                edge = mix(0.75f, 0.5f, a) * (1f - b * 0.7f),
                saturation = mix(1.05f, 1.32f, a),
                lift = if (dark) 0f else mix(0.02f, 0.05f, a),
                inner = mix(0.24f, 0.2f, a) * (1f - b * 0.4f),
                rim = if (dark) 0.8f else 1.15f,
                tint = if (dark) floatArrayOf(0.07f, 0.06f, 0.09f, white + 0.24f * (1f - b))
                    else floatArrayOf(1f, 1f, 1f, white),
            )
        }

        /** The same pane below white text, tinted with a deep colour of the wallpaper. */
        fun deep(look: AxGlassLook, amount: Float, dark: Boolean, color: Int) = AxGlassLook(
            look.sharp, look.edge, look.saturation, 0f, look.inner, look.rim,
            floatArrayOf(
                Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f,
                mix(if (dark) 0.44f else 0.28f, if (dark) 0.64f else 0.52f, amount.coerceIn(0f, 1f)),
            ),
        )
    }
}

/**
 * Keeps the small pictures of the wallpaper. They are made on the processor, so they do not depend
 * on a screen that is on or on a surface that is ready. The old set stays until the new one is done.
 */
class AxGlassWallpaper(private val context: Context) {
    @Volatile var crisp: Bitmap? = null; private set
    @Volatile var soft: Bitmap? = null; private set
    @Volatile var frosted: Bitmap? = null; private set
    /** A deep colour of the wallpaper, for the pane below white text. */
    @Volatile var deepColor = 0xFF120F17.toInt(); private set
    /** A live wallpaper moves on its own, so the glass can not show a picture of it. */
    @Volatile var isLive = false; private set
    /** How much wider than the screen the pictures are, in screen px: wallpaper that scrolls. */
    @Volatile var extra = 0f; private set
    @Volatile private var builtFor: String? = null

    /** What the pictures depend on. Read off the main thread. */
    private fun state(screenW: Int, screenH: Int): String =
        "${WallpaperManager.getInstance(context).getWallpaperId(WallpaperManager.FLAG_SYSTEM)}" +
            ":${screenW}x$screenH"

    /** Whether the wallpaper or the screen is another one than the pictures were made for. */
    fun isStale(screenW: Int, screenH: Int): Boolean = builtFor != state(screenW, screenH)

    /** Returns whether the pictures match the wallpaper now. */
    fun refresh(screenW: Int, screenH: Int): Boolean {
        val wm = WallpaperManager.getInstance(context)
        val before = state(screenW, screenH)
        if (wm.wallpaperInfo != null) {
            isLive = true
            builtFor = before
            return true
        }
        // This process may still hold the picture of the wallpaper before.
        wm.forgetLoadedWallpaper()
        try {
            val src: Drawable = wm.drawable ?: return false
            build(wm, src.toBitmap(), screenW, screenH)
        } finally {
            // It is as large as the screen or larger and no longer needed.
            wm.forgetLoadedWallpaper()
        }
        isLive = false
        // Changed meanwhile: then this may be the old picture.
        if (state(screenW, screenH) != before) return false
        builtFor = before
        return true
    }

    private fun build(wm: WallpaperManager, full: Bitmap, screenW: Int, screenH: Int) {
        val crop = displayCrop(wm, full.width, full.height, screenW, screenH)
            ?: aspectCrop(full.width, full.height, screenW, screenH)
        // The part that fits the screen, and how far it can move to the side.
        val window = crop.height().toFloat() * screenW / screenH
        val slide = max(0f, crop.width() - window)
        val zoom = wallpaperZoom()
        val visibleW = window / zoom
        val visibleH = crop.height() / zoom
        val left = crop.left + (window - visibleW) / 2f
        val top = crop.top + (crop.height() - visibleH) / 2f
        val area = android.graphics.Rect(
            left.roundToInt(), top.roundToInt(),
            (left + visibleW + slide).roundToInt(), (top + visibleH).roundToInt(),
        )
        val wide = slide * screenW / visibleW

        val w = ((screenW + wide) * CRISP_SCALE).roundToInt()
        val h = (screenH * CRISP_SCALE).roundToInt()
        val sharp = scaled(full, area, w, h)
        val half = scaled(sharp, null, w / 2, h / 2)
        val small = scaled(half, null, w / 4, h / 4)
        val near = boxBlur(half, 1, 1, 1f)
        val deep = boxBlur(small, 4, 3, SATURATION)
        val frost = scaled(deep, null, w / 2, h / 2)
        // A part of the soft picture stays, so the glass reads as a pane over the wallpaper.
        Canvas(frost).drawBitmap(near, 0f, 0f, Paint().apply {
            alpha = (KEEP_SOFT * 255).roundToInt()
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(SATURATION) })
        })
        deepColor = deepColorOf(small)
        // Swap without recycling: the RenderThread may still be sampling the old set.
        extra = wide
        frosted = frost
        soft = near
        crisp = sharp
    }

    /**
     * Area of the stored wallpaper the system shows on this screen (Android 15+ crops). Can be
     * wider than the screen when the wallpaper moves with the pages. Null when unknown: then the whole image is used.
     */
    private fun displayCrop(wm: WallpaperManager, bw: Int, bh: Int, sw: Int, sh: Int): android.graphics.Rect? {
        val r = runCatching {
            val m = WallpaperManager::class.java.getMethod(
                "getBitmapCrops", List::class.java, Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
            @Suppress("UNCHECKED_CAST")
            (m.invoke(wm, listOf(android.graphics.Point(sw, sh)), WallpaperManager.FLAG_SYSTEM, false)
                as List<android.graphics.Rect>).firstOrNull()
        }.getOrNull() ?: return null
        val out = android.graphics.Rect(r)
        if (!out.intersect(0, 0, bw, bh) || out.isEmpty) return null
        // Too narrow for the screen: cut the height. What is too wide scrolls with the pages.
        val nh = (out.width().toFloat() * sh / sw).roundToInt()
        if (nh < out.height()) {
            val t = out.centerY() - nh / 2
            out.set(out.left, t, out.right, t + nh)
        }
        return out
    }

    /**
     * The home screen shows the wallpaper zoomed in by config_wallpaperMaxScale (1.3 on Axion)
     * around its centre. Match it so the glass shows what is really behind it.
     */
    private fun wallpaperZoom(): Float = runCatching {
        val res = android.content.res.Resources.getSystem()
        val id = res.getIdentifier("config_wallpaperMaxScale", "dimen", "android")
        if (id == 0) 1f else res.getFloat(id)
    }.getOrDefault(1f).coerceIn(1f, 2f)

    /** Centre part of the image with the screen aspect (what a centre-crop would show). */
    private fun aspectCrop(bw: Int, bh: Int, sw: Int, sh: Int): android.graphics.Rect {
        val want = sw.toFloat() / sh
        return if (bw.toFloat() / bh > want) {
            val nw = (bh * want).roundToInt()
            val l = (bw - nw) / 2
            android.graphics.Rect(l, 0, l + nw, bh)
        } else {
            val nh = (bw / want).roundToInt()
            val t = (bh - nh) / 2
            android.graphics.Rect(0, t, bw, t + nh)
        }
    }

    private fun scaled(b: Bitmap, area: android.graphics.Rect?, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            b, area, android.graphics.Rect(0, 0, out.width, out.height),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    /** [passes] box blurs of [r] px look like a gauss blur. Only for small pictures. */
    private fun boxBlur(src: Bitmap, r: Int, passes: Int, saturation: Float): Bitmap {
        val w = src.width
        val h = src.height
        val p = IntArray(w * h)
        src.getPixels(p, 0, w, 0, 0, w, h)
        val channels = Array(3) { c -> FloatArray(w * h) { ((p[it] shr (16 - 8 * c)) and 0xFF).toFloat() } }
        for (i in p.indices) {
            val l = channels[0][i] * 0.299f + channels[1][i] * 0.587f + channels[2][i] * 0.114f
            for (c in channels) c[i] = l + (c[i] - l) * saturation
        }
        val line = FloatArray(max(w, h))
        for (c in channels) repeat(passes) {
            for (y in 0 until h) blurLine(c, y * w, 1, w, r, line)
            for (x in 0 until w) blurLine(c, x, w, h, r, line)
        }
        for (i in p.indices) {
            p[i] = (0xFF shl 24) or (channel(channels[0][i]) shl 16) or
                (channel(channels[1][i]) shl 8) or channel(channels[2][i])
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(p, 0, w, 0, 0, w, h)
        }
    }

    private fun channel(v: Float) = v.roundToInt().coerceIn(0, 255)

    private fun blurLine(a: FloatArray, start: Int, step: Int, n: Int, r: Int, line: FloatArray) {
        for (i in 0 until n) line[i] = a[start + i * step]
        var sum = line[0] * r
        for (i in 0..r) sum += line[minOf(i, n - 1)]
        val div = 2 * r + 1
        for (i in 0 until n) {
            a[start + i * step] = sum / div
            sum += line[minOf(i + r + 1, n - 1)] - line[max(i - r, 0)]
        }
    }

    private fun deepColorOf(b: Bitmap): Int {
        val p = Bitmap.createScaledBitmap(b, 1, 1, true).getPixel(0, 0)
        val hsv = FloatArray(3)
        Color.colorToHSV(p, hsv)
        hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.6f)
        hsv[2] = 0.2f
        return Color.HSVToColor(hsv)
    }

    companion object {
        const val CRISP_SCALE = 0.5f
        /** Scale of [soft] and [frosted]. */
        const val SOFT_SCALE = 0.25f
        const val KEEP_SOFT = 0.12f
        private const val SATURATION = 1.3f
    }
}

/** Draws one glass element. Set bounds, call [setScreenPosition] when it moves. */
class AxLiquidGlassDrawable(
    private val wallpaper: AxGlassWallpaper,
    val style: AxGlassStyle,
    private val density: Float,
) : Drawable() {

    private val clear = style.clearBody
    private val shader =
        RuntimeShader(if (clear) AxClearGlassShader.SRC else AxLiquidGlassShader.SRC)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@AxLiquidGlassDrawable.shader }
    private val plain by lazy { Paint(Paint.ANTI_ALIAS_FLAG) }
    private var screenX = 0f
    private var screenY = 0f
    private var screenScale = 1f
    private var pictureX = 0f
    private var pressX = 0f
    private var pressY = 0f
    private var pressAmount = 0f
    private var boundCrisp: Bitmap? = null
    private var boundSoft: Bitmap? = null

    /** 0..1: how much of the picture shows. Without it there are only tint and light. */
    var bend = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    /** Clear or tinted, light or dark. Not used by the clear cards. */
    var look: AxGlassLook? = null
        set(value) {
            if (field !== value) {
                field = value
                invalidateSelf()
            }
        }

    /** Corner radius in px; negative uses the style radius. */
    var radiusPx = -1f

    /** Corner curve; 0 uses the style. */
    var squircle = 0f

    /** Above 0 draws a flower instead of a box. */
    var petals = 0f

    /** How much larger the glass is on each side than the view it is the background of, px. */
    private val more = android.graphics.Rect()

    fun setMore(room: android.graphics.Rect, width: Int, height: Int) {
        if (more == room) return
        more.set(room)
        setBounds(0, 0, width, height)
        invalidateSelf()
    }

    override fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {
        super.setBounds(
            left - more.left, top - more.top, right + more.right, bottom + more.bottom,
        )
    }

    /** Extra room drawn outside the bounds for the shadow. */
    private val shadowOutset: Float get() = (style.shadowDp + style.shadowDropDp) * density

    /** [shift]: how far a scrolling wallpaper is moved below the screen. Returns whether it moved. */
    fun setScreenPosition(x: Float, y: Float, scale: Float = 1f, shift: Float = 0f): Boolean {
        if (x != screenX || y != screenY || scale != screenScale || shift != pictureX) {
            screenX = x; screenY = y; screenScale = scale; pictureX = shift; invalidateSelf()
            return true
        }
        return false
    }

    fun setPress(x: Float, y: Float, amount: Float) {
        pressX = x; pressY = y; pressAmount = amount; invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (AxGlass.isBroken || bounds.isEmpty) return
        if (!canvas.isHardwareAccelerated) {
            // A picture that is made in memory, like a preview. Shaders do not work there.
            drawPlain(canvas)
            return
        }
        try {
            if (clear) setClear() else setPane()
            drawShader(canvas)
        } catch (t: Throwable) {
            AxGlass.markBroken(t)
        }
    }

    private fun drawPlain(canvas: Canvas) {
        val t = look?.tint
        plain.color = if (t == null) style.tint
            else Color.argb(maxOf(t[3], 0.35f), t[0], t[1], t[2])
        plain.alpha = plain.alpha * paint.alpha / 255
        val r = (if (radiusPx >= 0f) radiusPx else style.radiusDp * density)
            .coerceAtMost(minOf(bounds.width(), bounds.height()) / 2f)
        canvas.drawRoundRect(android.graphics.RectF(bounds), r, r, plain)
    }

    private fun setShape(fitShare: Float) {
        val b = bounds
        val d = density
        // Small glass keeps a flat middle.
        val fit = (minOf(b.width(), b.height()) * fitShare / (style.bevelDp * d)).coerceAtMost(1f)
        shader.setFloatUniform("boxSize", b.width().toFloat(), b.height().toFloat())
        shader.setFloatUniform("boxPos", screenX + pictureX, screenY)
        shader.setFloatUniform("viewScale", screenScale)
        shader.setFloatUniform("radius", if (radiusPx >= 0f) radiusPx else style.radiusDp * d)
        shader.setFloatUniform("squircle", if (squircle > 0f) squircle else style.squircle)
        shader.setFloatUniform("bevel", style.bevelDp * d * fit)
        shader.setFloatUniform("refraction", style.refractionDp * d * fit)
        shader.setFloatUniform("press", pressX, pressY, pressAmount, 90f * d)
        shader.setFloatUniform("light", -0.59f, -0.81f)
        shader.setFloatUniform("shadowSize", style.shadowDp * d)
        shader.setFloatUniform("shadowDrop", style.shadowDropDp * d)
        shader.setFloatUniform("shadowAlpha", style.shadowAlpha)
    }

    private fun setPane() {
        val soft = wallpaper.soft
        val frosted = wallpaper.frosted
        if (boundSoft == null || soft != null && soft !== boundSoft) {
            // A shader input can not be left empty.
            val source = soft ?: empty()
            shader.setInputShader("soft", linear(source))
            shader.setInputShader("frosted", linear(frosted ?: source))
            boundSoft = source
        }
        setShape(0.45f)
        val l = look ?: AxGlassLook.of(0.5f, false)
        shader.setFloatUniform("texScale", AxGlassWallpaper.SOFT_SCALE)
        shader.setFloatUniform("ready", if (soft == null || wallpaper.isLive) 0f else bend)
        shader.setFloatUniform("petals", petals)
        shader.setFloatUniform("sharp", l.sharp)
        shader.setFloatUniform("edge", l.edge)
        shader.setFloatUniform("saturation", l.saturation)
        shader.setFloatUniform("tintColor", l.tint)
        shader.setFloatUniform("lift", l.lift)
        shader.setFloatUniform("inner", l.inner)
        shader.setFloatUniform("rim", l.rim)
        shader.setFloatUniform("unit", density / 2.54f)
    }

    private fun setClear() {
        val picture = wallpaper.crisp
        if (boundCrisp == null || picture != null && picture !== boundCrisp) {
            val source = picture ?: empty()
            shader.setInputShader("crisp", linear(source))
            boundCrisp = source
        }
        setShape(0.4f)
        shader.setFloatUniform("texScale", AxGlassWallpaper.CRISP_SCALE)
        shader.setFloatUniform("edgeLight", style.edgeLight)
        shader.setFloatUniform("edgeTint", style.edgeTint)
        shader.setFloatUniform("dispersion", style.dispersion)
        shader.setFloatUniform("bend", if (picture == null || wallpaper.isLive) 0f else bend)
        shader.setFloatUniform("saturation", style.saturation)
        shader.setFloatUniform("pressGlowAmt", 0.08f, 0.15f)
        shader.setFloatUniform("tintColor", argb(style.tint))
        shader.setFloatUniform("rimColor", argb(style.rim))
        shader.setFloatUniform("rimWidth", style.rimWidthDp * density)
        shader.setFloatUniform("rimBack", style.rimBack)
        shader.setFloatUniform("rimAmbient", style.rimAmbient)
        shader.setFloatUniform("rimFalloff", style.rimFalloff)
    }

    private fun drawShader(canvas: Canvas) {
        val b = bounds
        val o = shadowOutset
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.drawRect(-o, -o, b.width() + o, b.height() + o, paint)
        canvas.restore()
    }

    private fun empty() = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    private fun linear(b: Bitmap) =
        BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        }

    private fun argb(c: Int) = floatArrayOf(
        ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f,
        (c and 0xFF) / 255f, ((c ushr 24) and 0xFF) / 255f,
    )

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
