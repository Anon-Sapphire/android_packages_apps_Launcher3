/*
 * Copyright (C) 2026 AxionOS sapphire
 * SPDX-License-Identifier: Apache-2.0
 *
 * Liquid glass surfaces for Launcher3 (folders, search pill, dock).
 *
 * Design: no live blur. The wallpaper is sampled from two cached bitmaps that are
 * rebuilt only when the wallpaper changes:
 *   - [crisp]  : downscaled wallpaper, used where the glass edge bends the background
 *   - [frosted]: same wallpaper, softly blurred and saturated, used for the glass body
 * Each glass element is then a single AGSL pass: squircle shape, lens refraction near
 * the edge, slight colour dispersion, a two-sided specular rim, a drop shadow and a
 * touch highlight. Cost per frame is one shader over the element's bounds.
 */
package com.android.launcher3.axion.glass

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import kotlin.math.max
import kotlin.math.roundToInt

object AxLiquidGlassShader {

    const val SRC = """
uniform shader crisp;        // wallpaper, sharp
uniform shader frosted;      // wallpaper, blurred + saturated
uniform float  texScale;     // screen px -> texture px

uniform float2 boxSize;      // element size px
uniform float2 boxPos;       // element top-left on screen px
uniform float  viewScale;    // element px -> screen px (view zoom, e.g. unlock)
uniform float  radius;       // corner radius px
uniform float  squircle;     // 2.0 = circle corners, ~2.7 = smooth (iOS-like)

uniform float  bevel;        // width of the curved edge px
uniform float  refraction;   // how far the edge pulls the background inward px
uniform float  dispersion;   // 0..1 colour split at the edge
uniform float  edgeSharp;    // 0..1 how much crisp image shows on the edge
uniform float  saturation;   // edge saturation
uniform float  clearBody;    // 1: see-through body, only the edge bends the wallpaper

uniform float4 tintColor;    // rgba overlay
uniform float4 rimColor;     // rgb + strength
uniform float  rimWidth;     // px
uniform float  rimBack;      // strength of the rim on the side away from the light
uniform float  rimAmbient;   // rim light that does not depend on direction
uniform float  rimFalloff;   // how tightly the rim follows the light direction
uniform float  bevelGlow;    // extra light on the curved edge facing the light
uniform float2 pressGlowAmt; // (whole element, spot)
uniform float2 light;        // unit vector to the light, y down

uniform float  shadowSize;   // px
uniform float  shadowDrop;   // px down
uniform float  shadowAlpha;

uniform float4 press;        // x, y local px, amount 0..1, radius px

// p-norm rounded box: distance (neg inside) + outward normal.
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

float3 pressGlow(float2 local) {
    if (press.z <= 0.0) return float3(0.0);
    float d = distance(local, press.xy);
    float spot = 1.0 - smoothstep(press.w * 0.35, press.w, d);
    return float3(press.z * (pressGlowAmt.x + pressGlowAmt.y * spot));
}

half4 main(float2 local) {
    float2 nrm;
    float d = glassDist(local - boxSize * 0.5, nrm);
    float inside = -d;
    float2 scr = boxPos + local * viewScale;

    // Inner flat area: one blurred lookup.
    if (inside > bevel && inside > rimWidth) {
        if (clearBody > 0.5) {
            // The real wallpaper behind the view shows through, so no texture lookup here.
            float3 g = pressGlow(local);
            return half4(half3(clamp(tintColor.rgb * tintColor.a + g, 0.0, 1.0)),
                    half(clamp(max(tintColor.a, g.r), 0.0, 1.0)));
        }
        float3 c = mix(frosted.eval(scr * texScale).rgb, tintColor.rgb, tintColor.a);
        c += pressGlow(local);
        return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
    }

    // Anti-aliased coverage + floating shadow outside.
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

    // Lens: a quarter-circle height profile; slope grows towards the rim.
    float x = 1.0 - clamp(inside / bevel, 0.0, 1.0);       // 0 inner, 1 at edge
    float slope = 1.0 - sqrt(max(1.0 - x * x, 0.0));
    float2 bent = scr - nrm * (slope * refraction * viewScale);
    float2 uv = bent * texScale;

    float3 c = clearBody > 0.5 ? crisp.eval(uv).rgb : frosted.eval(uv).rgb;
    if (slope > 0.0) {
        float2 off = nrm * (slope * refraction * dispersion * texScale);
        float3 e = float3(crisp.eval(uv - off).r, crisp.eval(uv).g, crisp.eval(uv + off).b);
        float lum = dot(e, float3(0.299, 0.587, 0.114));
        e = clamp(mix(float3(lum), e, saturation), 0.0, 1.0);
        c = mix(c, e, edgeSharp * smoothstep(0.0, 1.0, x));
    }
    c = mix(c, tintColor.rgb, tintColor.a);

    // Two-sided specular rim (light side strong, far side weaker).
    float face = dot(nrm, light);
    float lit = pow(max(face, 0.0), rimFalloff) + rimBack * pow(max(-face, 0.0), rimFalloff);
    float ring = 1.0 - clamp(inside / rimWidth, 0.0, 1.0);
    float rim = ring * ring * (rimAmbient + lit) + bevelGlow * slope * lit;
    c += rimColor.rgb * rimColor.a * rim;
    c += pressGlow(local);
    c = clamp(c, 0.0, 1.0);
    return half4(half3(c * cover), half(cover + sh));
}
"""
}

