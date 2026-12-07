package com.core.viewer.ui.nodes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode
import com.core.viewer.ui.util.buildHighlightedText

/**
 * Renders a clickable hyperlink with TalkBack link semantics and URL launcher.
 */
@Composable
fun LinkNodeItem(
    node: DocumentNode.Link,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    isActiveCursor: Boolean = false,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uriHandler = LocalUriHandler.current
    val scaledSize = (15f * fontScale).sp
    val scaledLineHeight = (22f * fontScale).sp

    val annotatedText = buildHighlightedText(text = node.text, query = searchQuery)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .readingCursorHighlight(
                isActiveCursor = isActiveCursor,
                onFocused = onFocused,
                enableTapGesture = false
            )
            .clickable {
                onFocused?.invoke()
                try {
                    uriHandler.openUri(node.url)
                } catch (_: Exception) {}
            }
            .padding(horizontal = 16.dp, vertical = (6f * fontScale).dp)
            .clearAndSetSemantics {
                contentDescription = "Link: ${node.text}"
            }
    ) {
        Icon(
            imageVector = androidx.compose.material.icons.Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size((16f * fontScale).dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = annotatedText,
            fontSize = scaledSize,
            lineHeight = scaledLineHeight,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.weight(1f)
        )
    }
}
