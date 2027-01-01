/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.axion.glass

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.android.launcher3.AxDockBackground
import com.android.launcher3.Workspace
import com.android.launcher3.allapps.AxSmartDrawerManager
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
    private const val DEFAULT_TINT = 0x6B3E1A2E
    private const val BEND_IN_MS = 180L
    private const val PRESS_IN_MS = 120L
    private const val PRESS_OUT_MS = 260L

    @Volatile
    @JvmStatic
    var isBroken = false
        private set

    private var wallpaper: AxGlassWallpaper? = null
    private var listening = false
    private var appContext: Context? = null
    private val refreshing = AtomicBoolean(false)
    private val backgrounds = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val folders = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val cards = WeakHashMap<View, AxLiquidGlassDrawable?>()
    private val loc = IntArray(2)

    /** 0..1: how much of the bent wallpaper the edges on the home screen show. */
    private var bend = 0f
    private var bendTarget = 0f
    private var bendAnimator: ValueAnimator? = null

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

    /**
     * The edges bend the wallpaper from the moment its picture is there, and keep doing so while apps,
     * the lock screen or the drawer come and go. Taking the bend away meanwhile showed as a jump each
     * time the home screen came back.
     */
    private fun updateBend() {
        val wp = wallpaper
        animateBend(if (wp?.crisp != null && !wp.isLive) 1f else 0f)
    }

    private fun animateBend(target: Float) {
        if (target == bendTarget) return
        bendTarget = target
        bendAnimator?.cancel()
        bendAnimator = ValueAnimator.ofFloat(bend, target).apply {
            duration = BEND_IN_MS
            addUpdateListener {
                bend = it.animatedValue as Float
                for (d in backgrounds.values.toList()) d?.bend = bend
                for (d in cards.values.toList()) d?.bend = bend
                for (v in folders.keys.toList()) v?.invalidate()
            }
            start()
        }
    }

    private var pressView: View? = null
    private var pressGlass: AxLiquidGlassDrawable? = null
    private var pressAmount = 0f
    private var pressX = 0f
    private var pressY = 0f
    private var pressAnimator: ValueAnimator? = null

    /**
     * The glass below the finger lights up. Sees every touch of the launcher window and takes none.
     * Only the touched glass is drawn again, and only while the finger moves or the light fades.
     */
    @JvmStatic
    fun onTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                endPress()
                if (isBroken) return
                val x = ev.rawX
                val y = ev.rawY
                for (map in listOf(backgrounds, cards, folders)) {
                    for (view in map.keys.toList()) {
                        val glass = map[view] ?: continue
                        if (!glass.contains(x, y) || !view.isShown ||
                            !view.getGlobalVisibleRect(visibleRect)
                        ) continue
                        // An open folder lies above everything else.
                        if (pressView is com.android.launcher3.folder.Folder) continue
                        pressView = view
                        pressGlass = glass
                    }
                }
                if (pressGlass == null) return
                pressX = x
                pressY = y
                animatePress(1f, PRESS_IN_MS)
            }
            MotionEvent.ACTION_MOVE -> if (pressGlass != null) {
                pressX = ev.rawX
                pressY = ev.rawY
                applyPress()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                if (pressGlass != null) animatePress(0f, PRESS_OUT_MS)
        }
    }

    private fun animatePress(target: Float, time: Long) {
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressAmount, target).apply {
            duration = time
            addUpdateListener {
                pressAmount = it.animatedValue as Float
                applyPress()
                if (target == 0f && pressAmount == 0f) {
                    pressView = null
                    pressGlass = null
                }
            }
            start()
        }
    }

    private fun applyPress() {
        pressGlass?.setPressOnScreen(pressX, pressY, pressAmount)
        pressView?.invalidate()
    }

    private fun endPress() {
        pressAnimator?.cancel()
        pressAmount = 0f
        applyPress()
        pressView = null
        pressGlass = null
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
                if (AxSmartDrawerManager.isGrouped(app)) drawerBackdrop(app)
            } catch (t: Throwable) {
                Log.w(TAG, "Wallpaper texture refresh failed", t)
            } finally {
                refreshing.set(false)
            }
            Executors.MAIN_EXECUTOR.execute { onTexturesChanged() }
        }
    }

    /** A view that changes its background between glass and its own look. */
    interface Card {
        fun onGlassChanged()
    }

    /** After the switch, the wallpaper or the state of the shader changed. */
    @JvmStatic
    fun onTexturesChanged() {
        updateBend()
        AxDockBackground.refreshAll()
        for (v in folders.keys.toList()) v?.invalidate()
        for (v in cards.keys.toList()) {
            ((v as? Card) ?: (v?.parent as? Card))?.onGlassChanged()
            v?.invalidate()
        }
    }

    /**
     * The category page of the app drawer lies straight on the still wallpaper: no blur, no zoom,
     * no home screen behind it. Only with the glass switch on and without a live wallpaper.
     */
    @JvmStatic
    fun isClearDrawer(context: Context?): Boolean {
        if (context == null) return false
        if (appContext == null) appContext = context.applicationContext ?: context
        if (!isEnabled(context) || !AxSmartDrawerManager.isEnabled(context)) return false
        wallpaper(context)
        return wallpaper?.isLive != true
    }

    /** No blur, no zoom and no home screen behind the drawer: the clear one or the grouped one. */
    @JvmStatic
    fun isStillDrawer(context: Context?): Boolean =
        isClearDrawer(context) || context != null && AxSmartDrawerManager.isGrouped(context)

    /** For callers without a context. */
    @JvmStatic
    fun isStillDrawer(): Boolean = isStillDrawer(appContext)

    private class Backdrop(val source: Bitmap, val picture: Bitmap, val tint: Int)

    @Volatile private var backdrop: Backdrop? = null

    /**
     * The blurred wallpaper for the grouped drawer, dark enough for white text. A small finished
     * picture, so nothing is blurred while the drawer moves. Null while it is not ready and with a
     * live wallpaper. Does not depend on the glass switch.
     */
    @JvmStatic
    fun drawerBackdrop(context: Context): Bitmap? {
        val source = wallpaper(context)?.takeIf { !it.isLive }?.frosted ?: return null
        return makeBackdrop(source).picture
    }

    /** Colour of the cards on [drawerBackdrop]. */
    @JvmStatic
    fun drawerTint(): Int = backdrop?.tint ?: DEFAULT_TINT

    private fun makeBackdrop(source: Bitmap): Backdrop {
        backdrop?.let { if (it.source === source) return it }
        val w = (source.width / 2).coerceAtLeast(1)
        val h = (source.height / 2).coerceAtLeast(1)
        val picture = Bitmap.createScaledBitmap(source, w, h, true)
            .copy(Bitmap.Config.ARGB_8888, true)
        var r = 0
        var g = 0
        var b = 0
        for (i in 0 until 256) {
            val p = picture.getPixel((i % 16 * 2 + 1) * w / 32, (i / 16 * 2 + 1) * h / 32)
            r += Color.red(p)
            g += Color.green(p)
            b += Color.blue(p)
        }
        val mean = Color.rgb(r / 256, g / 256, b / 256)
        // A bright wallpaper needs more shade below white text than a dark one.
        val shade = (0.2f + (Color.luminance(mean) - 0.12f) * 0.9f).coerceIn(0.2f, 0.62f)
        Canvas(picture).drawColor(Color.argb((shade * 255).roundToInt(), 18, 12, 16))
        val hsv = FloatArray(3)
        Color.colorToHSV(mean, hsv)
        hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.58f)
        hsv[2] = 0.24f
        return Backdrop(source, picture, Color.HSVToColor(0x6B, hsv)).also { backdrop = it }
    }

    /** For callers without a context. */
    @JvmStatic
    fun isClearDrawer(): Boolean = isClearDrawer(appContext)

    /**
     * Glass for [view], a part of the clear drawer. Null when the drawer has its plain look. The
     * [Card] that is or holds [view] is told when to ask again.
     */
    @JvmStatic
    fun drawerBackground(view: View, style: AxGlassStyle): AxLiquidGlassDrawable? {
        val old = cards[view]
        if (!cards.containsKey(view)) cards[view] = null
        if (!isClearDrawer(view.context)) return null
        if (old != null) return old
        val d = newDrawable(view.context, style) ?: return null
        d.bend = bend
        cards[view] = d
        follow(view, d) { bend > 0f && view.background === d }
        return d
    }

    private fun newDrawable(context: Context, style: AxGlassStyle): AxLiquidGlassDrawable? {
        // Clear glass shows the real wallpaper, so it does not wait for the textures.
        val ready = wallpaper(context)
        val wp = ready ?: (if (style.clearBody) wallpaper else null) ?: return null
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
        d.bend = bend
        backgrounds[view] = d
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (backgrounds[view] !== d) {
                    view.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
                place(d, view, 0f, 0f)
                return true
            }
        })
        return d
    }

    /**
     * Draws a glass panel (open folder) into [canvas], local to [view], at [bounds] with
     * [radius] px corners. Returns false when glass is off, so the caller draws its own panel.
     */
    /** Glass only on the home screen and the dock, not in the app drawer. */
    @JvmStatic
    fun isHomeContainer(container: Int): Boolean =
        container == com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP ||
            container == com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT

    @JvmStatic
    fun drawPanel(canvas: Canvas, view: View, bounds: android.graphics.Rect, radius: Float): Boolean {
        if (!isEnabled(view.context) || bounds.isEmpty) return false
        // Without the frosted sheet the home icons would show through the panel.
        if (wallpaper(view.context)?.frosted == null) return false
        val d = folders[view] ?: newDrawable(view.context, AxGlassStyle.PANEL)?.also {
            folders[view] = it
            follow(view, it) { true }
        } ?: return false
        if (isBroken) return false
        d.bounds = bounds
        d.radiusPx = radius
        place(d, view, bounds.left.toFloat(), bounds.top.toFloat())
        d.draw(canvas)
        return true
    }

    private val rimPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
    }
    private val sheenPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val rimRect = RectF()

    /**
     * Glass rim and top sheen over a panel that already has its own live blur (open folder).
     * Cheap: two gradient paints, no shader, no texture. Returns false when glass is off.
     */
    @JvmStatic
    fun drawPanelRim(canvas: Canvas, view: View, bounds: RectF, radius: Float): Boolean {
        if (!isEnabled(view.context) || bounds.isEmpty) return false
        val d = view.resources.displayMetrics.density
        val w = 1.6f * d
        rimRect.set(bounds); rimRect.inset(w / 2f, w / 2f)
        rimPaint.strokeWidth = w
        rimPaint.shader = android.graphics.LinearGradient(
            0f, bounds.top, 0f, bounds.bottom,
            intArrayOf(0xCCFFFFFF.toInt(), 0x33FFFFFF, 0x66FFFFFF),
            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        sheenPaint.shader = android.graphics.LinearGradient(
            0f, bounds.top, 0f, bounds.top + bounds.height() * 0.45f,
            0x26FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(bounds, radius, radius, sheenPaint)
        canvas.drawRoundRect(rimRect, radius, radius, rimPaint)
        return true
    }

    private val backdropPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val backdropMatrix = android.graphics.Matrix()

    /**
     * Frosted wallpaper over the whole of [view] with [alpha] 0..1, plus a light dim.
     * Cheap: one bitmap draw from the prepared texture, no live blur.
     */
    @JvmStatic
    fun drawBackdrop(canvas: Canvas, view: View, alpha: Float): Boolean {
        if (!isEnabled(view.context)) return false
        val wp = wallpaper(view.context) ?: return false
        val f = wp.frosted ?: return false
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0f) return true
        placeMatrix.reset()
        view.transformMatrixToGlobal(placeMatrix)
        placeMatrix.invert(backdropMatrix)
        val inv = 1f / wp.scale
        backdropMatrix.preScale(inv, inv)
        backdropPaint.alpha = (a * 255).roundToInt()
        canvas.drawBitmap(f, backdropMatrix, backdropPaint)
        canvas.drawColor(((a * 0x30).roundToInt() shl 24))
        return true
    }

    private val placeMatrix = android.graphics.Matrix()
    private val placePts = FloatArray(4)

    /**
     * Puts [d] at view-local ([x], [y]) on screen, including the view's own and its parents'
     * scale (unlock / app-close zoom), so the glass keeps showing the wallpaper right behind it.
     */
    private fun place(
        d: AxLiquidGlassDrawable, view: View, x: Float, y: Float, shift: Float = 0f,
    ): Boolean {
        placeMatrix.reset()
        view.transformMatrixToGlobal(placeMatrix)
        placePts[0] = x; placePts[1] = y; placePts[2] = x + 100f; placePts[3] = y
        placeMatrix.mapPoints(placePts)
        val scale = kotlin.math.hypot(placePts[2] - placePts[0], placePts[3] - placePts[1]) / 100f
        return d.setScreenPosition(
            placePts[0] + shift, placePts[1], if (scale > 0f) scale else 1f,
        )
    }

    /**
     * How far the home page of [icon] is swiped away from its place. The glass of a page keeps the
     * picture it has when the page rests: a new picture in each frame of a swipe would mean that
     * the finished layer of the page, with all its icons and widgets, is drawn again each time.
     * NaN while a page style turns or scales the pages, then the glass stays as it is.
     */
    private fun pageShift(icon: View): Float {
        var page = icon
        while (true) {
            val parent = page.parent as? View ?: return 0f
            if (parent is Workspace<*>) {
                return parent.getPageShift(page)
            }
            page = parent
        }
    }

    /**
     * A folder is not drawn again when its page or an animation moves it, but its glass then lies on
     * another part of the wallpaper. Only while it [shows] the wallpaper and is on the screen, and
     * nothing is drawn while it stands still.
     */
    private fun follow(icon: View, d: AxLiquidGlassDrawable, shows: () -> Boolean) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (shows()) {
                val shift = pageShift(icon)
                if (!shift.isNaN() && icon.getGlobalVisibleRect(visibleRect) &&
                    place(d, icon, d.bounds.left.toFloat(), d.bounds.top.toFloat(), shift)
                ) {
                    icon.invalidate()
                }
            }
            true
        }
        val attach = object : View.OnAttachStateChangeListener {
            private var observer: ViewTreeObserver? = null

            override fun onViewAttachedToWindow(v: View) {
                onViewDetachedFromWindow(v)
                observer = v.viewTreeObserver.also { it.addOnPreDrawListener(listener) }
            }

            override fun onViewDetachedFromWindow(v: View) {
                observer?.let { if (it.isAlive) it.removeOnPreDrawListener(listener) }
                observer = null
            }
        }
        icon.addOnAttachStateChangeListener(attach)
        if (icon.isAttachedToWindow) attach.onViewAttachedToWindow(icon)
    }

    private val visibleRect = android.graphics.Rect()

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
            follow(icon, it) { bend > 0f }
        } ?: return false
        if (isBroken) return false
        d.bend = bend
        d.setBounds(
            bounds.left.roundToInt(), bounds.top.roundToInt(),
            bounds.right.roundToInt(), bounds.bottom.roundToInt(),
        )
        val shift = pageShift(icon)
        if (!shift.isNaN()) place(d, icon, bounds.left, bounds.top, shift)
        d.draw(canvas)
        return true
    }
}