/**
 * Clear glass: tint, edge light, rim and shadow only. It samples nothing, the real wallpaper
 * shows through, so it can not drift from the wallpaper while that zooms or fades
 * (unlock, recents, app drawer, app close).
 */
object AxClearGlassShader {

    const val SRC = """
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
    if (inside > bevel && inside > rimWidth) {
        return half4(half3(tintColor.rgb * tintColor.a), half(tintColor.a));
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
            + edgeLight * slope * (0.35 + 0.65 * lit), 0.0, 1.0);
    float a = tintColor.a;
    float3 c = tintColor.rgb * a * (1.0 - glow) + rimColor.rgb * glow;
    return half4(half3(c * cover), half((a + glow - a * glow) * cover + sh));
}
"""
}

/** Glass look presets. Values are in dp and converted with the display density. */
data class AxGlassStyle(
    val radiusDp: Float = 28f,
    val squircle: Float = 2.7f,
    val bevelDp: Float = 14f,
    val refractionDp: Float = 10f,
    val dispersion: Float = 0.08f,
    val edgeSharp: Float = 0.5f,
    val saturation: Float = 1.6f,
    val clearBody: Boolean = false,
    val bevelGlow: Float = 0.1f,
    val edgeLight: Float = 0.3f,
    val rimAmbient: Float = 0.12f,
    val rimFalloff: Float = 2.0f,
    val tint: Int = 0x1FFFFFFF,
    val rim: Int = 0xB3FFFFFF.toInt(),
    val rimWidthDp: Float = 2.5f,
    val rimBack: Float = 0.55f,
    val shadowDp: Float = 14f,
    val shadowDropDp: Float = 4f,
    val shadowAlpha: Float = 0.22f,
) {
    companion object {
        /** Clear glass: see-through, dark tint, lit edge, thin even rim. */
        private val CLEAR = AxGlassStyle(
            clearBody = true, bevelDp = 24f, refractionDp = 46f, dispersion = 0.14f,
            edgeSharp = 1f, saturation = 1.15f, tint = 0x40000000,
            rim = 0x99FFFFFF.toInt(), rimWidthDp = 1.6f, rimAmbient = 0.45f, rimBack = 0.8f,
            bevelGlow = 0.06f, shadowAlpha = 0.12f,
        )
        val FOLDER = CLEAR.copy(bevelDp = 15f, refractionDp = 26f)
        val SEARCH = AxGlassStyle(radiusDp = 999f, bevelDp = 10f, refractionDp = 7f)
        // Capsule: the shader limits the radius to half the height.
        val DOCK = CLEAR.copy(radiusDp = 999f, squircle = 2f)
        // Open folder: the same clear glass, over the frosted sheet that hides the home screen.
        val PANEL = CLEAR.copy(radiusDp = 32f, bevelDp = 18f)
    }
}

