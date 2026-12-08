package com.hyouka.quasarplayer.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive

/**
 * Rock-solid root-coordinate drag-to-reorder state for a [LazyColumn].
 *
 * Unlike local-coordinate drag detectors, tracking the pointer in root screen coordinates
 * avoids feedback jitter under frame drops (e.g. screen recording) and keeps dragging +
 * auto-scrolling smoothly even when the user's finger moves above the list (e.g. into a
 * search bar or header) or below the list.
 */
@Stable
class SmoothReorderState(
    val listState: LazyListState,
    private val onMoveState: State<(fromIndex: Int, toIndex: Int) -> Unit>,
    private val onDragEndState: State<() -> Unit>,
    private val edgeZonePx: Float,
    private val maxScrollPxPerFrame: Float
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set

    var fingerScreenY by mutableFloatStateOf(0f)
        private set

    var listTopInRoot by mutableFloatStateOf(0f)
        internal set

    var listBottomInRoot by mutableFloatStateOf(0f)
        internal set

    // Maps item key -> (topInRoot, heightPx) updated on layout
    private val itemBoundsInRoot = mutableMapOf<Any, Pair<Float, Float>>()

    val isDragging: Boolean
        get() = draggingKey != null

    /**
     * 0f when finger is outside the top auto-scroll zone, up to 1f when actively auto-scrolling up.
     */
    val topAutoScrollIntensity: Float
        get() {
            if (draggingKey == null || listBottomInRoot <= listTopInRoot) return 0f
            val topDist = fingerScreenY - listTopInRoot
            if (topDist >= edgeZonePx) return 0f
            return ((edgeZonePx - topDist) / edgeZonePx).coerceIn(0f, 1f)
        }

    /**
     * 0f when finger is outside the bottom auto-scroll zone, up to 1f when actively auto-scrolling down.
     */
    val bottomAutoScrollIntensity: Float
        get() {
            if (draggingKey == null || listBottomInRoot <= listTopInRoot) return 0f
            val bottomDist = listBottomInRoot - fingerScreenY
            if (bottomDist >= edgeZonePx) return 0f
            return ((edgeZonePx - bottomDist) / edgeZonePx).coerceIn(0f, 1f)
        }

    fun updateListBounds(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val top = coords.positionInRoot().y
        listTopInRoot = top
        listBottomInRoot = top + coords.size.height.toFloat()
    }

    fun updateItemBounds(key: Any, coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        val top = coords.positionInRoot().y
        itemBoundsInRoot[key] = top to coords.size.height.toFloat()
    }

    fun startDrag(key: Any, initialScreenY: Float) {
        draggingKey = key
        fingerScreenY = initialScreenY
    }

    fun updateDrag(currentScreenY: Float): Boolean {
        if (draggingKey == null) return false
        fingerScreenY = currentScreenY
        return checkAndPerformSwap()
    }

    fun endDrag() {
        if (draggingKey != null) {
            draggingKey = null
            onDragEndState.value.invoke()
        }
    }

    /**
     * Returns the visual vertical translation for [key] so the dragged item stays smoothly
     * centered under the user's finger, clamped gently to the visible list bounds.
     */
    fun getDragTranslationY(key: Any): Float {
        if (draggingKey != key) return 0f
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            ?: return 0f
        val slotTopInRoot = listTopInRoot + info.offset.toFloat()
        val slotCenterInRoot = slotTopInRoot + info.size / 2f
        val clampedFingerY = if (listBottomInRoot > listTopInRoot) {
            fingerScreenY.coerceIn(listTopInRoot + info.size * 0.25f, listBottomInRoot - info.size * 0.25f)
        } else {
            fingerScreenY
        }
        return clampedFingerY - slotCenterInRoot
    }

    /**
     * Computes smooth auto-scroll delta (px) for the current frame based on [fingerScreenY]
     * relative to the list's top and bottom edges. Continues scrolling even if the finger
     * moves above [listTopInRoot] (into a search bar/header) or below [listBottomInRoot].
     */
    fun computeAutoScrollDelta(): Float {
        if (draggingKey == null || listBottomInRoot <= listTopInRoot) return 0f
        val topDist = fingerScreenY - listTopInRoot
        val bottomDist = listBottomInRoot - fingerScreenY

        return when {
            topDist < edgeZonePx -> {
                // Smoothly ramps from 0 at edgeZonePx to maxScrollPxPerFrame at/above listTopInRoot
                val factor = ((edgeZonePx - topDist) / edgeZonePx).coerceIn(0f, 1.35f)
                -(maxScrollPxPerFrame * factor)
            }
            bottomDist < edgeZonePx -> {
                val factor = ((edgeZonePx - bottomDist) / edgeZonePx).coerceIn(0f, 1.35f)
                maxScrollPxPerFrame * factor
            }
            else -> 0f
        }
    }

    private fun performSwapPreservingScroll(fromIndex: Int, toIndex: Int): Boolean {
        val anchorIndex = listState.firstVisibleItemIndex
        val anchorOffset = listState.firstVisibleItemScrollOffset
        onMoveState.value.invoke(fromIndex, toIndex)
        if (fromIndex == anchorIndex || toIndex == anchorIndex || fromIndex == 0 || toIndex == 0) {
            listState.requestScrollToItem(anchorIndex, anchorOffset)
        }
        return true
    }

    /**
     * Checks whether the dragged item should swap with an adjacent visible item based on
     * [fingerScreenY] in root coordinates. Returns true if a swap occurred.
     */
    fun checkAndPerformSwap(): Boolean {
        val key = draggingKey ?: return false
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        if (visibleItems.size < 2) return false

        val currentItem = visibleItems.firstOrNull { it.key == key } ?: return false
        val currentIdx = currentItem.index

        // Target pointer Y relative to LazyColumn viewport top
        val pointerYInList = fingerScreenY - listTopInRoot

        // Check swapping upward with the item directly above
        val aboveItem = visibleItems.firstOrNull { it.index == currentIdx - 1 }
        if (aboveItem != null) {
            val aboveMidpoint = aboveItem.offset + aboveItem.size * 0.5f
            if (pointerYInList < aboveMidpoint) {
                return performSwapPreservingScroll(currentIdx, aboveItem.index)
            }
        }

        // Check swapping downward with the item directly below
        val belowItem = visibleItems.firstOrNull { it.index == currentIdx + 1 }
        if (belowItem != null) {
            val belowMidpoint = belowItem.offset + belowItem.size * 0.5f
            if (pointerYInList > belowMidpoint) {
                return performSwapPreservingScroll(currentIdx, belowItem.index)
            }
        }

        // If finger is above the first visible item while dragged item isn't yet at that top slot,
        // keep pulling the dragged item upward toward the top visible item.
        val firstVisible = visibleItems.first()
        if (pointerYInList <= firstVisible.offset + firstVisible.size * 0.5f && currentIdx > firstVisible.index) {
            return performSwapPreservingScroll(currentIdx, currentIdx - 1)
        }

        // Similarly, if finger is below the last visible item, pull dragged item downward.
        val lastVisible = visibleItems.last()
        if (pointerYInList >= lastVisible.offset + lastVisible.size * 0.5f && currentIdx < lastVisible.index) {
            return performSwapPreservingScroll(currentIdx, currentIdx + 1)
        }

        return false
    }
}

