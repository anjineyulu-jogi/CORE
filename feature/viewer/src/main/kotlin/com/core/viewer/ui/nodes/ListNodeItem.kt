package com.core.viewer.ui.nodes

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import com.core.model.TextAlignment

/**
 * Renders a bulleted or numbered list item with dynamic font zoom and TalkBack list semantics.
 * Preserves document typography, alignment, and styling for sighted users.
 */
@Composable
fun ListNodeItem(
    node: DocumentNode.ListItem,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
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

    val indentDp = (16 + node.level * 16).dp

    val bullet = when (node.level % 3) {
        0 -> "•"
        1 -> "◦"
        else -> "▪"
    }
    val prefix = if (node.isOrdered) "${node.itemIndex}. " else "$bullet "
    val uriHandler = LocalUriHandler.current
    val annotatedText = buildDocumentTextWithInlineLinks(
        text = node.text,
        spans = node.spans,
        links = node.links,
        query = searchQuery
    )
    val linkActions = remember(annotatedText, uriHandler) {
        buildInlineLinkCustomActions(annotatedText, uriHandler)
    }

    val accessibilityDesc = buildString {
        if (node.isOrdered) append("Item ${node.itemIndex}") else append("Bullet")
        if (node.level > 0) append(", nested level ${node.level + 1}")
        append(": ${node.text}")
    }

    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .fillMaxWidth()
            .readingCursorHighlight(isActiveCursor = isActiveCursor, onFocused = onFocused)
            .padding(start = indentDp, end = 16.dp, top = (4f * fontScale).dp, bottom = (4f * fontScale).dp)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDesc
                if (linkActions.isNotEmpty()) {
                    customActions = linkActions
                }
            }
    ) {
        Text(
            text = prefix,
            fontSize = scaledSize,
            lineHeight = scaledLineHeight,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clearAndSetSemantics {}
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = annotatedText,
            fontSize = scaledSize,
            lineHeight = scaledLineHeight,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
            textAlign = composeTextAlign,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}
