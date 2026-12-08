package com.core.viewer.ui.nodes

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import com.core.model.DocumentNode
import com.core.model.TextAlignment

/**
 * Renders a document heading with dynamic font scaling, styled spans, and in-document search highlight.
 * Strictly enforces [Modifier.semantics { heading() }] for TalkBack landmark navigation and provides
 * boundary haptic cues on H1 landmarks.
 * Supports custom accessibility actions: Read from here, Copy heading, Share heading.
 */
@Composable
fun HeadingNodeItem(
    node: DocumentNode.Heading,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    enableHaptics: Boolean = true,
    onReadFromHere: (() -> Unit)? = null,
    onCopyText: (() -> Unit)? = null,
    onShareText: (() -> Unit)? = null,
    isActiveCursor: Boolean = false,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    var wasFocused by remember(node.readingOrder) { mutableStateOf(false) }

    val (baseSize, fontWeight, topPadding, bottomPadding) = when (node.level) {
        1 -> Quadruple(24.sp, FontWeight.Bold, 18.dp, 8.dp)
        2 -> Quadruple(20.sp, FontWeight.SemiBold, 14.dp, 6.dp)
        3 -> Quadruple(17.sp, FontWeight.Medium, 10.dp, 4.dp)
        else -> Quadruple(15.sp, FontWeight.Medium, 8.dp, 4.dp)
    }

    val composeTextAlign = when (node.alignment) {
        TextAlignment.CENTER -> TextAlign.Center
        TextAlignment.RIGHT -> TextAlign.End
        TextAlignment.JUSTIFY -> TextAlign.Justify
        TextAlignment.LEFT -> TextAlign.Start
    }

    val effectiveSize = node.fontSize ?: baseSize.value
    val scaledSize = (effectiveSize * fontScale).sp
    val scaledLineHeight = (effectiveSize * fontScale * 1.3f).sp
    val finalWeight = if (node.isBold) FontWeight.Bold else fontWeight
    val finalStyle = if (node.isItalic) FontStyle.Italic else FontStyle.Normal

    val annotatedText = buildDocumentTextWithInlineLinks(
        text = node.text,
        spans = node.spans,
        links = node.links,
        query = searchQuery
    )

    val a11yActions = remember(onReadFromHere, onCopyText, onShareText, annotatedText, uriHandler) {
        buildList {
            if (onReadFromHere != null) {
                add(CustomAccessibilityAction("Read from here") {
                    onReadFromHere()
                    true
                })
            }
            if (onCopyText != null) {
                add(CustomAccessibilityAction("Copy heading") {
                    onCopyText()
                    true
                })
            }
            if (onShareText != null) {
                add(CustomAccessibilityAction("Share heading") {
                    onShareText()
                    true
                })
            }
            addAll(buildInlineLinkCustomActions(annotatedText, uriHandler))
        }
    }

    Text(
        text = annotatedText,
        fontSize = scaledSize,
        lineHeight = scaledLineHeight,
        fontWeight = finalWeight,
        fontStyle = finalStyle,
        textAlign = composeTextAlign,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focusState ->
                if (focusState.isFocused && !wasFocused) {
                    wasFocused = true
                    if (enableHaptics && node.level == 1) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                } else if (!focusState.isFocused) {
                    wasFocused = false
                }
            }
            .readingCursorHighlight(isActiveCursor = isActiveCursor, onFocused = onFocused)
            .padding(horizontal = 16.dp)
            .padding(top = topPadding * fontScale, bottom = bottomPadding * fontScale)
            .semantics {
                heading()
                contentDescription = "Heading level ${node.level}: ${node.text}"
                if (a11yActions.isNotEmpty()) {
                    customActions = a11yActions
                }
            }
    )
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
