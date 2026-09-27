package com.core.viewer.ui.nodes

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode

/**
 * Renders a subtle accessible page boundary divider between document pages.
 * Displays "Page X of Y" with flanking hairline rules.
 * Strictly announces "Page X of Y" once to TalkBack upon entering.
 */
@Composable
fun PageBreakItem(
    node: DocumentNode.PageBreak,
    fontScale: Float = 1.0f,
    modifier: Modifier = Modifier
) {
    val description = "Page ${node.pageNumber} of ${node.totalPages}"

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = (18f * fontScale).dp)
            .clearAndSetSemantics {
                contentDescription = description
            }
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            thickness = 1.dp
        )
        Text(
            text = "Page ${node.pageNumber} of ${node.totalPages}",
            style = MaterialTheme.typography.labelSmall,
            fontSize = (11f * fontScale).sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
            thickness = 1.dp
        )
    }
}
