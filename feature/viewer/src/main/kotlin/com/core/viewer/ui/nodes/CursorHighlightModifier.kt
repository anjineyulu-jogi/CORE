package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * Applies active reading-cursor highlight (subtle background tint + left accent bar)
 * and forwards focus/tap events to [onFocused] without altering TalkBack traversal announcements.
 */
@Composable
internal fun Modifier.readingCursorHighlight(
    isActiveCursor: Boolean,
    onFocused: (() -> Unit)? = null,
    enableTapGesture: Boolean = true
): Modifier {
    var result = this
    if (isActiveCursor) {
        val highlightColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        val accentColor = MaterialTheme.colorScheme.primary
        result = result
            .background(highlightColor)
            .drawBehind {
                val barWidth = 4.dp.toPx()
                drawRect(
                    color = accentColor,
                    topLeft = Offset.Zero,
                    size = Size(barWidth, size.height)
                )
            }
    }
    if (onFocused != null) {
        result = result
            .onFocusChanged { focusState ->
                if (focusState.isFocused) {
                    onFocused()
                }
            }
            .focusable()
        if (enableTapGesture) {
            result = result.pointerInput(onFocused) {
                detectTapGestures(onTap = { onFocused() })
            }
        }
    }
    return result
}