/**
 * Keeps the two wallpaper textures. Call [refresh] on wallpaper change
 * (WallpaperManager.OnColorsChangedListener / ACTION_WALLPAPER_CHANGED).
 */
class AxGlassWallpaper(private val context: Context) {
    @Volatile var crisp: Bitmap? = null; private set
    @Volatile var frosted: Bitmap? = null; private set
    @Volatile var scale = 0.5f; private set

    fun refresh(screenW: Int, screenH: Int, downscale: Float = 0.5f) {
        val wm = WallpaperManager.getInstance(context)
        val src: Drawable = runCatching { wm.drawable }.getOrNull() ?: return
        scale = downscale
        val w = max(1, (screenW * downscale).roundToInt())
        val h = max(1, (screenH * downscale).roundToInt())
        val full = src.toBitmap()
        val shown = zoomCrop(
            displayCrop(wm, full.width, full.height, screenW, screenH)
                ?: aspectCrop(full.width, full.height, screenW, screenH),
            wallpaperZoom(),
        )
        val sharp = centerCrop(
            Bitmap.createBitmap(full, shown.left, shown.top, shown.width(), shown.height()),
            w, h,
        )
        // Body: saturated, with only a light blur mixed in (wallpaper stays readable through the glass).
        // Frosted body: a real frost, so the glass reads as a pane, not a hole in the screen.
        val body = blurSaturate(sharp, radiusPx = 22f * downscale * context.resources.displayMetrics.density, sat = 1.3f, keepSharp = 0.12f)
        // Swap without recycling: the RenderThread may still be sampling the old pair.
        frosted = body
        crisp = sharp
    }

    /**
     * Area of the stored wallpaper the system shows on this screen (Android 15+ crops), trimmed
     * to the screen aspect around its centre. Null when unknown: then the whole image is used.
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
        val want = sw.toFloat() / sh
        if (out.width().toFloat() / out.height() > want) {
            val nw = (out.height() * want).roundToInt()
            val l = out.centerX() - nw / 2
            out.set(l, out.top, l + nw, out.bottom)
        } else {
            val nh = (out.width() / want).roundToInt()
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

    private fun zoomCrop(r: android.graphics.Rect, zoom: Float): android.graphics.Rect {
        if (zoom <= 1f) return r
        val nw = max(1, (r.width() / zoom).roundToInt())
        val nh = max(1, (r.height() / zoom).roundToInt())
        val l = r.centerX() - nw / 2
        val t = r.centerY() - nh / 2
        return android.graphics.Rect(l, t, l + nw, t + nh)
    }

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

    private fun centerCrop(b: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val s = max(w / b.width.toFloat(), h / b.height.toFloat())
        val c = Canvas(out)
        c.translate((w - b.width * s) / 2f, (h - b.height * s) / 2f)
        c.scale(s, s)
        c.drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** One-time GPU blur via RenderNode, then read back to a bitmap. */
    private fun blurSaturate(src: Bitmap, radiusPx: Float, sat: Float, keepSharp: Float): Bitmap {
        val node = RenderNode("axGlassFrost").apply {
            setPosition(0, 0, src.width, src.height)
            setRenderEffect(RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.MIRROR))
        }
        val rc = node.beginRecording()
        val cm = ColorMatrix().apply { setSaturation(sat) }
        rc.drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        node.endRecording()
        val hw = android.graphics.HardwareRenderer().apply {
            setContentRoot(node)
        }
        val reader = android.media.ImageReader.newInstance(
            src.width, src.height, android.graphics.PixelFormat.RGBA_8888, 1,
            android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or
                android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        hw.setSurface(reader.surface)
        hw.createRenderRequest().setWaitForPresent(true).syncAndDraw()
        val img = reader.acquireNextImage()
        val out = Bitmap.wrapHardwareBuffer(img.hardwareBuffer!!, null)!!
            .copy(Bitmap.Config.ARGB_8888, true)
        img.close(); reader.close(); hw.destroy(); node.discardDisplayList()
        // Mix part of the sharp (saturated) image back in, so the body is only lightly blurred.
        Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply {
            alpha = (keepSharp * 255).toInt()
            colorFilter = ColorMatrixColorFilter(cm)
        })
        return out
    }
}

