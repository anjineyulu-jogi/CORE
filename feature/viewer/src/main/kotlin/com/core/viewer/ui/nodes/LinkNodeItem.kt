package com.core.viewer.ui.nodes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode
import com.core.model.InlineLink
import com.core.model.InlineSpan
import com.core.viewer.ui.util.buildHighlightedText
import com.core.viewer.ui.util.buildStyledDocumentText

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
    val openLink: () -> Unit = {
        onFocused?.invoke()
        try {
            uriHandler.openUri(normalizeDocumentLinkUrl(node.url))
        } catch (_: Exception) {}
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .readingCursorHighlight(
                isActiveCursor = isActiveCursor,
                onFocused = null,
                enableTapGesture = false
            )
            .onFocusChanged { focusState ->
                if (focusState.isFocused) {
                    onFocused?.invoke()
                }
            }
            .clickable(
                role = Role.Button,
                onClickLabel = "Open link",
                onClick = openLink
            )
            .padding(horizontal = 16.dp, vertical = (6f * fontScale).dp)
            .semantics(mergeDescendants = true) {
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
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {}
        )
    }
}

internal fun normalizeDocumentLinkUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    return if (trimmed.startsWith("www.", ignoreCase = true)) {
        "https://$trimmed"
    } else {
        trimmed
    }
}

@Composable
internal fun buildDocumentTextWithInlineLinks(
    text: String,
    spans: List<InlineSpan>,
    links: List<InlineLink>,
    query: String,
    linkColor: Color = MaterialTheme.colorScheme.primary
): AnnotatedString {
    val styled = buildStyledDocumentText(
        text = text,
        spans = spans,
        query = query,
        linkColor = linkColor
    )
    if (links.isEmpty()) return styled
    return buildAnnotatedString {
        append(styled)
        for (link in links) {
            if (link.url.isBlank()) continue
            val safeStart = link.start.coerceIn(0, length)
            val safeEnd = link.end.coerceIn(0, length)
            if (safeEnd <= safeStart) continue
            val alreadyLinked = styled.getLinkAnnotations(safeStart, safeEnd).isNotEmpty()
            if (!alreadyLinked) {
                addLink(
                    url = LinkAnnotation.Url(
                        url = normalizeDocumentLinkUrl(link.url),
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = TextDecoration.Underline,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    ),
                    start = safeStart,
                    end = safeEnd
                )
            }
        }
    }
}

internal fun buildInlineLinkCustomActions(
    annotatedText: AnnotatedString,
    uriHandler: UriHandler
): List<CustomAccessibilityAction> {
    val links = annotatedText.getLinkAnnotations(0, annotatedText.length)
    if (links.isEmpty()) return emptyList()
    val seen = LinkedHashSet<String>()
    return buildList {
        for (range in links) {
            val urlAnnotation = range.item as? LinkAnnotation.Url ?: continue
            val url = urlAnnotation.url
            if (url.isBlank() || !seen.add(url)) continue
            val labelText = annotatedText.text
                .substring(
                    range.start.coerceIn(0, annotatedText.length),
                    range.end.coerceIn(0, annotatedText.length)
                )
                .trim()
                .ifBlank { url }
            add(
                CustomAccessibilityAction("Open link: $labelText") {
                    try {
                        uriHandler.openUri(url)
                    } catch (_: Exception) {}
                    true
                }
            )
        }
    }
}
