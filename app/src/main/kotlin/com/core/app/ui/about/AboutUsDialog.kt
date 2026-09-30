package com.core.app.ui.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.app.R

/**
 * About Us dialog explaining CORE's mission and how it uniquely differs
 * from conventional document readers in the Android accessibility ecosystem.
 */
@Composable
fun AboutUsDialog(
    onDismissRequest: () -> Unit
) {
    val scrollState = rememberScrollState()

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            Button(
                onClick = onDismissRequest,
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Close", fontWeight = FontWeight.SemiBold)
            }
        },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Image(
                    painter = painterResource(id = R.drawable.core_logo),
                    contentDescription = "CORE Logo",
                    modifier = Modifier.size(36.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "About CORE",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Accessibility-First Document Reader",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    text = "Our Mission",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "CORE was built with one clear purpose: to ensure digital reading is truly equal and effortless for everyone. For blind, low-vision, and screen reader users, documents should not feel like an obstacle course—they should read with the exact same clarity, hierarchy, and context as they do visually.",
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 22.sp
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "How CORE Differs from Other Readers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(10.dp))

                DifferenceItem(
                    title = "True Structural Reading vs. Flat Text Dumping",
                    description = "Most document readers flatten files into raw text blocks or rely on imprecise OCR that loses headings and scrambles paragraphs. CORE preserves exact document structure, allowing TalkBack to navigate heading levels, sections, and subsections with 1:1 fidelity."
                )

                DifferenceItem(
                    title = "Interactive Cell-by-Cell Table Navigation",
                    description = "Tables are traditionally the most frustrating element in accessible readers, reading out as confusing run-on sentences. CORE features a dedicated Table Inspector with coordinates, row/column header announcements, and merged cell awareness."
                )

                DifferenceItem(
                    title = "Hierarchical Lists & Numbering",
                    description = "Instead of missing indentation or turning numbered steps into plain paragraphs, CORE announces multi-tiered outlines, dynamic bullet styles, and ordered numbering accurately."
                )

                DifferenceItem(
                    title = "Embedded Media with Alt-Text",
                    description = "Original photos and diagrams bundled within documents are rendered cleanly with meaningful accessibility descriptions rather than raw, unhelpful file names."
                )

                DifferenceItem(
                    title = "100% Offline & Private",
                    description = "No accounts, no cloud conversions, no advertisements, and zero tracking. Your personal and confidential documents never leave your device."
                )

                DifferenceItem(
                    title = "Supported Formats & Current Scope",
                    description = "CORE is optimized for digital, text-based PDF, Word (.docx), Plain Text (.txt), and Web (.html) documents. Scanned image-only PDFs without digital text layers are not supported yet."
                )
            }
        },
        shape = RoundedCornerShape(20.dp)
    )
}

@Composable
private fun DifferenceItem(
    title: String,
    description: String
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}
