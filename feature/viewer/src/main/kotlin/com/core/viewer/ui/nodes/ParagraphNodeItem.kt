package com.core.viewer.ui.nodes

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.core.model.DocumentNode
import com.core.model.TextAlignment

/**
 * Renders a document paragraph with dynamic font scaling, styled spans, and in-document search highlight.
 * Preserves document typography, alignment, and styling for sighted users while preserving 100% TalkBack accessibility.
 * Supports custom accessibility actions: Read from here, Copy paragraph, Share paragraph.
 */
@Composable
fun ParagraphNodeItem(
    node: DocumentNode.Paragraph,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    onReadFromHere: (() -> Unit)? = null,
    onCopyText: (() -> Unit)? = null,
    onShareText: (() -> Unit)? = null,
    isActiveCursor: Boolean = false,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val rawFontSize = node.fontSize ?: 15f
    val scaledSize = (rawFontSize * fontScale).sp
    val scaledLineHeight = (rawFontSize * fontScale * 1.45f).sp
    val fontWeight = if (node.isBold) FontWeight.Bold else FontWeight.Normal
    val fontStyle = if (node.isItalic) FontStyle.Italic else FontStyle.Normal

    val composeTextAlign = when (node.alignment) {
        TextAlignment.CENTER -> TextAlign.Center
        TextAlignment.RIGHT -> TextAlign.End
        TextAlignment.JUSTIFY -> TextAlign.Justify
        TextAlignment.LEFT -> TextAlign.Start
    }

    val uriHandler = LocalUriHandler.current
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
                add(CustomAccessibilityAction("Copy paragraph") {
                    onCopyText()
                    true
                })
            }
            if (onShareText != null) {
                add(CustomAccessibilityAction("Share paragraph") {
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
        textAlign = composeTextAlign,
        fontWeight = fontWeight,
        fontStyle = fontStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .readingCursorHighlight(isActiveCursor = isActiveCursor, onFocused = onFocused)
            .padding(horizontal = 16.dp, vertical = (6f * fontScale).dp)
            .semantics {
                if (a11yActions.isNotEmpty()) {
                    customActions = a11yActions
                }
            }
    )
}
