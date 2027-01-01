/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.launcher3.widget

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.HapticFeedbackConstants
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.Launcher
import com.android.launcher3.Reorderable
import com.android.launcher3.dragndrop.DraggableView
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WidgetStackInfo
import com.android.launcher3.popup.Poppable
import com.android.launcher3.popup.PoppableType
import com.android.launcher3.util.ItemInflater
import com.android.launcher3.util.MultiTranslateDelegate
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.util.WidgetSizeHandler.Companion.updateSizeRanges
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shows up to [WidgetStackInfo.MAX_STACK_SIZE] widgets of the same size as a stack of cards.
 *
 * A swipe lifts the front card away while the next one comes up from behind. At most two cards are
 * drawn at any time, and both are cached as textures while they move, so a swipe never makes the
 * widgets draw themselves again.
 */
class WidgetStackView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr),
    DraggableView,
    Reorderable,
    Poppable,
    WidgetStackInfo.OnStackChangeListener {

    var stackInfo: WidgetStackInfo? = null
        private set

    val childViews = mutableListOf<View>()
    var currentPage = 0
        private set

    private var currentScroll = 0f
    private var lastTouchPos = 0f
    private var downX = 0f
    private var downY = 0f
    private var isSwiping = false
    private var snapAnimator: SpringAnimation? = null
    private var itemInflater: ItemInflater<*>? = null
    private val activityContext: ActivityContext = ActivityContext.lookupContext(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null

    private var pageIndicatorAlpha = 0f
    private var pageIndicatorFadeAnimator: ValueAnimator? = null
    private val dimPageIndicator = Runnable {
        if (pageIndicatorAlpha <= PAGE_INDICATOR_IDLE_ALPHA) return@Runnable
        pageIndicatorFadeAnimator?.cancel()
        pageIndicatorFadeAnimator =
            ValueAnimator.ofFloat(pageIndicatorAlpha, PAGE_INDICATOR_IDLE_ALPHA).apply {
                duration = PAGE_INDICATOR_FADE_DURATION_MS
                addUpdateListener {
                    pageIndicatorAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    private val translateDelegate = MultiTranslateDelegate(this)
    private var scaleToFit = 1f
    private var reorderBounceScale = 1f

    private val density = resources.displayMetrics.density
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dotShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    val widgetCount: Int
        get() = childViews.size

    val isVerticalSwipe: Boolean
        get() = stackInfo?.isVerticalSwipe == true

    private fun pageExtent(): Float = (if (isVerticalSwipe) height else width).toFloat()

    init {
        setWillNotDraw(false)
        isFocusable = true
        accessibilityDelegate = activityContext.accessibilityDelegate
        // Lower pages are the cards on top.
        isChildrenDrawingOrderEnabled = true
        // A card that is lifted away moves over the edge of the stack while it fades. Each widget
        // rounds its own corners.
        clipChildren = false
    }

    /** The first card has to be drawn, and has to receive touches, above the ones behind it. */
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int =
        childCount - 1 - drawingPosition

    fun bindStack(info: WidgetStackInfo, itemInflater: ItemInflater<*>) {
        this.stackInfo?.removeListener(this)
        this.stackInfo = info
        this.itemInflater = itemInflater

        removeAllViews()
        childViews.clear()

        val widgets = info.getWidgets().toList()
        for (wInfo in widgets) {
            val hostView = itemInflater.inflateAppWidgetView(wInfo)
            if (hostView != null) {
                childViews.add(hostView)
                addView(hostView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                prepareChildView(hostView)
            } else {
                info.removeWidget(wInfo)
            }
        }

        currentPage = max(0, min(info.currentIndex, childViews.size - 1))
        val extent = pageExtent()
        currentScroll = if (extent > 0f) currentPage * extent else 0f
        updateViewsForScroll(currentScroll)
        invalidate()

        if (childViews.isEmpty()) {
            visibility = GONE
            post {
                if (stackInfo === info && childViews.isEmpty()) {
                    (activityContext as? Launcher)?.removeItem(
                        this, info, true, "Empty widget stack removed")
                }
            }
        }
    }

    private fun prepareChildView(child: View) {
        child.animate().cancel()
        if (child is NavigableAppWidgetHostView) {
            child.setScaleToFit(1f)
            child.reorderBounceScale = 1f
            for (index in 0 until MultiTranslateDelegate.COUNT) {
                child.translateDelegate.setTranslation(index, 0f, 0f)
            }
        }
        child.translationX = 0f
        child.translationY = 0f
        child.scaleX = 1f
        child.scaleY = 1f
        child.rotation = 0f
        child.setOnLongClickListener {
            // Forward long clicks to the stack view so Launcher popup menu triggers
            performLongClick()
        }
    }

    fun getActiveWidgetInfo(): LauncherAppWidgetInfo? {
        return getActiveWidgetView()?.tag as? LauncherAppWidgetInfo
    }

    fun getActiveWidgetView(): View? = childViews.getOrNull(currentPage)

    fun findWidgetView(appWidgetId: Int): LauncherAppWidgetHostView? =
        childViews.firstOrNull {
            (it.tag as? LauncherAppWidgetInfo)?.appWidgetId == appWidgetId
        } as? LauncherAppWidgetHostView

    fun addWidgetView(info: LauncherAppWidgetInfo, view: View) {
        val stack = stackInfo ?: return
        val providerInfo = resolveProviderInfo(info, view)
        if (!WidgetStackInfo.canFitInSize(info, stack.spanX, stack.spanY, providerInfo)) return
        if (stack.spanX > 0 && stack.spanY > 0) {
            info.spanX = stack.spanX
            info.spanY = stack.spanY
        }
        if (!stack.getWidgets().contains(info)) {
            if (!stack.add(info, providerInfo)) return
        }
        val previousView = childViews.firstOrNull { it.tag == info }
        if (previousView == view) return
        val replacing = previousView != null
        previousView?.let {
            removeView(it)
            childViews.remove(it)
        }
        (view.parent as? ViewGroup)?.removeView(view)
        val index = stack.getWidgets().indexOf(info).coerceAtMost(childViews.size)
        childViews.add(index, view)
        addView(view, index, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        prepareChildView(view)
        if (view is LauncherAppWidgetHostView) {
            view.updateSizeRanges(info.spanX, info.spanY)
        }
        visibility = VISIBLE
        snapToPage(if (replacing) currentPage else index, !replacing)
    }

    private fun resolveProviderInfo(
        info: LauncherAppWidgetInfo,
        view: View?,
    ): LauncherAppWidgetProviderInfo? {
        val fromView = (view as? LauncherAppWidgetHostView)?.appWidgetInfo as? LauncherAppWidgetProviderInfo
        if (fromView != null) return fromView
        return WidgetManagerHelper(context).getLauncherAppWidgetInfo(info.appWidgetId, info.targetComponent)
    }

    fun reorderWidget(fromIndex: Int, toIndex: Int) {
        val stack = stackInfo ?: return
        if (!stack.moveWidget(fromIndex, toIndex)) return
        val launcher = activityContext as? Launcher ?: return
        stack.getWidgets().forEach { launcher.modelWriter.updateItemInDatabase(it) }
        launcher.modelWriter.updateItemInDatabase(stack)
    }

    fun computeResizeBounds(context: Context): StackResizeBounds {
        val stack = stackInfo ?: return StackResizeBounds(1, 1, 1, 1, false, false)
        val currentX = max(1, stack.spanX)
        val currentY = max(1, stack.spanY)
        val idp = Launcher.getLauncher(context).deviceProfile.inv
        var minX = 1
        var maxX = max(currentX, idp.numColumns)
        var minY = 1
        var maxY = max(currentY, idp.numRows)
        var canH = true
        var canV = true

        val widgetHelper = WidgetManagerHelper(context)
        for (widgetInfo in stack.getWidgets()) {
            val view = childViews.firstOrNull { it.tag === widgetInfo }
            val provider =
                (view as? LauncherAppWidgetHostView)?.appWidgetInfo as? LauncherAppWidgetProviderInfo
                    ?: widgetHelper.getLauncherAppWidgetInfo(
                        widgetInfo.appWidgetId,
                        widgetInfo.targetComponent,
                    )
            if (provider == null) {
                canH = false
                canV = false
                break
            }
            if ((provider.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL) == 0) {
                canH = false
            } else {
                minX = max(minX, max(1, provider.minSpanX))
                if (provider.maxSpanX > 0) {
                    maxX = min(maxX, provider.maxSpanX)
                }
            }
            if ((provider.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL) == 0) {
                canV = false
            } else {
                minY = max(minY, max(1, provider.minSpanY))
                if (provider.maxSpanY > 0) {
                    maxY = min(maxY, provider.maxSpanY)
                }
            }
        }

        if (!canH || minX > maxX) {
            minX = currentX
            maxX = currentX
            canH = false
        } else {
            minX = min(minX, currentX)
            maxX = max(maxX, currentX)
            canH = maxX > minX
        }

        if (!canV || minY > maxY) {
            minY = currentY
            maxY = currentY
            canV = false
        } else {
            minY = min(minY, currentY)
            maxY = max(maxY, currentY)
            canV = maxY > minY
        }

        return StackResizeBounds(
            minSpanX = minX,
            maxSpanX = maxX,
            minSpanY = minY,
            maxSpanY = maxY,
            canResizeHorizontal = canH,
            canResizeVertical = canV,
        )
    }

    fun onStackResized(newSpanX: Int, newSpanY: Int, committed: Boolean) {
        val stack = stackInfo ?: return
        snapAnimator?.cancel()
        snapAnimator = null
        isSwiping = false
        val extent = pageExtent()
        currentScroll = if (extent > 0f) currentPage * extent else 0f
        updateViewsForScroll(currentScroll)
        childViews.forEach { child ->
            if (child is LauncherAppWidgetHostView) {
                child.updateSizeRanges(newSpanX, newSpanY)
            }
        }
        if (committed) {
            stack.resize(newSpanX, newSpanY)
            val launcher = activityContext as? Launcher
            if (launcher != null) {
                launcher.modelWriter.updateItemInDatabase(stack)
                stack.getWidgets().forEach { launcher.modelWriter.updateItemInDatabase(it) }
            }
            requestLayout()
        }
    }

    data class StackResizeBounds(
        val minSpanX: Int,
        val maxSpanX: Int,
        val minSpanY: Int,
        val maxSpanY: Int,
        val canResizeHorizontal: Boolean,
        val canResizeVertical: Boolean,
    )

    fun removeCurrentWidget(deleteFromDb: Boolean) {
        getActiveWidgetInfo()?.let { removeWidget(it, deleteFromDb) }
    }

    fun removeWidget(info: LauncherAppWidgetInfo, deleteFromDb: Boolean) {
        val stack = stackInfo ?: return
        if (!stack.getWidgets().contains(info)) return
        val currentView = childViews.firstOrNull { it.tag == info }
        val launcher = activityContext as? Launcher ?: return
        snapAnimator?.cancel()

        if (stack.getWidgets().size <= 1) {
            // Removing the last widget removes the entire stack
            launcher.removeItem(this, stack, deleteFromDb, "User removed last widget from stack")
            return
        }

        // Remove active widget from stack
        if (currentView != null) {
            removeView(currentView)
            childViews.remove(currentView)
        }
        stack.removeWidget(info)

        if (deleteFromDb) {
            launcher.modelWriter.deleteWidgetInfo(
                info,
                launcher.appWidgetHolder,
                "User removed widget from stack"
            )
            stack.getWidgets().forEach { launcher.modelWriter.updateItemInDatabase(it) }
            launcher.modelWriter.updateItemInDatabase(stack)
        }

        currentPage = stack.currentIndex
        val extent = pageExtent()
        currentScroll = if (extent > 0f) currentPage * extent else 0f
        snapToPage(currentPage, false)
    }

    fun setVerticalSwipe(vertical: Boolean) {
        val stack = stackInfo ?: return
        if (stack.isVerticalSwipe == vertical) return
        stack.isVerticalSwipe = vertical
        (activityContext as? Launcher)?.modelWriter?.updateItemInDatabase(stack)
        if (childViews.size > 1) {
            showPageIndicator()
            schedulePageIndicatorDim()
        }
    }

    override fun onWidgetAdded(info: LauncherAppWidgetInfo) {
        post {
            val extent = pageExtent()
            currentScroll = if (extent > 0f) currentPage * extent else 0f
            updateViewsForScroll(currentScroll)
            invalidate()
        }
    }

    override fun onWidgetRemoved(info: LauncherAppWidgetInfo) {
        post {
            currentPage = max(0, min(currentPage, childViews.size - 1))
            val extent = pageExtent()
            currentScroll = if (extent > 0f) currentPage * extent else 0f
            updateViewsForScroll(currentScroll)
            invalidate()
        }
    }

    override fun onSwipeOrientationChanged(isVertical: Boolean) {
        snapAnimator?.cancel()
        isSwiping = false
        childViews.forEach { child ->
            child.translationX = 0f
            child.translationY = 0f
        }
        val extent = (if (isVertical) height else width).toFloat()
        currentScroll = if (extent > 0f) currentPage * extent else 0f
        updateViewsForScroll(currentScroll)
        invalidate()
    }

    override fun onCurrentIndexChanged(index: Int) {
        val launcher = activityContext as? Launcher
        stackInfo?.let { launcher?.modelWriter?.updateItemInDatabase(it) }
        if (index != currentPage && index in 0 until childViews.size) {
            snapToPage(index, true)
        }
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
    }

    override fun onStackReordered(fromIndex: Int, toIndex: Int) {
        val stack = stackInfo ?: return
        snapAnimator?.cancel()
        val orderedInfos = stack.getWidgets()
        val reorderedViews = mutableListOf<View>()
        for (wInfo in orderedInfos) {
            childViews.firstOrNull { it.tag === wInfo }?.let { reorderedViews.add(it) }
        }
        if (reorderedViews.size != childViews.size) return

        removeAllViews()
        childViews.clear()
        childViews.addAll(reorderedViews)
        for (view in childViews) {
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            prepareChildView(view)
        }
        currentPage = stack.currentIndex.coerceIn(0, max(0, childViews.size - 1))
        val extent = pageExtent()
        currentScroll = if (extent > 0f) currentPage * extent else 0f
        updateViewsForScroll(currentScroll)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val holder = activityContext.appWidgetHolder
        if (holder != null) {
            childViews.toList().forEach { child ->
                val info = child.tag as? LauncherAppWidgetInfo ?: return@forEach
                if (child is LauncherAppWidgetHostView && !info.isCustomWidget) {
                    val attached = holder.attachViewToHostAndGetAttachedView(child)
                    itemInflater?.prepareAppWidget(attached, info)
                    if (attached !== child) addWidgetView(info, attached)
                }
            }
        }
        updateWidgetSizes()
        stackInfo?.addListener(this)
    }

    fun updateWidgetSizes() {
        childViews.forEach { child ->
            val info = child.tag as? LauncherAppWidgetInfo ?: return@forEach
            if (child is LauncherAppWidgetHostView) {
                child.updateSizeRanges(info.spanX, info.spanY)
            }
        }
    }

    fun updateWidgetStates(updates: Set<ItemInfo>) {
        childViews.toList().forEach { child ->
            if (child is PendingAppWidgetHostView && child.tag in updates) {
                child.applyState()
                child.postProviderAvailabilityCheck()
            }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = childViews.size > 1
        if (currentPage > 0) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        if (currentPage < childViews.lastIndex) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val targetPage = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> currentPage + 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> currentPage - 1
            else -> return super.performAccessibilityAction(action, arguments)
        }
        if (targetPage !in childViews.indices) return false
        snapToPage(targetPage, true)
        return true
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (childViews.size > 1) {
            parent?.requestDisallowInterceptTouchEvent(disallowIntercept || isSwiping)
        } else {
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
    }

    override fun onDetachedFromWindow() {
        snapAnimator?.cancel()
        snapAnimator = null
        removeCallbacks(dimPageIndicator)
        pageIndicatorFadeAnimator?.cancel()
        pageIndicatorFadeAnimator = null
        velocityTracker?.recycle()
        velocityTracker = null
        isSwiping = false
        currentScroll = currentPage * pageExtent()
        updateViewsForScroll(currentScroll)
        stackInfo?.removeListener(this)
        super.onDetachedFromWindow()
    }

    private fun showPageIndicator() {
        removeCallbacks(dimPageIndicator)
        if (pageIndicatorAlpha >= 0.99f) {
            pageIndicatorFadeAnimator?.cancel()
            pageIndicatorFadeAnimator = null
            pageIndicatorAlpha = 1f
            invalidate()
            return
        }
        pageIndicatorFadeAnimator?.cancel()
        pageIndicatorFadeAnimator =
            ValueAnimator.ofFloat(pageIndicatorAlpha, 1f).apply {
                duration = PAGE_INDICATOR_SHOW_DURATION_MS
                addUpdateListener {
                    pageIndicatorAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    private fun schedulePageIndicatorDim() {
        removeCallbacks(dimPageIndicator)
        if (isAttachedToWindow) {
            postDelayed(dimPageIndicator, PAGE_INDICATOR_DIM_DELAY_MS)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val childWidthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)

        for (i in 0 until childCount) {
            getChildAt(i).measure(childWidthSpec, childHeightSpec)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        for (i in 0 until childCount) {
            getChildAt(i).layout(0, 0, width, height)
        }
        if (changed) {
            snapAnimator?.cancel()
            snapAnimator = null
            isSwiping = false
        }
        if (!isSwiping && snapAnimator?.isRunning != true) {
            currentScroll = currentPage * pageExtent()
        }
        updateViewsForScroll(currentScroll)
    }

    private fun updateViewsForScroll(scroll: Float) {
        val extent = pageExtent()
        if (extent <= 0f) return
        val maxScroll = ((childViews.size - 1) * extent).coerceAtLeast(0f)
        val effectiveScroll = if (!isSwiping && snapAnimator?.isRunning != true) {
            scroll.coerceIn(0f, maxScroll)
        } else {
            scroll
        }
        val vertical = isVerticalSwipe
        val moving = isSwiping || snapAnimator?.isRunning == true
        val peek = CARD_PEEK_DP * density

        for (i in childViews.indices) {
            val child = childViews[i]
            // 0: in front, below 0: lifted away, above 0: waiting behind the front card
            val depth = i - effectiveScroll / extent
            if (abs(depth) >= CARD_VISIBLE_RANGE) {
                child.visibility = INVISIBLE
                child.setLayerType(LAYER_TYPE_NONE, null)
                continue
            }
            val offset = if (depth < 0f) depth * extent * CARD_LIFT else depth * peek
            val scale = if (depth < 0f) 1f + .12f * depth else 1f - .16f * depth
            child.translationX = if (vertical) 0f else offset
            child.translationY = if (vertical) offset else 0f
            child.scaleX = scale
            child.scaleY = scale
            child.alpha =
                1f - if (depth < 0f) smoothStep(-depth, .35f, .95f) else smoothStep(depth, .45f, .98f)
            child.visibility = VISIBLE
            child.setLayerType(if (moving) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null)
        }
    }

    private fun smoothStep(value: Float, from: Float, to: Float): Float {
        val x = ((value - from) / (to - from)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (childViews.size <= 1) {
            return super.dispatchTouchEvent(ev)
        }

        val vertical = isVerticalSwipe
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchPos = if (vertical) ev.y else ev.x
                val wasAnimating = snapAnimator?.isRunning == true
                snapAnimator?.cancel()
                isSwiping = wasAnimating
                if (isSwiping) {
                    // Count from the card that is on top right now, so quick flicks add up.
                    val extent = pageExtent()
                    if (extent > 0f) {
                        currentPage =
                            (currentScroll / extent).roundToInt().coerceIn(0, childViews.lastIndex)
                    }
                    showPageIndicator()
                }
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                // Disallow parent page/drawer interception until axis is determined
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!isSwiping) {
                    if (vertical) {
                        if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }

        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            velocityTracker?.recycle()
            velocityTracker = null
            if (snapAnimator?.isRunning != true && pageIndicatorAlpha > PAGE_INDICATOR_IDLE_ALPHA) {
                schedulePageIndicatorDim()
            }
        }
        // If child widget didn't consume ACTION_DOWN, consume it so we continue to receive MOVE events
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !handled) {
            return true
        }
        return handled
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (childViews.size <= 1) {
            return false
        }

        val vertical = isVerticalSwipe
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchPos = if (vertical) ev.y else ev.x
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                velocityTracker?.addMovement(ev)
                val primaryDelta = if (vertical) dy else dx
                val crossDelta = if (vertical) dx else dy
                if (!isSwiping && abs(primaryDelta) > touchSlop && abs(primaryDelta) > abs(crossDelta)) {
                    val canScrollNext = primaryDelta < 0 && currentPage < childViews.size - 1
                    val canScrollPrev = primaryDelta > 0 && currentPage > 0
                    if (canScrollNext || canScrollPrev) {
                        isSwiping = true
                        showPageIndicator()
                        lastTouchPos = if (vertical) ev.y else ev.x
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    } else {
                        // At stack edge: allow workspace page / drawer / shade to intercept
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isSwiping = false
            }
        }
        return isSwiping
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (childViews.size <= 1) {
            return super.onTouchEvent(ev)
        }

        velocityTracker?.addMovement(ev)
        val vertical = isVerticalSwipe

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastTouchPos = if (vertical) ev.y else ev.x
                snapAnimator?.cancel()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                val primaryDelta = if (vertical) dy else dx
                val crossDelta = if (vertical) dx else dy
                val pos = if (vertical) ev.y else ev.x
                if (!isSwiping && abs(primaryDelta) > touchSlop && abs(primaryDelta) > abs(crossDelta)) {
                    val canScrollNext = primaryDelta < 0 && currentPage < childViews.size - 1
                    val canScrollPrev = primaryDelta > 0 && currentPage > 0
                    if (canScrollNext || canScrollPrev) {
                        isSwiping = true
                        showPageIndicator()
                        lastTouchPos = pos
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                if (isSwiping) {
                    val delta = lastTouchPos - pos
                    lastTouchPos = pos
                    val extent = pageExtent()
                    val maxScroll = ((childViews.size - 1) * extent).coerceAtLeast(0f)
                    val dampedDelta = if ((currentScroll <= 0f && delta < 0f) || (currentScroll >= maxScroll && delta > 0f)) {
                        delta * 0.3f
                    } else {
                        delta
                    }
                    currentScroll += dampedDelta
                    updateViewsForScroll(currentScroll)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isSwiping) {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val velocity =
                        (if (vertical) velocityTracker?.yVelocity else velocityTracker?.xVelocity)
                            ?: 0f
                    val extent = pageExtent()
                    val progress = if (extent > 0f) currentScroll / extent else currentPage.toFloat()

                    val deltaProgress = progress - currentPage
                    val targetPage = when {
                        ev.actionMasked == MotionEvent.ACTION_CANCEL -> currentPage
                        velocity < -500f -> currentPage + 1
                        velocity > 500f -> currentPage - 1
                        deltaProgress > 0.20f -> currentPage + kotlin.math.ceil(deltaProgress).toInt()
                        deltaProgress < -0.20f -> currentPage + kotlin.math.floor(deltaProgress).toInt()
                        else -> currentPage
                    }.coerceIn(0, childViews.size - 1)

                    if (targetPage != currentPage) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    isSwiping = false
                    snapToPage(targetPage, animated = true, velocity = velocity)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    return true
                }
                isSwiping = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return super.onTouchEvent(ev)
    }

    fun snapToPage(targetPage: Int, animated: Boolean = true, velocity: Float = 0f) {
        snapAnimator?.cancel()
        val clampedPage = targetPage.coerceIn(0, max(0, childViews.size - 1))
        val extent = pageExtent()

        if (!animated || extent <= 0f) {
            currentPage = clampedPage
            currentScroll = clampedPage * extent
            stackInfo?.currentIndex = currentPage
            updateViewsForScroll(currentScroll)
            invalidate()
            return
        }

        if (childViews.size > 1) {
            showPageIndicator()
        }
        val targetScroll = clampedPage * extent
        val startScroll = currentScroll
        val distance = abs(targetScroll - startScroll)

        if (distance < 1f) {
            currentPage = clampedPage
            currentScroll = targetScroll
            stackInfo?.currentIndex = currentPage
            updateViewsForScroll(currentScroll)
            invalidate()
            schedulePageIndicatorDim()
            return
        }

        snapAnimator =
            SpringAnimation(FloatValueHolder(startScroll)).apply {
                spring =
                    SpringForce(targetScroll)
                        .setStiffness(CARD_STIFFNESS)
                        .setDampingRatio(CARD_DAMPING)
                // The cards follow the finger, which moves against the scroll direction.
                setStartVelocity(-velocity)
                setMinimumVisibleChange(.5f)
                addUpdateListener { _, value, _ ->
                    currentScroll = value
                    updateViewsForScroll(value)
                    invalidate()
                }
                addEndListener { animation, canceled, _, _ ->
                    if (canceled || snapAnimator !== animation) return@addEndListener
                    snapAnimator = null
                    currentPage = clampedPage
                    currentScroll = targetScroll
                    stackInfo?.currentIndex = currentPage
                    updateViewsForScroll(currentScroll)
                    invalidate()
                    schedulePageIndicatorDim()
                }
                start()
            }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val count = childViews.size
        val extent = pageExtent()
        if (count <= 1 || pageIndicatorAlpha <= 0.01f || extent <= 0f) return

        val radius = DOT_RADIUS_DP * density
        val spacing = DOT_SPACING_DP * density
        val stretch = DOT_STRETCH_DP * density
        val progress = (currentScroll / extent).coerceIn(0f, (count - 1).toFloat())
        val cross = (if (isVerticalSwipe) width else height) - DOT_INSET_DP * density
        val start = (extent - (count - 1) * spacing) / 2f

        for (i in 0 until count) {
            val active = (1f - abs(progress - i)).coerceAtLeast(0f)
            val half = radius + stretch * active / 2f
            val center = start + i * spacing
            dotShadowPaint.alpha = (70 * pageIndicatorAlpha).toInt()
            drawDot(canvas, center, half + density, cross, radius + density, dotShadowPaint)
            dotPaint.alpha = ((120 + 135 * active) * pageIndicatorAlpha).toInt()
            drawDot(canvas, center, half, cross, radius, dotPaint)
        }
    }

    private fun drawDot(
        canvas: Canvas,
        center: Float,
        half: Float,
        cross: Float,
        radius: Float,
        paint: Paint,
    ) {
        if (isVerticalSwipe) {
            canvas.drawRoundRect(
                cross - radius, center - half, cross + radius, center + half, radius, radius, paint)
        } else {
            canvas.drawRoundRect(
                center - half, cross - radius, center + half, cross + radius, radius, radius, paint)
        }
    }

    override fun getWorkspaceVisualDragBounds(bounds: Rect) {
        bounds.set(0, 0, (measuredWidth * scaleToFit).toInt(), (measuredHeight * scaleToFit).toInt())
    }

    override fun getViewType(): Int = DraggableView.DRAGGABLE_WIDGET

    override fun getTranslateDelegate(): MultiTranslateDelegate = translateDelegate

    override fun setReorderBounceScale(scale: Float) {
        reorderBounceScale = scale
        updateScale()
    }

    override fun getReorderBounceScale(): Float = reorderBounceScale

    fun getScaleToFit(): Float = scaleToFit

    fun setScaleToFit(scale: Float) {
        scaleToFit = scale
        updateScale()
    }

    private fun updateScale() {
        scaleX = scaleToFit * reorderBounceScale
        scaleY = scaleToFit * reorderBounceScale
    }

    override fun getPoppableType(): PoppableType = PoppableType.WIDGET

    companion object {
        private const val CARD_VISIBLE_RANGE = .995f
        private const val CARD_LIFT = .82f
        private const val CARD_PEEK_DP = 17f
        private const val CARD_STIFFNESS = 210f
        private const val CARD_DAMPING = .8f

        private const val DOT_RADIUS_DP = 2.25f
        private const val DOT_SPACING_DP = 12f
        private const val DOT_STRETCH_DP = 8f
        private const val DOT_INSET_DP = 10f

        private const val PAGE_INDICATOR_IDLE_ALPHA = 0f
        private const val PAGE_INDICATOR_DIM_DELAY_MS = 1_000L
        private const val PAGE_INDICATOR_SHOW_DURATION_MS = 120L
        private const val PAGE_INDICATOR_FADE_DURATION_MS = 220L

        @JvmStatic
        fun inflate(
            context: Context,
            parent: ViewGroup?,
            info: WidgetStackInfo,
            itemInflater: ItemInflater<*>,
        ): WidgetStackView {
            val view = WidgetStackView(context)
            view.tag = info
            view.bindStack(info, itemInflater)
            return view
        }
    }
}
