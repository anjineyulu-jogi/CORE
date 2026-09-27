package com.core.viewer.ui.util

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

/**
 * Builds an [AnnotatedString] that highlights occurrences of [query] within [text].
 */
@Composable
fun buildHighlightedText(
    text: String,
    query: String,
    highlightColor: Color = MaterialTheme.colorScheme.primaryContainer,
    highlightTextColor: Color = MaterialTheme.colorScheme.onPrimaryContainer
): AnnotatedString {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isBlank()) {
        return AnnotatedString(text)
    }

    return buildAnnotatedString {
        var startIndex = 0
        while (startIndex < text.length) {
            val matchIndex = text.indexOf(trimmedQuery, startIndex, ignoreCase = true)
            if (matchIndex == -1) {
                append(text.substring(startIndex))
                break
            }

            if (matchIndex > startIndex) {
                append(text.substring(startIndex, matchIndex))
            }

            val endIndex = matchIndex + trimmedQuery.length
            val matchedText = text.substring(matchIndex, endIndex)
            val spanStart = length
            append(matchedText)
            addStyle(
                style = SpanStyle(
                    background = highlightColor,
                    color = highlightTextColor,
                    fontWeight = FontWeight.Bold
                ),
                start = spanStart,
                end = length
            )

            startIndex = endIndex
        }
    }
}

private val URL_REGEX = Regex("(?i)\\b((?:https?://|www\\d{0,3}[.]|[a-z0-9.\\-]+[.][a-z]{2,4}/)(?:[^\\s()<>]+|\\((?:[^\\s()<>]+|(?:\\([^\\s()<>]+\\)))*\\))+(?:\\((?:[^\\s()<>]+|(?:\\([^\\s()<>]+\\)))*\\)|[^\\s`!()\\[\\]{};:'\".,<>?«»“”‘’]))")

/**
 * Builds an [AnnotatedString] that merges [InlineSpan] document styles (bold, italic, underline, strike)
 * with [query] search highlights and clickable URL hyperlinks.
 */
@Composable
fun buildStyledDocumentText(
    text: String,
    spans: List<com.core.model.InlineSpan> = emptyList(),
    query: String = "",
    highlightColor: Color = MaterialTheme.colorScheme.primaryContainer,
    highlightTextColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    linkColor: Color = MaterialTheme.colorScheme.primary
): AnnotatedString {
    val baseAnnotated = buildHighlightedText(
        text = text,
        query = query,
        highlightColor = highlightColor,
        highlightTextColor = highlightTextColor
    )

    return buildAnnotatedString {
        append(baseAnnotated)

        // 1. Apply document style spans
        for (span in spans) {
            val safeStart = span.start.coerceIn(0, length)
            val safeEnd = span.end.coerceIn(0, length)
            if (safeEnd > safeStart) {
                val style = when (span.type) {
                    com.core.model.SpanType.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    com.core.model.SpanType.ITALIC -> SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                    com.core.model.SpanType.UNDERLINE -> SpanStyle(textDecoration = TextDecoration.Underline)
                    com.core.model.SpanType.STRIKETHROUGH -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                }
                addStyle(style, safeStart, safeEnd)
            }
        }

        // 2. Detect and attach clickable URLs
        for (match in URL_REGEX.findAll(text)) {
            val safeStart = match.range.first.coerceIn(0, length)
            val safeEnd = (match.range.last + 1).coerceIn(0, length)
            if (safeEnd > safeStart) {
                val matchedUrl = match.value
                val destinationUrl = if (matchedUrl.startsWith("http://", ignoreCase = true) || matchedUrl.startsWith("https://", ignoreCase = true)) {
                    matchedUrl
                } else {
                    "https://$matchedUrl"
                }

                addLink(
                    url = LinkAnnotation.Url(
                        url = destinationUrl,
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