/** Draws one glass element. Set bounds, call [setScreenPosition] when it moves. */
class AxLiquidGlassDrawable(
    private val wallpaper: AxGlassWallpaper,
    private val style: AxGlassStyle,
    private val density: Float,
) : Drawable() {

    /** Clear glass needs no wallpaper texture and does not depend on the screen position. */
    private val clear = style.clearBody
    private val shader =
        RuntimeShader(if (clear) AxClearGlassShader.SRC else AxLiquidGlassShader.SRC)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@AxLiquidGlassDrawable.shader }
    private var screenX = 0f
    private var screenY = 0f
    private var screenScale = 1f
    private var pressX = 0f
    private var pressY = 0f
    private var pressAmount = 0f
    private var lastCrisp: Bitmap? = null

    /** Corner radius in px; negative uses the style radius. */
    var radiusPx = -1f

    /** Extra room drawn outside the bounds for the shadow. */
    val shadowOutset: Float get() = (style.shadowDp + style.shadowDropDp) * density

    fun setScreenPosition(x: Float, y: Float, scale: Float = 1f) {
        if (clear) return
        if (x != screenX || y != screenY || scale != screenScale) {
            screenX = x; screenY = y; screenScale = scale; invalidateSelf()
        }
    }

    fun setPress(x: Float, y: Float, amount: Float) {
        pressX = x; pressY = y; pressAmount = amount; invalidateSelf()
    }

    private fun bindTextures() {
        val c = wallpaper.crisp ?: return
        val f = wallpaper.frosted ?: return
        if (c === lastCrisp) return
        lastCrisp = c
        shader.setInputShader("crisp", linear(c))
        shader.setInputShader("frosted", linear(f))
    }

    override fun draw(canvas: Canvas) {
        if ((!clear && wallpaper.crisp == null) || AxGlass.isBroken) return
        try {
            drawGlass(canvas)
        } catch (t: Throwable) {
            AxGlass.markBroken(t)
        }
    }

    private fun drawGlass(canvas: Canvas) {
        val b = bounds
        val d = density
        shader.setFloatUniform("boxSize", b.width().toFloat(), b.height().toFloat())
        if (clear) {
            shader.setFloatUniform("edgeLight", style.edgeLight)
        } else {
            bindTextures()
            shader.setFloatUniform("texScale", wallpaper.scale)
            shader.setFloatUniform("boxPos", screenX, screenY)
            shader.setFloatUniform("viewScale", screenScale)
            shader.setFloatUniform("refraction", style.refractionDp * d)
            shader.setFloatUniform("dispersion", style.dispersion)
            shader.setFloatUniform("edgeSharp", style.edgeSharp)
            shader.setFloatUniform("saturation", style.saturation)
            shader.setFloatUniform("clearBody", 0f)
            shader.setFloatUniform("bevelGlow", style.bevelGlow)
            shader.setFloatUniform("pressGlowAmt", 0.08f, 0.15f)
            shader.setFloatUniform("press", pressX, pressY, pressAmount, 90f * d)
        }
        shader.setFloatUniform("radius", if (radiusPx >= 0f) radiusPx else style.radiusDp * d)
        shader.setFloatUniform("squircle", style.squircle)
        shader.setFloatUniform("bevel", style.bevelDp * d)
        shader.setFloatUniform("tintColor", argb(style.tint))
        shader.setFloatUniform("rimColor", argb(style.rim))
        shader.setFloatUniform("rimWidth", style.rimWidthDp * d)
        shader.setFloatUniform("rimBack", style.rimBack)
        shader.setFloatUniform("rimAmbient", style.rimAmbient)
        shader.setFloatUniform("rimFalloff", style.rimFalloff)
        shader.setFloatUniform("light", -0.6f, -0.8f)
        shader.setFloatUniform("shadowSize", style.shadowDp * d)
        shader.setFloatUniform("shadowDrop", style.shadowDropDp * d)
        shader.setFloatUniform("shadowAlpha", style.shadowAlpha)

        val o = shadowOutset
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.drawRect(-o, -o, b.width() + o, b.height() + o, paint)
        canvas.restore()
    }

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