@Composable
fun rememberSmoothReorderState(
    listState: LazyListState,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onDragEnd: () -> Unit = {}
): SmoothReorderState {
    val density = LocalDensity.current
    val edgeZonePx = remember(density) { with(density) { 84.dp.toPx() } }
    val maxScrollPx = remember(density) { with(density) { 22.dp.toPx() } }
    val onMoveState = rememberUpdatedState(onMove)
    val onDragEndState = rememberUpdatedState(onDragEnd)

    val state = remember(listState, edgeZonePx, maxScrollPx) {
        SmoothReorderState(
            listState = listState,
            onMoveState = onMoveState,
            onDragEndState = onDragEndState,
            edgeZonePx = edgeZonePx,
            maxScrollPxPerFrame = maxScrollPx
        )
    }

    val haptic = LocalHapticFeedback.current
    LaunchedEffect(state.draggingKey) {
        if (state.draggingKey == null) return@LaunchedEffect
        while (isActive && state.draggingKey != null) {
            withFrameMillis { }
            val delta = state.computeAutoScrollDelta()
            if (delta != 0f) {
                val scrolled = state.listState.scrollBy(delta)
                if (scrolled != 0f) {
                    if (state.checkAndPerformSwap()) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            }
        }
    }

    return state
}

fun Modifier.smoothReorderList(state: SmoothReorderState): Modifier =
    this.onGloballyPositioned { coords ->
        state.updateListBounds(coords)
    }

fun Modifier.smoothDragHandle(
    state: SmoothReorderState,
    key: Any
): Modifier = composed {
    val haptic = LocalHapticFeedback.current
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val currentKey by rememberUpdatedState(key)

    this
        .onGloballyPositioned { coords ->
            handleCoords = coords
        }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val startCoords = handleCoords?.takeIf { it.isAttached } ?: return@awaitEachGesture
                down.consume()

                val startScreenY = startCoords.localToRoot(down.position).y
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                state.startDrag(currentKey, startScreenY)

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            break
                        }
                        change.consume()
                        val coords = handleCoords?.takeIf { it.isAttached }
                        if (coords != null) {
                            val currScreenY = coords.localToRoot(change.position).y
                            if (state.updateDrag(currScreenY)) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    }
                } finally {
                    state.endDrag()
                }
            }
        }
}
