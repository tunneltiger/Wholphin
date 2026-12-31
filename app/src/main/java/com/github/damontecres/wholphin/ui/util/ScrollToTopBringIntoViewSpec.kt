package com.github.damontecres.wholphin.ui.util

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.BringIntoViewSpec

fun smoothFocusScrollAnimationSpec(durationMs: Int = 175): AnimationSpec<Float> =
    tween(
        durationMillis = durationMs.coerceIn(100, 500),
        easing = LinearOutSlowInEasing,
    )

class ScrollToTopBringIntoViewSpec(
    val spaceAbovePx: Float = 100f,
    private val enabledProvider: () -> Boolean = { false },
    private val durationMsProvider: () -> Int = { 175 },
) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float>
        get() =
            if (enabledProvider()) {
                smoothFocusScrollAnimationSpec(durationMsProvider())
            } else {
                super.scrollAnimationSpec
            }

    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float = offset - spaceAbovePx
}

class HorizontalPivotBringIntoViewSpec(
    val leadingOffsetPx: Float = 0f,
    private val durationMsProvider: () -> Int = { 175 },
) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float>
        get() = smoothFocusScrollAnimationSpec(durationMsProvider())

    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float {
        if (containerSize <= 0f || size >= containerSize) return 0f
        val pivotOffset = (containerSize * 0.14f).coerceAtLeast(leadingOffsetPx)
        val targetOffset = pivotOffset.coerceIn(0f, (containerSize - size).coerceAtLeast(0f))
        return offset - targetOffset
    }
}
