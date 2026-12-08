package com.hyouka.quasarplayer.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive

/**
 * Zero-jitter stationary-coordinate drag-to-reorder state for Desktop LazyColumn.
 * Tracks the pointer strictly inside the un-moving LazyColumn container coordinates
 * so graphicsLayer translations on the dragged row never create a feedback loop.
 */
@Stable
class DesktopSmoothReorderState(
    val listState: LazyListState,
    private val onMoveState: State<(fromIndex: Int, toIndex: Int) -> Unit>,
    private val onDragEndState: State<() -> Unit>,
    private val edgeZonePx: Float,
    private val maxScrollPxPerFrame: Float
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set

    var pointerYInList by mutableFloatStateOf(0f)
        private set

    private var grabOffsetFromSlotTop by mutableFloatStateOf(0f)
    private var draggedItemHeightPx by mutableFloatStateOf(64f)
    private var draggedPlacedTopPx by mutableFloatStateOf(Float.NaN)

    internal var listCoords: LayoutCoordinates? = null
    var listHeightPx by mutableFloatStateOf(0f)
        private set

    val isDragging: Boolean
        get() = draggingKey != null

    val topAutoScrollIntensity: Float
        get() {
            if (draggingKey == null || listHeightPx <= 0f) return 0f
            if (pointerYInList >= edgeZonePx) return 0f
            return ((edgeZonePx - pointerYInList) / edgeZonePx).coerceIn(0f, 1f)
        }

    val bottomAutoScrollIntensity: Float
        get() {
            if (draggingKey == null || listHeightPx <= 0f) return 0f
            val bottomDist = listHeightPx - pointerYInList
            if (bottomDist >= edgeZonePx) return 0f
            return ((edgeZonePx - bottomDist) / edgeZonePx).coerceIn(0f, 1f)
        }

    fun updateListBounds(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        listCoords = coords
        listHeightPx = coords.size.height.toFloat()
    }

    fun updateDraggedItemPlacement(key: Any, placedTopInList: Float, heightPx: Float) {
        if (draggingKey == key) {
            draggedPlacedTopPx = placedTopInList
            draggedItemHeightPx = heightPx
        }
    }

    fun startDrag(key: Any, initialPointerYInList: Float) {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        val slotTop = info?.offset?.toFloat() ?: initialPointerYInList
        draggedItemHeightPx = info?.size?.toFloat() ?: 64f
        draggedPlacedTopPx = slotTop
        // Lock the row to the exact vertical pixel where the user grabbed it (zero jump on press)
        grabOffsetFromSlotTop = (initialPointerYInList - slotTop).coerceIn(0f, draggedItemHeightPx)
        pointerYInList = initialPointerYInList
        draggingKey = key
    }

    fun updatePointerYInList(newYInList: Float): Boolean {
        if (draggingKey == null) return false
        pointerYInList = newYInList
        return checkAndPerformSwap()
    }

    fun endDrag() {
        if (draggingKey != null) {
            draggingKey = null
            draggedPlacedTopPx = Float.NaN
            onDragEndState.value.invoke()
        }
    }

    /**
     * MUST be called inside the Draw phase (`graphicsLayer { translationY = ... }`) so it reads
     * [draggedPlacedTopPx] updated by `onPlaced` during the SAME frame's Layout pass (zero 1-frame jump!).
     */
    fun getDragTranslationY(key: Any): Float {
        if (draggingKey != key) return 0f
        val currentSlotTop = if (!draggedPlacedTopPx.isNaN()) {
            draggedPlacedTopPx
        } else {
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset?.toFloat() ?: return 0f
        }
        val itemH = draggedItemHeightPx
        val desiredTop = (pointerYInList - grabOffsetFromSlotTop).let { rawTop ->
            if (listHeightPx > 0f) {
                rawTop.coerceIn(-itemH * 0.2f, listHeightPx - itemH * 0.8f)
            } else rawTop
        }
        return desiredTop - currentSlotTop
    }

    fun computeAutoScrollDelta(): Float {
        if (draggingKey == null || listHeightPx <= 0f) return 0f
        val topDist = pointerYInList
        val bottomDist = listHeightPx - pointerYInList

        return when {
            topDist < edgeZonePx -> {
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

    fun checkAndPerformSwap(): Boolean {
        val key = draggingKey ?: return false
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        if (visibleItems.size < 2) return false

        val currentItem = visibleItems.firstOrNull { it.key == key } ?: return false
        val currentIdx = currentItem.index

        // Use the visual center of the dragged row in list coordinates
        val draggedVisualTop = pointerYInList - grabOffsetFromSlotTop
        val draggedVisualCenter = draggedVisualTop + currentItem.size * 0.5f

        val aboveItem = visibleItems.firstOrNull { it.index == currentIdx - 1 }
        if (aboveItem != null && draggedVisualCenter < aboveItem.offset + aboveItem.size * 0.5f) {
            return performSwapPreservingScroll(currentIdx, aboveItem.index)
        }

        val belowItem = visibleItems.firstOrNull { it.index == currentIdx + 1 }
        if (belowItem != null && draggedVisualCenter > belowItem.offset + belowItem.size * 0.5f) {
            return performSwapPreservingScroll(currentIdx, belowItem.index)
        }

        val firstVisible = visibleItems.first()
        if (draggedVisualCenter <= firstVisible.offset + firstVisible.size * 0.5f && currentIdx > firstVisible.index) {
            return performSwapPreservingScroll(currentIdx, currentIdx - 1)
        }

        val lastVisible = visibleItems.last()
        if (draggedVisualCenter >= lastVisible.offset + lastVisible.size * 0.5f && currentIdx < lastVisible.index) {
            return performSwapPreservingScroll(currentIdx, currentIdx + 1)
        }

        return false
    }
}

@Composable
fun rememberDesktopSmoothReorderState(
    listState: LazyListState,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onDragEnd: () -> Unit = {}
): DesktopSmoothReorderState {
    val density = LocalDensity.current
    val edgeZonePx = remember(density) { with(density) { 84.dp.toPx() } }
    val maxScrollPx = remember(density) { with(density) { 18.dp.toPx() } }
    val onMoveState = rememberUpdatedState(onMove)
    val onDragEndState = rememberUpdatedState(onDragEnd)

    val state = remember(listState, edgeZonePx, maxScrollPx) {
        DesktopSmoothReorderState(
            listState = listState,
            onMoveState = onMoveState,
            onDragEndState = onDragEndState,
            edgeZonePx = edgeZonePx,
            maxScrollPxPerFrame = maxScrollPx
        )
    }

    LaunchedEffect(state.draggingKey) {
        if (state.draggingKey == null) return@LaunchedEffect
        while (isActive && state.draggingKey != null) {
            withFrameMillis { }
            val delta = state.computeAutoScrollDelta()
            if (delta != 0f) {
                val scrolled = state.listState.scrollBy(delta)
                if (scrolled != 0f) {
                    state.checkAndPerformSwap()
                }
            }
        }
    }

    return state
}

/**
 * Attach to the stationary container Box holding the LazyColumn.
 * Captures pointer movement directly in stationary list coordinates while dragging so there is zero jitter.
 */
fun Modifier.desktopSmoothReorderContainer(state: DesktopSmoothReorderState): Modifier =
    this
        .onGloballyPositioned { coords -> state.updateListBounds(coords) }
        .pointerInput(state) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!state.isDragging) continue
                    val primary = event.changes.firstOrNull() ?: continue
                    if (!primary.pressed) {
                        primary.consume()
                        state.endDrag()
                    } else {
                        primary.consume()
                        state.updatePointerYInList(primary.position.y)
                    }
                }
            }
        }

