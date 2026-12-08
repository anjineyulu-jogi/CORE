package com.core.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.app.data.DocumentRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LibraryScreen(
    records: List<DocumentRecord>,
    onOpenRecord: (DocumentRecord) -> Unit,
    onDeleteRecord: (String) -> Unit,
    onSelectDocumentClick: () -> Unit,
    onLoadDemoDocxClick: () -> Unit = {},
    onLoadDemoPdfClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredRecords = remember(records, searchQuery) {
        if (searchQuery.isBlank()) {
            records
        } else {
            records.filter { it.displayName.contains(searchQuery.trim(), ignoreCase = true) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Search Header
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = "Clear search query"
                        )
                    }
                }
            },
            placeholder = { Text("Search opened documents...") },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Header counts
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (records.isEmpty()) "0 Documents" else "${filteredRecords.size} of ${records.size} Documents",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Most recent first",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (records.isEmpty()) {
            EmptyLibraryState(
                onSelectDocumentClick = onSelectDocumentClick
            )
        } else if (filteredRecords.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No documents match \"$searchQuery\"",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = filteredRecords,
                    key = { it.id }
                ) { record ->
                    DocumentRecordCard(
                        record = record,
                        onClick = { onOpenRecord(record) },
                        onDelete = { onDeleteRecord(record.id) }
                    )
                }
                item {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

data class DocumentFormatInfo(
    val badgeText: String,
    val talkBackLabel: String,
    val icon: ImageVector,
    val containerColor: Color,
    val contentColor: Color
)

fun resolveDocumentFormat(displayName: String, mimeType: String): DocumentFormatInfo {
    val nameLower = displayName.lowercase()
    val mimeLower = mimeType.lowercase()

    return when {
        mimeLower.contains("sheet") || mimeLower.contains("excel") || nameLower.endsWith(".xlsx") || nameLower.endsWith(".xlsm") || nameLower.endsWith(".xls") -> {
            DocumentFormatInfo(
                badgeText = "EXCEL",
                talkBackLabel = "Excel Spreadsheet",
                icon = Icons.Default.GridOn,
                containerColor = Color(0xFF107C41).copy(alpha = 0.15f),
                contentColor = Color(0xFF0E6937)
            )
        }
        mimeLower.contains("csv") || nameLower.endsWith(".csv") -> {
            DocumentFormatInfo(
                badgeText = "CSV",
                talkBackLabel = "CSV Spreadsheet",
                icon = Icons.Default.GridOn,
                containerColor = Color(0xFF00796B).copy(alpha = 0.15f),
                contentColor = Color(0xFF00695C)
            )
        }
        mimeLower.contains("tab-separated") || nameLower.endsWith(".tsv") -> {
            DocumentFormatInfo(
                badgeText = "TSV",
                talkBackLabel = "TSV Spreadsheet",
                icon = Icons.Default.GridOn,
                containerColor = Color(0xFF00796B).copy(alpha = 0.15f),
                contentColor = Color(0xFF00695C)
            )
        }
        mimeLower.contains("word") || mimeLower.contains("msword") || nameLower.endsWith(".docx") || nameLower.endsWith(".doc") -> {
            DocumentFormatInfo(
                badgeText = "DOCX",
                talkBackLabel = "Word Document",
                icon = Icons.AutoMirrored.Filled.Article,
                containerColor = Color(0xFF2B579A).copy(alpha = 0.15f),
                contentColor = Color(0xFF1E3F70)
            )
        }
        mimeLower.contains("pdf") || nameLower.endsWith(".pdf") -> {
            DocumentFormatInfo(
                badgeText = "PDF",
                talkBackLabel = "PDF Document",
                icon = Icons.Default.PictureAsPdf,
                containerColor = Color(0xFFD32F2F).copy(alpha = 0.15f),
                contentColor = Color(0xFFB71C1C)
            )
        }
        mimeLower.contains("text/plain") || nameLower.endsWith(".txt") || nameLower.endsWith(".log") -> {
            DocumentFormatInfo(
                badgeText = "TXT",
                talkBackLabel = "Plain Text Document",
                icon = Icons.AutoMirrored.Filled.Subject,
                containerColor = Color(0xFF546E7A).copy(alpha = 0.15f),
                contentColor = Color(0xFF37474F)
            )
        }
        else -> {
            DocumentFormatInfo(
                badgeText = "DOC",
                talkBackLabel = "Document",
                icon = Icons.Default.Description,
                containerColor = Color(0xFF5C6BC0).copy(alpha = 0.15f),
                contentColor = Color(0xFF3949AB)
            )
        }
    }
}

@Composable
private fun DocumentRecordCard(
    record: DocumentRecord,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val formatInfo = remember(record.displayName, record.mimeType) {
        resolveDocumentFormat(record.displayName, record.mimeType)
    }

    val formattedTime = remember(record.lastOpenedTimestamp) {
        formatRelativeTime(record.lastOpenedTimestamp)
    }
    val formattedSize = remember(record.sizeBytes, record.isAsset) {
        if (record.isAsset) "Embedded asset"
        else if (record.sizeBytes > 0) formatFileSize(record.sizeBytes)
        else "0 B"
    }

    val isSpreadsheet = formatInfo.badgeText in listOf("EXCEL", "CSV", "TSV")
    val positionDesc = if (record.lastReadPage > 1) {
        if (isSpreadsheet) " Last viewed at sheet ${record.lastReadPage}."
        else " Last read at page ${record.lastReadPage}."
    } else ""
    val a11yDescription = "${formatInfo.talkBackLabel}: ${record.displayName}, format ${formatInfo.badgeText}, size: $formattedSize, opened $formattedTime.$positionDesc Double tap to read."

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Open ${record.displayName}",
                        onClick = onClick
                    )
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = a11yDescription
                    }
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(formatInfo.containerColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = formatInfo.icon,
                        contentDescription = null,
                        tint = formatInfo.contentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = formatInfo.containerColor,
                            modifier = Modifier.padding(end = 6.dp)
                        ) {
                            Text(
                                text = formatInfo.badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = formatInfo.contentColor,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = record.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formattedSize,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (record.lastReadPage > 1 || record.lastReadNodeIndex > 0) {
                            Text(
                                text = " • ",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                            val pageOrSheetLabel = if (isSpreadsheet) "Sheet ${record.lastReadPage}" else "Page ${record.lastReadPage}"
                            Text(
                                text = pageOrSheetLabel,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Text(
                            text = " • ",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Text(
                            text = formattedTime,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove ${record.displayName} from library",
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    onSelectDocumentClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Your Library is Empty",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Documents you open will automatically be organized here with instant resume and zero duplicates.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onSelectDocumentClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Browse & Open Document")
            }
        }
    }
}

private fun formatRelativeTime(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    val seconds = diff / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24

    return when {
        diff < 60_000 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        hours < 24 -> "$hours hr ago"
        days == 1L -> "Yesterday"
        days < 7 -> "$days days ago"
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestamp))
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
        else -> "$bytes B"
    }
}
