// SPDX-License-Identifier: Apache-2.0

package com.github.damontecres.wholphin.ui.util

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs

object NoOpBringIntoViewSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float = 0f
}

suspend fun animateFocusScrollDelta(
    scrollableState: ScrollableState,
    deltaPx: Float,
    durationMs: Int,
    linear: Boolean = false,
) {
    if (abs(deltaPx) < 1f) return
    scrollableState.scroll {
        val anim = Animatable(0f)
        var lastValue = 0f
        anim.animateTo(
            targetValue = deltaPx,
            animationSpec =
                tween(
                    durationMillis = durationMs.coerceIn(25, 1200),
                    easing = if (linear) LinearEasing else LinearOutSlowInEasing,
                ),
        ) {
            val step = value - lastValue
            lastValue = value
            if (step != 0f) {
                scrollBy(step)
            }
        }
    }
}

/**
 * Continuously scrolls [scrollableState] while a directional key is held,
 * invoking [onStep] each frame with the consumed scroll delta in pixels.
 */
suspend fun runSmoothHoldCruise(
    scrollableState: ScrollableState,
    direction: Int,
    stridePx: () -> Float,
    durationMs: () -> Int,
    onStep: (consumedPx: Float) -> Unit,
): Nothing {
    var lastNanos = 0L
    var currentSpeed = 0f
    while (true) {
        val nowNanos = withFrameNanos { it }
        val dt =
            if (lastNanos == 0L) {
                0.016f
            } else {
                ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            }
        lastNanos = nowNanos

        val stride = stridePx().coerceAtLeast(80f)
        val durationSec = durationMs().coerceIn(25, 1200) / 1000f
        val targetSpeed = direction * (stride / durationSec)
        currentSpeed += (targetSpeed - currentSpeed) * (dt * 12f).coerceAtMost(1f)
        val consumed = scrollableState.scrollBy(currentSpeed * dt)
        onStep(consumed)
    }
}
