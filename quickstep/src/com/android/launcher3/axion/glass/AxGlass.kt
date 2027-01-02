/*
 * Copyright (C) 2026 AxionOS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.axion.glass

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.android.launcher3.AxDockBackground
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import com.android.launcher3.Workspace
import com.android.launcher3.allapps.AxSmartDrawerManager
import com.android.launcher3.dragndrop.DragView
import com.android.launcher3.folder.AxFolderStyle
import com.android.launcher3.util.Executors
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.cos.CosSettings
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Liquid glass for the dock and the folders. One shared set of small wallpaper pictures, made off the
 * main thread when the wallpaper changes. No live blur.
 *
 * Each element shows the part of the wallpaper that lies behind its place at rest. So nothing has to
 * be drawn again while pages are swiped, apps open and close or the phone is unlocked.
 */
object AxGlass {
    private const val TAG = "AxGlass"
    private const val DEFAULT_TINT = 0x6B3E1A2E
    private const val DEFAULT_LIGHT_TINT = 0x75FFF8FC
    private const val BEND_IN_MS = 180L
    private const val PRESS_IN_MS = 120L
    private const val PRESS_OUT_MS = 260L
    private const val RETRY_MS = 1500L
    private const val MAX_RETRIES = 5

    @Volatile
    @JvmStatic
    var isBroken = false
        private set

    private var wallpaper: AxGlassWallpaper? = null
    private var listening = false
    private var appContext: Context? = null
    private val refreshing = AtomicBoolean(false)
    /** Counts the requests, so that one that comes while the pictures are made is not lost. */
    private val requests = AtomicInteger()
    private var retries = 0
    private val handler = Handler(Looper.getMainLooper())
    private val backgrounds = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val folders = WeakHashMap<View, AxLiquidGlassDrawable>()
    private val cards = WeakHashMap<View, AxLiquidGlassDrawable?>()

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
        animateBend(if (wp?.soft != null && !wp.isLive) 1f else 0f)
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
    private var pressFades = false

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
                        if (!view.isShown || !view.getGlobalVisibleRect(visibleRect) ||
                            !toLocal(view, glass, x, y)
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
                if (!pressFades) {
                    if (isSwiped(pressView)) animatePress(0f, PRESS_OUT_MS) else applyPress()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                if (pressGlass != null) animatePress(0f, PRESS_OUT_MS)
        }
    }

