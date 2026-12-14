/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.axion.glass

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.android.launcher3.AxDockBackground
import com.android.launcher3.util.Executors
import com.android.quickstep.cos.CosSettings
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Liquid glass for the dock and folder icons. One shared pair of wallpaper textures
 * (1/3 screen size), refreshed off the main thread when the wallpaper changes. No live blur.
 */
object AxGlass {
    private const val TAG = "AxGlass"

    @Volatile
    @JvmStatic
    var isBroken = false
        private set

    private var wallpaper: AxGlassWallpaper? = null
    private var listening = false
    private val refreshing = AtomicBoolean(false)
    private val backgrounds = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val folders = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val loc = IntArray(2)

    /** Glass is on in settings and the shader works on this device. */
    @JvmStatic
    fun isEnabled(context: Context?): Boolean =
        context != null && !isBroken && CosSettings.liquidGlass(context)

    /** A shader error turns glass off for this process; the plain dock and folders come back. */
    @JvmStatic
    fun markBroken(t: Throwable) {
        if (isBroken) return
        isBroken = true
        Log.e(TAG, "Liquid glass disabled", t)
        Executors.MAIN_EXECUTOR.execute { onTexturesChanged() }
    }

    private fun wallpaper(context: Context): AxGlassWallpaper? {
        val app = context.applicationContext ?: context
        val wp = wallpaper ?: AxGlassWallpaper(app).also { wallpaper = it }
        if (!listening) {
            listening = true
            WallpaperManager.getInstance(app).addOnColorsChangedListener(
                { _, which -> if (which and WallpaperManager.FLAG_SYSTEM != 0) refresh(app) },
                Handler(Looper.getMainLooper()),
            )
            refresh(app)
        }
        return if (wp.crisp != null) wp else null
    }

    /** Rebuilds the wallpaper textures in the background, then redraws every glass element. */
    @JvmStatic
    fun refresh(context: Context) {
        val app = context.applicationContext ?: context
        if (!refreshing.compareAndSet(false, true)) return
        Executors.UI_HELPER_EXECUTOR.execute {
            try {
                val b = app.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                (wallpaper ?: AxGlassWallpaper(app).also { wallpaper = it })
                    .refresh(b.width(), b.height())
            } catch (t: Throwable) {
                Log.w(TAG, "Wallpaper texture refresh failed", t)
            } finally {
                refreshing.set(false)
            }
            Executors.MAIN_EXECUTOR.execute { onTexturesChanged() }
        }
    }

    private fun onTexturesChanged() {
        AxDockBackground.refreshAll()
        AxGlassSwap.reapplyAll()
        for (v in folders.keys.toList()) v?.invalidate()
    }

    private fun newDrawable(context: Context, style: AxGlassStyle): AxLiquidGlassDrawable? {
        val wp = wallpaper(context) ?: return null
        return try {
            AxLiquidGlassDrawable(wp, style, context.resources.displayMetrics.density)
        } catch (t: Throwable) {
            markBroken(t)
            null
        }
    }

    /**
     * Glass background for [view] (the dock icon row). Follows the view's position on screen.
     * Returns null while the textures are not ready yet or glass is off.
     */
    @JvmStatic
    fun background(view: View, style: AxGlassStyle): AxLiquidGlassDrawable? {
        if (!isEnabled(view.context)) return null
        backgrounds[view]?.let { return it }
        val d = newDrawable(view.context, style) ?: return null
        backgrounds[view] = d
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (backgrounds[view] !== d) {
                    view.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                view.getLocationOnScreen(loc)
                d.setScreenPosition(loc[0].toFloat(), loc[1].toFloat())
                return true
            }
        })
        return d
    }

    /**
     * Draws a glass panel (open folder) into [canvas], local to [view], at [bounds] with
     * [radius] px corners. Returns false when glass is off, so the caller draws its own panel.
     */
    @JvmStatic
    fun drawPanel(canvas: Canvas, view: View, bounds: android.graphics.Rect, radius: Float): Boolean {
        if (!isEnabled(view.context) || bounds.isEmpty) return false
        val d = folders[view] ?: newDrawable(view.context, AxGlassStyle.PANEL)?.also {
            folders[view] = it
        } ?: return false
        if (isBroken) return false
        d.bounds = bounds
        d.radiusPx = radius
        view.getLocationOnScreen(loc)
        d.setScreenPosition(loc[0] + bounds.left.toFloat(), loc[1] + bounds.top.toFloat())
        d.draw(canvas)
        return true
    }

    private val backdropPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val backdropMatrix = android.graphics.Matrix()

    /**
     * Draws the frosted wallpaper over the whole of [view] (the drawer scrim) with [alpha]
     * 0..1, instead of a live blur. Returns false when glass is off or not ready.
     */
    @JvmStatic
    fun drawBackdrop(canvas: Canvas, view: View, alpha: Float): Boolean {
        if (!isEnabled(view.context)) return false
        val wp = wallpaper(view.context) ?: return false
        val f = wp.frosted ?: return false
        if (alpha <= 0f) return true
        view.getLocationOnScreen(loc)
        val inv = 1f / wp.scale
        backdropMatrix.setScale(inv, inv)
        backdropMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        backdropPaint.alpha = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
        canvas.drawBitmap(f, backdropMatrix, backdropPaint)
        return true
    }

    /** Forgets the glass background of [view] (glass switched off). */
    @JvmStatic
    fun clearBackground(view: View) {
        backgrounds.remove(view)
    }

    /**
     * Draws the glass folder plate into [canvas] (local to [icon]) at [bounds].
     * Returns false when glass is off or not ready, so the caller draws the normal plate.
     */
    @JvmStatic
    fun drawFolder(canvas: Canvas, icon: View, bounds: RectF): Boolean {
        if (!isEnabled(icon.context)) return false
        val d = folders[icon] ?: newDrawable(icon.context, AxGlassStyle.FOLDER)?.also {
            folders[icon] = it
        } ?: return false
        if (isBroken) return false
        d.setBounds(
            bounds.left.roundToInt(), bounds.top.roundToInt(),
            bounds.right.roundToInt(), bounds.bottom.roundToInt(),
        )
        icon.getLocationOnScreen(loc)
        d.setScreenPosition(loc[0] + bounds.left, loc[1] + bounds.top)
        d.draw(canvas)
        return true
    }
}

/**
 * Glass backgrounds that swap with a plain drawable (drawer search bar). Re-applied when
 * the switch or the wallpaper changes.
 */
object AxGlassSwap {
    private class Entry(val plain: android.graphics.drawable.Drawable?, val style: AxGlassStyle)
    private val views = WeakHashMap<View, Entry>()

    /** Remembers [view]'s plain background and applies glass if it is on. */
    @JvmStatic
    fun attach(view: View, style: AxGlassStyle) {
        if (!views.containsKey(view)) views[view] = Entry(view.background, style)
        apply(view)
    }

    @JvmStatic
    fun reapplyAll() {
        for (v in views.keys.toList()) v?.let { apply(it) }
    }

    private fun apply(view: View) {
        val e = views[view] ?: return
        val glass = if (AxGlass.isEnabled(view.context)) AxGlass.background(view, e.style) else null
        if (glass == null) AxGlass.clearBackground(view)
        val want = glass ?: e.plain
        if (view.background !== want) view.background = want
    }
}
