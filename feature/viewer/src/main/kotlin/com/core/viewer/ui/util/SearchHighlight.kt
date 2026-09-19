package com.core.viewer.ui.util

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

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

/**
 * Builds an [AnnotatedString] that merges [InlineSpan] document styles (bold, italic, underline, strike)
 * with [query] search highlights.
 */
@Composable
fun buildStyledDocumentText(
    text: String,
    spans: List<com.core.model.InlineSpan> = emptyList(),
    query: String = "",
    highlightColor: Color = MaterialTheme.colorScheme.primaryContainer,
    highlightTextColor: Color = MaterialTheme.colorScheme.onPrimaryContainer
): AnnotatedString {
    val baseAnnotated = buildHighlightedText(
        text = text,
        query = query,
        highlightColor = highlightColor,
        highlightTextColor = highlightTextColor
    )

    if (spans.isEmpty()) return baseAnnotated

    return buildAnnotatedString {
        append(baseAnnotated)
        for (span in spans) {
            val safeStart = span.start.coerceIn(0, length)
            val safeEnd = span.end.coerceIn(0, length)
            if (safeEnd > safeStart) {
                val style = when (span.type) {
                    com.core.model.SpanType.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    com.core.model.SpanType.ITALIC -> SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                    com.core.model.SpanType.UNDERLINE -> SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                    com.core.model.SpanType.STRIKETHROUGH -> SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)
                }
                addStyle(style, safeStart, safeEnd)
            }
        }
    }
}
