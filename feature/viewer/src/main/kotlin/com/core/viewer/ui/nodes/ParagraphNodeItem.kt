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
import com.core.model.DocumentNode
import com.core.viewer.ui.util.buildStyledDocumentText

/**
 * Renders a document paragraph with dynamic font scaling, styled spans, and in-document search highlight.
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
    modifier: Modifier = Modifier
) {
    val scaledSize = (15f * fontScale).sp
    val scaledLineHeight = (22f * fontScale).sp

    val annotatedText = buildStyledDocumentText(
        text = node.text,
        spans = node.spans,
        query = searchQuery
    )

    val a11yActions = remember(onReadFromHere, onCopyText, onShareText) {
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
        }
    }

    Text(
        text = annotatedText,
        fontSize = scaledSize,
        lineHeight = scaledLineHeight,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = (6f * fontScale).dp)
            .semantics {
                if (a11yActions.isNotEmpty()) {
                    customActions = a11yActions
                }
            }
    )
}
