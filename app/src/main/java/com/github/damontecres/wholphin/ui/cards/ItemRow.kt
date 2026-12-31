// SPDX-License-Identifier: Apache-2.0

package com.github.damontecres.wholphin.ui.cards

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.github.damontecres.wholphin.ui.util.runSmoothHoldCruise
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.rememberInt
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.ui.util.LocalInterfaceCustomization
import com.github.damontecres.wholphin.ui.util.NoOpBringIntoViewSpec
import com.github.damontecres.wholphin.ui.util.animateFocusScrollDelta
import kotlinx.coroutines.delay
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun <T> ItemRow(
    title: String,
    items: List<T?>,
    onClickItem: (Int, T) -> Unit,
    onLongClickItem: (Int, T) -> Unit,
    modifier: Modifier = Modifier,
    cardContent: @Composable (
        index: Int,
        item: T?,
        modifier: Modifier,
        onClick: () -> Unit,
        onLongClick: () -> Unit,
    ) -> Unit,
    showViewMore: Boolean = false,
    viewMoreCardContent: @Composable (modifier: Modifier) -> Unit = {},
    horizontalPadding: Dp = 16.dp,
) {
    val state =
        rememberLazyListState(
            cacheWindow = LazyLayoutCacheWindow(aheadFraction = 1.2f, behindFraction = 0.5f),
        )
    val density = LocalDensity.current
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val uiCustomization = LocalInterfaceCustomization.current
    val leadingPaddingPx = remember(horizontalPadding, density) { with(density) { horizontalPadding.toPx() } }

    var focusedIndex by remember { mutableIntStateOf(-1) }
    var heldDirection by remember { mutableIntStateOf(0) }
    val itemRequesters = remember { mutableMapOf<Int, FocusRequester>() }

    val firstFocus = remember { FocusRequester() }
    val focusRequester = remember { FocusRequester() }
    var position by rememberInt()

    val currentOnClickItem by rememberUpdatedState(onClickItem)
    val currentOnLongClickItem by rememberUpdatedState(onLongClickItem)
    val currentFocusedIndex by rememberUpdatedState(focusedIndex)
    val currentDurationMs by rememberUpdatedState(uiCustomization.smoothFocusScrollDurationMs)
    val totalItemCount by rememberUpdatedState(items.size + if (showViewMore) 1 else 0)

    LaunchedEffect(uiCustomization.smoothFocusScrolling, heldDirection) {
        if (!uiCustomization.smoothFocusScrolling || heldDirection == 0) return@LaunchedEffect
        delay(160L)
        runSmoothHoldCruise(
            scrollableState = state,
            direction = heldDirection,
            stridePx = {
                val layoutInfo = state.layoutInfo
                val first = layoutInfo.visibleItemsInfo.firstOrNull()
                if (first != null) (first.size + layoutInfo.mainAxisItemSpacing).toFloat() else 0f
            },
            durationMs = { currentDurationMs },
        ) { consumed ->
            val layoutInfo = state.layoutInfo
            val visible = layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@runSmoothHoldCruise
            val viewportWidth = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).toFloat()
            val pivotTarget = (viewportWidth * 0.14f).coerceAtLeast(leadingPaddingPx)
            val cur = currentFocusedIndex
            val edgeIdx = (totalItemCount - 1).coerceAtLeast(0)
            val atEdge =
                (heldDirection > 0 && !state.canScrollForward) ||
                    (heldDirection < 0 && !state.canScrollBackward) ||
                    abs(consumed) < 0.5f
            val candidate =
                if (atEdge) {
                    if (heldDirection > 0) edgeIdx else 0
                } else {
                    visible.minByOrNull { item ->
                        val maxT = (viewportWidth - item.size - leadingPaddingPx).coerceAtLeast(0f)
                        abs(item.offset.toFloat() - pivotTarget.coerceIn(0f, maxT))
                    }?.index ?: cur
                }
            val forward = (heldDirection > 0 && candidate > cur) || (heldDirection < 0 && candidate < cur)
            if ((forward || atEdge) && candidate != cur) {
                itemRequesters[candidate]?.tryRequestFocus()
            }
        }
    }

    LaunchedEffect(uiCustomization.smoothFocusScrolling, focusedIndex, heldDirection) {
        if (!uiCustomization.smoothFocusScrolling || heldDirection != 0 || focusedIndex < 0) return@LaunchedEffect
        val layoutInfo = state.layoutInfo
        val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusedIndex }
        if (itemInfo != null) {
            val viewportWidth = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).toFloat()
            val pivotTarget = (viewportWidth * 0.14f).coerceAtLeast(leadingPaddingPx)
            val maxTarget = (viewportWidth - itemInfo.size - leadingPaddingPx).coerceAtLeast(0f)
            val targetOffset = pivotTarget.coerceIn(0f, maxTarget)
            val delta = itemInfo.offset.toFloat() - targetOffset
            animateFocusScrollDelta(state, delta, currentDurationMs, linear = false)
        } else {
            state.scrollToItem(focusedIndex)
        }
    }

    val bringIntoViewSpec =
        if (uiCustomization.smoothFocusScrolling) {
            NoOpBringIntoViewSpec
        } else {
            defaultBringIntoViewSpec
        }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            modifier
                .onPreviewKeyEvent { event ->
                    if (!uiCustomization.smoothFocusScrolling) return@onPreviewKeyEvent false
                    val isLeft = event.key == Key.DirectionLeft
                    val isRight = event.key == Key.DirectionRight
                    if (!isLeft && !isRight) return@onPreviewKeyEvent false

                    val dir = if (isRight) 1 else -1
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            if (event.nativeKeyEvent.repeatCount == 0) {
                                heldDirection = dir
                                false
                            } else {
                                if (heldDirection == 0) heldDirection = dir
                                true
                            }
                        }
                        KeyEventType.KeyUp -> {
                            heldDirection = 0
                            false
                        }
                        else -> false
                    }
                }.focusProperties {
                    onExit = {
                        heldDirection = 0
                        focusRequester.saveFocusedChild()
                    }
                    onEnter = {
                        if (focusRequester.restoreFocusedChild()) {
                            cancelFocusChange()
                        }
                    }
                },
    ) {
        ItemRowTitle(title)

        CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoViewSpec) {
            LazyRow(
                state = state,
                horizontalArrangement = Arrangement.spacedBy(horizontalPadding),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .focusGroup()
                        .focusRestorer(firstFocus)
                        .focusRequester(focusRequester),
            ) {
                itemsIndexed(
                    items = items,
                    key = { index, item -> (item as? BaseItem)?.id ?: index },
                ) { index, item ->
                    val itemRequester = remember(index) { FocusRequester() }
                    DisposableEffect(index, itemRequester) {
                        itemRequesters[index] = itemRequester
                        onDispose {
                            if (itemRequesters[index] === itemRequester) {
                                itemRequesters.remove(index)
                            }
                        }
                    }

                    val cardModifier =
                        remember(index, position, itemRequester) {
                            val base =
                                if (index == position) {
                                    Modifier.focusRequester(firstFocus).focusRequester(itemRequester)
                                } else {
                                    Modifier.focusRequester(itemRequester)
                                }
                            base.onFocusChanged { focusState ->
                                if (focusState.isFocused) {
                                    focusedIndex = index
                                } else if (focusedIndex == index) {
                                    focusedIndex = -1
                                }
                            }
                        }

                    val onClick =
                        remember(index, item) {
                            {
                                position = index
                                if (item != null) currentOnClickItem(index, item)
                            }
                        }

                    val onLongClick =
                        remember(index, item) {
                            {
                                position = index
                                if (item != null) currentOnLongClickItem(index, item)
                            }
                        }

                    cardContent.invoke(
                        index,
                        item,
                        cardModifier,
                        onClick,
                        onLongClick,
                    )
                }
                if (showViewMore) {
                    item {
                        val viewMoreIdx = items.size
                        val itemRequester = remember(viewMoreIdx) { FocusRequester() }
                        DisposableEffect(viewMoreIdx, itemRequester) {
                            itemRequesters[viewMoreIdx] = itemRequester
                            onDispose {
                                if (itemRequesters[viewMoreIdx] === itemRequester) {
                                    itemRequesters.remove(viewMoreIdx)
                                }
                            }
                        }

                        val cardModifier =
                            remember(viewMoreIdx, position, itemRequester) {
                                val base =
                                    if (position == viewMoreIdx) {
                                        Modifier.focusRequester(firstFocus).focusRequester(itemRequester)
                                    } else {
                                        Modifier.focusRequester(itemRequester)
                                    }
                                base.onFocusChanged { focusState ->
                                    if (focusState.isFocused) {
                                        focusedIndex = viewMoreIdx
                                    } else if (focusedIndex == viewMoreIdx) {
                                        focusedIndex = -1
                                    }
                                }
                            }
                        viewMoreCardContent.invoke(cardModifier)
                    }
                }
            }
        }
    }
}

@NonRestartableComposable
@Composable
fun ItemRowTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = modifier.padding(start = 16.dp),
    )
}
