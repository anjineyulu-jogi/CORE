package com.core.viewer.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * High-performance fast-scroll scrubber thumb with a floating live position badge.
 * Provides instant scrubbing across large documents (100+ pages / 500+ nodes).
 */
@Composable
fun FastScrollScrubber(
    totalItems: Int,
    firstVisibleIndex: Int,
    currentPage: Int,
    totalPages: Int,
    currentHeading: String?,
    onScrollToFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    if (totalItems <= 5) return

    var isDragging by remember { mutableStateOf(false) }
    var showPill by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val currentFraction = if (totalItems > 1) {
        (firstVisibleIndex.toFloat() / (totalItems - 1).toFloat()).coerceIn(0f, 1f)
    } else 0f

    val effectiveFraction = if (isDragging) dragFraction else currentFraction

    // Show floating pill during drag or scroll and fade out after 1.8 seconds idle
    LaunchedEffect(firstVisibleIndex, isDragging) {
        showPill = true
        if (!isDragging) {
            delay(1800)
            showPill = false
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Floating pill
        AnimatedVisibility(
            visible = showPill,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.95f),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .clearAndSetSemantics {
                        val headingText = if (!currentHeading.isNullOrBlank()) " • $currentHeading" else ""
                        contentDescription = "Reading position: Page $currentPage of $totalPages$headingText"
                    }
            ) {
                Text(
                    text = buildString {
                        append("Page $currentPage of $totalPages")
                        if (!currentHeading.isNullOrBlank()) {
                            append(" • ")
                            append(currentHeading.take(28))
                            if (currentHeading.length > 28) append("…")
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // Draggable vertical track and thumb on right edge (>= 48dp touch hit target)
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(48.dp)
                .padding(vertical = 48.dp)
                .pointerInput(totalItems) {
                    val thumbHeightPx = 44.dp.toPx()
                    val travelRangePx = (size.height.toFloat() - thumbHeightPx).coerceAtLeast(1f)
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            val frac = ((offset.y - (thumbHeightPx / 2f)) / travelRangePx).coerceIn(0f, 1f)
                            dragFraction = frac
                            onScrollToFraction(frac)
                        },
                        onDragEnd = {
                            isDragging = false
                        },
                        onDragCancel = {
                            isDragging = false
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val frac = ((change.position.y - (thumbHeightPx / 2f)) / travelRangePx).coerceIn(0f, 1f)
                            dragFraction = frac
                            onScrollToFraction(frac)
                        }
                    )
                }
                .clearAndSetSemantics {
                    contentDescription = "Fast scroll slider, Page $currentPage of $totalPages"
                    stateDescription = "Page $currentPage of $totalPages"
                    setProgress { targetFraction ->
                        val clamped = targetFraction.coerceIn(0f, 1f)
                        dragFraction = clamped
                        onScrollToFraction(clamped)
                        true
                    }
                }
        ) {
            val trackHeightPx = constraints.maxHeight.toFloat()
            val thumbHeightDp = 44.dp
            val thumbHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { thumbHeightDp.toPx() }
            val travelRangePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)

            // Scrubber Track Line
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 10.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDragging) 0.8f else 0.35f),
                        shape = CircleShape
                    )
            )

            // Scrubber Thumb Handle
            val thumbOffset = (effectiveFraction * travelRangePx).roundToInt()

            Box(
                modifier = Modifier
                    .offset { IntOffset(x = 0, y = thumbOffset) }
                    .align(Alignment.TopEnd)
                    .padding(end = 2.dp)
                    .size(width = 20.dp, height = thumbHeightDp)
                    .shadow(4.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isDragging) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
                    )
            )
        }
    }
}