    private fun animatePress(target: Float, time: Long) {
        pressAnimator?.cancel()
        pressFades = target == 0f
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

    /** The light would draw the picture of a swiped page again in each frame, so it goes out. */
    private fun isSwiped(view: View?): Boolean {
        var page = view ?: return false
        while (true) {
            val parent = page.parent as? View ?: return false
            if (parent is Workspace<*>) return parent.isPageInTransition()
            page = parent
        }
    }

    private fun applyPress() {
        val view = pressView ?: return
        val glass = pressGlass ?: return
        toLocal(view, glass, pressX, pressY)
        glass.setPress(pressPoint[0], pressPoint[1], pressAmount)
        view.invalidate()
    }

    private val pressPoint = FloatArray(2)
    private val pressMatrix = Matrix()

    /** Puts a point of the screen into [pressPoint], from the corner of [glass]. True: it is on it. */
    private fun toLocal(view: View, glass: AxLiquidGlassDrawable, x: Float, y: Float): Boolean {
        placeMatrix.reset()
        view.transformMatrixToGlobal(placeMatrix)
        if (!placeMatrix.invert(pressMatrix)) return false
        pressPoint[0] = x
        pressPoint[1] = y
        pressMatrix.mapPoints(pressPoint)
        val b = glass.bounds
        pressPoint[0] -= b.left.toFloat()
        pressPoint[1] -= b.top.toFloat()
        return pressPoint[0] >= 0f && pressPoint[0] < b.width() &&
            pressPoint[1] >= 0f && pressPoint[1] < b.height()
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
                handler,
            )
            // The colours stay the same for some new wallpapers, then only this one comes.
            app.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) = refresh(app)
                },
                IntentFilter(Intent.ACTION_WALLPAPER_CHANGED),
                Context.RECEIVER_NOT_EXPORTED,
            )
            refresh(app)
        }
        return if (wp.crisp != null) wp else null
    }

    private fun screen(app: Context) =
        app.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    /** Makes the wallpaper pictures again in the background, then redraws every glass element. */
    @JvmStatic
    fun refresh(context: Context) {
        val app = context.applicationContext ?: context
        requests.incrementAndGet()
        if (refreshing.compareAndSet(false, true)) {
            Executors.UI_HELPER_EXECUTOR.execute { makePictures(app) }
        }
    }

    private fun makePictures(app: Context) {
        val request = requests.get()
        val done = try {
            val b = screen(app)
            val ok = (wallpaper ?: AxGlassWallpaper(app).also { wallpaper = it })
                .refresh(b.width(), b.height())
            if (ok && (AxSmartDrawerManager.isGrouped(app) || AxFolderStyle.isFull(app))) {
                // The light one only where it is used, full screen folders are always dark.
                val light = AxSmartDrawerManager.isGrouped(app) && !Utilities.isDarkTheme(app)
                if (light) drawerBackdrop(app, true)
                if (!light || AxFolderStyle.isFull(app)) drawerBackdrop(app, false)
            }
            ok
        } catch (t: Throwable) {
            Log.w(TAG, "Wallpaper pictures failed", t)
            false
        }
        refreshing.set(false)
        Executors.MAIN_EXECUTOR.execute { onTexturesChanged() }
        if (requests.get() != request) {
            // The wallpaper changed again meanwhile.
            if (refreshing.compareAndSet(false, true)) {
                Executors.UI_HELPER_EXECUTOR.execute { makePictures(app) }
            }
        } else if (done) {
            retries = 0
        } else if (retries++ < MAX_RETRIES) {
            handler.postDelayed({ refresh(app) }, RETRY_MS * retries)
        }
    }

    /** When the home screen comes back: makes sure that the glass never keeps an old wallpaper. */
    @JvmStatic
    fun onHomeResumed(context: Context) {
        val app = context.applicationContext ?: context
        val wp = wallpaper ?: return
        if (!listening || !isEnabled(app) && !AxSmartDrawerManager.isGrouped(app)) return
        Executors.UI_HELPER_EXECUTOR.execute {
            val stale = try {
                val b = screen(app)
                wp.isStale(b.width(), b.height())
            } catch (t: Throwable) {
                false
            }
            if (stale) {
                retries = 0
                refresh(app)
            }
        }
    }

    private var look: AxGlassLook? = null
    private var deepLook: AxGlassLook? = null
    private var lookAmount = -1
    private var lookDark = false
    private var lookColor = 0

    /** The look for the slider and the theme. The same object as long as nothing changed. */
    private fun lookFor(context: Context, style: AxGlassStyle): AxGlassLook {
        val amount = CosSettings.glassAmount(context)
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val color = wallpaper?.deepColor ?: 0
        val old = look
        if (old == null || amount != lookAmount || dark != lookDark || color != lookColor) {
            lookAmount = amount
            lookDark = dark
            lookColor = color
            val l = AxGlassLook.of(amount / 100f, dark)
            look = l
            deepLook = AxGlassLook.deep(l, amount / 100f, dark, color)
        }
        return (if (style.deep) deepLook else look)!!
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
        for ((v, d) in backgrounds.entries.toList()) {
            if (v != null && !d.style.clearBody) d.look = lookFor(v.context, d.style)
            d.invalidateSelf()
        }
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

    @Volatile private var darkBackdrop: Backdrop? = null
    @Volatile private var lightBackdrop: Backdrop? = null

    /**
     * The blurred wallpaper for the grouped drawer, dark enough for white text or, if [light],
     * bright enough for dark text. A small finished picture, so nothing is blurred while the drawer
     * moves. Null while it is not ready and with a live wallpaper. Does not depend on the glass
     * switch.
     */
    @JvmStatic
    fun drawerBackdrop(context: Context, light: Boolean): Bitmap? {
        val source = wallpaper(context)?.takeIf { !it.isLive }?.frosted ?: return null
        return makeBackdrop(source, light).picture
    }

    /** Colour of the cards on [drawerBackdrop]. */
    @JvmStatic
    fun drawerTint(light: Boolean): Int =
        if (light) lightBackdrop?.tint ?: DEFAULT_LIGHT_TINT
        else darkBackdrop?.tint ?: DEFAULT_TINT

    private fun makeBackdrop(source: Bitmap, light: Boolean): Backdrop {
        val old = if (light) lightBackdrop else darkBackdrop
        if (old != null && old.source === source) return old
        val wide = ((wallpaper?.extra ?: 0f) * AxGlassWallpaper.SOFT_SCALE).roundToInt()
            .coerceIn(0, source.width - 1)
        val w = source.width - wide
        val h = source.height
        val picture = Bitmap.createBitmap(source, wide / 2, 0, w, h)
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
        val luminance = Color.luminance(mean)
        val hsv = FloatArray(3)
        Color.colorToHSV(mean, hsv)
        if (light) {
            // A dark wallpaper needs more white below dark text than a bright one.
            val wash = (0.72f - luminance * 0.3f).coerceIn(0.56f, 0.72f)
            Canvas(picture).drawColor(Color.argb((wash * 255).roundToInt(), 255, 250, 253))
            hsv[1] = (hsv[1] * 0.1f).coerceAtMost(0.06f)
            hsv[2] = 1f
            return Backdrop(source, picture, Color.HSVToColor(0x75, hsv))
                .also { lightBackdrop = it }
        }
        // A bright wallpaper needs more shade below white text than a dark one.
        val shade = (0.2f + (luminance - 0.12f) * 0.9f).coerceIn(0.2f, 0.62f)
        Canvas(picture).drawColor(Color.argb((shade * 255).roundToInt(), 18, 12, 16))
        hsv[1] = (hsv[1] * 1.1f).coerceAtMost(0.58f)
        hsv[2] = 0.24f
        return Backdrop(source, picture, Color.HSVToColor(0x6B, hsv)).also { darkBackdrop = it }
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
        // Until the pictures are there, only tint and light show over the real wallpaper.
        wallpaper(context)
        val wp = wallpaper ?: return null
        return try {
            AxLiquidGlassDrawable(wp, style, context.resources.displayMetrics.density).also {
                if (!style.clearBody) it.look = lookFor(context, style)
            }
        } catch (t: Throwable) {
            markBroken(t)
            null
        }
    }

    /**
     * Glass background for [view] (the dock icon row). Follows the view's position on screen.
     * Returns null when glass is off.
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
                place(d, view, d.bounds.left.toFloat(), d.bounds.top.toFloat())
                return true
            }
        })
        return d
    }

    /**
     * Whether an open folder gets the glass panel. It is deep in both themes, text on it is white.
     * Without the frosted sheet the home icons would show through the panel.
     */
    @JvmStatic
    fun hasPanel(context: Context): Boolean =
        isEnabled(context) && wallpaper(context)?.takeIf { !it.isLive }?.frosted != null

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
        if (!hasPanel(view.context)) return false
        val d = folders[view] ?: newDrawable(view.context, AxGlassStyle.PANEL)?.also {
            folders[view] = it
            follow(view, it) { true }
        } ?: return false
        if (isBroken) return false
        d.bend = bend
        d.look = lookFor(view.context, d.style)
        d.bounds = bounds
        d.radiusPx = radius
        place(d, view, bounds.left.toFloat(), bounds.top.toFloat())
        d.draw(canvas)
        return true
    }

    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val backdropMatrix = Matrix()

    /**
     * Frosted wallpaper over the whole of [view] with [alpha] 0..1, plus a light dim.
     * Cheap: one bitmap draw from the prepared texture, no live blur.
     */
    @JvmStatic
    fun drawBackdrop(canvas: Canvas, view: View, alpha: Float): Boolean {
        if (!isEnabled(view.context)) return false
        val wp = wallpaper(view.context)?.takeIf { !it.isLive } ?: return false
        val f = wp.frosted ?: return false
        val a = alpha.coerceIn(0f, 1f)
        if (a <= 0f) return true
        placeMatrix.reset()
        view.transformMatrixToGlobal(placeMatrix)
        placeMatrix.invert(backdropMatrix)
        val inv = 1f / AxGlassWallpaper.SOFT_SCALE
        backdropMatrix.preTranslate(-pictureShift(view, null), 0f)
        backdropMatrix.preScale(inv, inv)
        backdropPaint.alpha = (a * 255).roundToInt()
        canvas.drawBitmap(f, backdropMatrix, backdropPaint)
        canvas.drawColor(((a * 0x30).roundToInt() shl 24))
        return true
    }

    /**
     * The blurred wallpaper behind a folder that is open on the whole screen, [alpha] 0..1. A plain
     * dark sheet while the picture is not there. Does not depend on the glass switch.
     */
    @JvmStatic
    fun drawFullBackdrop(canvas: Canvas, view: View, alpha: Float) {
        val a = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
        if (a == 0) return
        val picture = drawerBackdrop(view.context, false)
        if (picture == null) {
            canvas.drawColor(Color.argb(a * 0xD8 / 255, 18, 12, 16))
            return
        }
        fullRect.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
        backdropPaint.alpha = a
        canvas.drawBitmap(picture, null, fullRect, backdropPaint)
    }

    private val fullRect = RectF()

    private val placeMatrix = Matrix()
    private val placePts = FloatArray(4)

    /**
     * Puts [d] at ([x], [y]) of [view]. Counts the plain layout only: no swipe, no zoom and no slide
     * of the view or its parents. Something that is dragged has no place, it shows what is below it.
     * Returns whether the picture changed.
     */
    private fun place(d: AxLiquidGlassDrawable, view: View, x: Float, y: Float): Boolean {
        var left = x
        var top = y
        var page: View? = null
        var v = view
        while (true) {
            left += v.left
            top += v.top
            val parent = v.parent as? View ?: break
            if (parent is DragView<*>) return placeNow(d, view, x, y)
            if (parent is Workspace<*>) {
                page = v
                left -= parent.getRestScroll(v)
            } else {
                left -= parent.scrollX
            }
            top -= parent.scrollY
            v = parent
        }
        return d.setScreenPosition(left, top, 1f, pictureShift(view, page))
    }

    private fun placeNow(d: AxLiquidGlassDrawable, view: View, x: Float, y: Float): Boolean {
        placeMatrix.reset()
        view.transformMatrixToGlobal(placeMatrix)
        placePts[0] = x; placePts[1] = y; placePts[2] = x + 100f; placePts[3] = y
        placeMatrix.mapPoints(placePts)
        val scale = kotlin.math.hypot(placePts[2] - placePts[0], placePts[3] - placePts[1]) / 100f
        return d.setScreenPosition(
            placePts[0], placePts[1], if (scale > 0f) scale else 1f, pictureShift(view, null),
        )
    }

    /** How far a wallpaper that scrolls with the pages is moved while [page] or the current one rests. */
    private fun pictureShift(view: View, page: View?): Float {
        val extra = wallpaper?.extra ?: 0f
        if (extra < 1f) return 0f
        val workspace = page?.parent as? Workspace<*>
            ?: (ActivityContext.lookupContextNoThrow<Launcher>(view.context) as? Launcher)?.workspace
            ?: return 0f
        return extra * workspace.getRestWallpaperOffset(page)
    }

    /**
     * Draws a folder again when its place at rest became another one, for example after a change of
     * the grid. Only while it [shows] the wallpaper and is on the screen.
     */
    private fun follow(icon: View, d: AxLiquidGlassDrawable, shows: () -> Boolean) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (shows()) {
                if (icon.getGlobalVisibleRect(visibleRect) &&
                    place(d, icon, d.bounds.left.toFloat(), d.bounds.top.toFloat())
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

    /** Corners of the glass behind the dock, and how much larger than [view] it is on each side. */
    @JvmStatic
    fun setPlate(view: View, radiusPx: Float, curve: Float, more: android.graphics.Rect) {
        val d = backgrounds[view] ?: return
        d.radiusPx = radiusPx
        d.squircle = curve
        d.setMore(more, view.width, view.height)
        d.invalidateSelf()
    }

    /** Forgets the glass background of [view] (glass switched off). */
    @JvmStatic
    fun clearBackground(view: View) {
        backgrounds.remove(view)
    }

    /**
     * Draws the glass folder plate into [canvas] (local to [icon]) at [bounds].
     * A [radiusPx] below 0 and a [curve] of 0 are those of the style.
     * Returns false when glass is off, so the caller draws the normal plate.
     */
    @JvmStatic
    fun drawFolder(
        canvas: Canvas,
        icon: View,
        bounds: RectF,
        radiusPx: Float,
        curve: Float,
        petals: Float,
    ): Boolean {
        if (!isEnabled(icon.context)) return false
        val d = folders[icon] ?: newDrawable(icon.context, AxGlassStyle.FOLDER)?.also {
            folders[icon] = it
            follow(icon, it) { bend > 0f }
        } ?: return false
        if (isBroken) return false
        d.bend = bend
        d.look = lookFor(icon.context, d.style)
        d.radiusPx = radiusPx
        d.squircle = curve
        d.petals = petals
        d.setBounds(
            bounds.left.roundToInt(), bounds.top.roundToInt(),
            bounds.right.roundToInt(), bounds.bottom.roundToInt(),
        )
        place(d, icon, bounds.left, bounds.top)
        d.draw(canvas)
        return true
    }
}
