/*
 * Copyright 2025-2026 AxionOS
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
package com.android.launcher3.settings.compose

import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.launcher3.LauncherPrefsExt
import com.android.launcher3.R
import com.android.launcher3.icons.BitmapRenderer
import com.android.quickstep.util.ScreenOffEffectView
import kotlinx.coroutines.delay

private val SLEEP_STYLES = listOf(
    "suction" to R.string.sleep_animation_style_suction,
    "burn" to R.string.sleep_animation_style_burn,
    "pulse" to R.string.sleep_animation_style_pulse,
    "shatter" to R.string.sleep_animation_style_shatter,
    "neon" to R.string.sleep_animation_style_neon,
    "halftone" to R.string.sleep_animation_style_halftone,
    "flash" to R.string.sleep_animation_style_flash,
    "thermal" to R.string.sleep_animation_style_thermal,
    "peel" to R.string.sleep_animation_style_peel,
    "ripple" to R.string.sleep_animation_style_ripple,
)

private const val PAUSE_BEFORE_MS = 700L
private const val PAUSE_BLACK_MS = 500L

/** The styles on the own home screen: swipe to the next one, the one in the middle is used. */
@Composable
internal fun SleepAnimationScreen() {
    val enabled = rememberLauncherPreference(LauncherPrefsExt.SLEEP_GESTURE_ANIMATION)
    PreferenceGroup {
        item {
            BooleanPreference(
                item = LauncherPrefsExt.SLEEP_GESTURE_ANIMATION,
                titleRes = R.string.sleep_animation_switch_title,
            )
        }
    }
    if (enabled.value) SleepAnimationPager()
}

@Composable
private fun SleepAnimationPager() {
    val style = rememberLauncherPreference(LauncherPrefsExt.SLEEP_GESTURE_ANIMATION_STYLE)
    val spec = rememberLauncherPreviewSpec(LocalContext.current)
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val height = 440.dp
    val width = height * spec.aspectRatio
    val cardWidthPx = with(LocalDensity.current) { width.toPx() }
    val scale = cardWidthPx / with(LocalDensity.current) { screenWidth.toPx() }
    val shape = RoundedCornerShape(spec.cornerRadius)
    var picture by remember { mutableStateOf<Bitmap?>(null) }

    val home = picture
    if (home == null) {
        // The real home screen, until there is a picture of it for the animations.
        Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
            LauncherRenderPreview(
                key = "sleep",
                cornerRadius = spec.cornerRadius,
                modifier = Modifier
                    .width(width)
                    .height(height)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                onReady = { view -> picture = pictureOf(view) },
            )
        }
        return
    }

    val pager = rememberPagerState(
        initialPage = SLEEP_STYLES.indexOfFirst { it.first == style.value }.coerceAtLeast(0),
    ) { SLEEP_STYLES.size }
    LaunchedEffect(pager.settledPage) {
        val chosen = SLEEP_STYLES[pager.settledPage].first
        if (style.value != chosen) style.onChange(chosen)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().height(height),
            key = { SLEEP_STYLES[it].first },
        ) { page ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SleepAnimationCard(
                    picture = home,
                    style = SLEEP_STYLES[page].first,
                    scale = scale,
                    playing = pager.settledPage == page && !pager.isScrollInProgress,
                    modifier = Modifier.width(width).height(height).clip(shape),
                )
            }
        }
        Text(
            text = stringResource(SLEEP_STYLES[pager.currentPage].second),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(SLEEP_STYLES.size) { i ->
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (i == pager.currentPage) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant,
                        ),
                )
            }
        }
        Text(
            text = stringResource(R.string.sleep_animation_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SleepAnimationCard(
    picture: Bitmap,
    style: String,
    scale: Float,
    playing: Boolean,
    modifier: Modifier,
) {
    var effect by remember { mutableStateOf<ScreenOffEffectView?>(null) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(effect, playing, taps) {
        val view = effect ?: return@LaunchedEffect
        view.setProgress(0f)
        if (!playing) return@LaunchedEffect
        // Real speed, so that the choice looks like the real thing.
        val time = ScreenOffEffectView.durationFor(ScreenOffEffectView.styleFromPref(style)) * 1e6f
        while (true) {
            delay(PAUSE_BEFORE_MS)
            val start = withFrameNanos { it }
            var progress = 0f
            while (progress < 1f) {
                progress = withFrameNanos { ((it - start) / time).coerceAtMost(1f) }
                view.setProgress(progress)
            }
            delay(PAUSE_BLACK_MS)
            view.setProgress(0f)
        }
    }
    AndroidView(
        factory = { context ->
            val view = ScreenOffEffectView(
                context, picture, ScreenOffEffectView.styleFromPref(style), scale,
            )
            view.setTapInView(0.5f, 0.6f)
            effect = view
            FrameLayout(context).apply {
                clipChildren = true
                addView(view)
            }
        },
        modifier = modifier
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { taps++ },
    )
}

private fun pictureOf(view: View): Bitmap? {
    if (view.width <= 0 || view.height <= 0) return null
    return BitmapRenderer.createHardwareBitmap(view.width, view.height) { view.draw(it) }
}