/**
 * Attach to the drag handle inside each list item to initiate a drag.
 */
fun Modifier.desktopSmoothDragHandle(
    state: DesktopSmoothReorderState,
    key: Any
): Modifier = composed {
    var handleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val currentKey by rememberUpdatedState(key)

    this
        .handCursor()
        .onGloballyPositioned { coords -> handleCoords = coords }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val hCoords = handleCoords?.takeIf { it.isAttached } ?: return@awaitEachGesture
                val lCoords = state.listCoords?.takeIf { it.isAttached } ?: return@awaitEachGesture
                down.consume()

                val startYInList = lCoords.localPositionOf(hCoords, down.position).y
                state.startDrag(currentKey, startYInList)

                // Wait until pointer is released in case release happens outside container
                try {
                    while (state.isDragging) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) break
                    }
                } finally {
                    state.endDrag()
                }
            }
        }
}

/**
 * Top & bottom Mauve auto-scroll edge fade overlays with arrow indicators shown while dragging.
 */
@Composable
fun BoxScope.DesktopReorderAutoScrollOverlays(
    reorderState: DesktopSmoothReorderState
) {
    val canScrollUp = reorderState.listState.canScrollBackward
    val canScrollDown = reorderState.listState.canScrollForward
    val topIntensity = reorderState.topAutoScrollIntensity
    val bottomIntensity = reorderState.bottomAutoScrollIntensity
    val mauve = MaterialTheme.colorScheme.primary

    AnimatedVisibility(
        visible = reorderState.isDragging && canScrollUp,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter)
    ) {
        val alpha = (0.18f + topIntensity * 0.34f).coerceIn(0.18f, 0.52f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(mauve.copy(alpha = alpha), Color.Transparent)
                    )
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowUp,
                contentDescription = "Scroll up",
                tint = mauve.copy(alpha = (0.65f + topIntensity * 0.35f).coerceIn(0.65f, 1f)),
                modifier = Modifier.padding(top = 6.dp).size(26.dp)
            )
        }
    }

    AnimatedVisibility(
        visible = reorderState.isDragging && canScrollDown,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        val alpha = (0.18f + bottomIntensity * 0.34f).coerceIn(0.18f, 0.52f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, mauve.copy(alpha = alpha))
                    )
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = "Scroll down",
                tint = mauve.copy(alpha = (0.65f + bottomIntensity * 0.35f).coerceIn(0.65f, 1f)),
                modifier = Modifier.padding(bottom = 6.dp).size(26.dp)
            )
        }
    }
}
