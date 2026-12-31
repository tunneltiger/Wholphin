package com.github.damontecres.wholphin.ui.cards

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Slides the [content] up/down as the card is [focused] or not
 *
 * This is used for the card's title, moving it down when focused as the card itself scales up
 */
@Composable
fun SlidingCardText(
    focused: Boolean,
    modifier: Modifier = Modifier,
    spaceBetweenFocused: Dp = 4.dp,
    spaceBetweenUnfocused: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val focusedOffsetPx = with(density) { (spaceBetweenUnfocused - spaceBetweenFocused).toPx() }
    val translationYPx by animateFloatAsState(
        targetValue = if (focused) focusedOffsetPx else 0f,
        label = "spaceBetween",
    )
    Column(
        verticalArrangement = Arrangement.spacedBy(0.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(bottom = spaceBetweenUnfocused + spaceBetweenFocused)
                .graphicsLayer {
                    translationY = translationYPx
                },
        content = content,
    )
}
