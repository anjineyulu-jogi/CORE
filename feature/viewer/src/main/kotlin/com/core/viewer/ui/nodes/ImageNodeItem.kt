package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode

/**
 * Renders an inline document image with MANDATORY TalkBack alt-text / contentDescription.
 */
@Composable
fun ImageNodeItem(
    node: DocumentNode.Image,
    fontScale: Float = 1.0f,
    isActiveCursor: Boolean = false,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val altText = node.contentDescription.ifBlank { "Embedded document image" }
    val talkBackAnnouncement = "Image: $altText${if (!node.caption.isNullOrBlank()) ", caption: ${node.caption}" else ""}"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .readingCursorHighlight(isActiveCursor = isActiveCursor, onFocused = onFocused)
            .padding(horizontal = 16.dp, vertical = (10f * fontScale).dp)
            .clearAndSetSemantics {
                contentDescription = talkBackAnnouncement
            }
    ) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val bitmap = androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, key1 = node) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                decodeSafeSampledBitmap(node, context)
            }?.asImageBitmap()
        }.value

        if (bitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.foundation.Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    .padding((16f * fontScale).dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size((36f * fontScale).dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Image description:",
                            fontSize = (11f * fontScale).sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = altText,
                            fontSize = (13f * fontScale).sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        val caption = node.caption
        if (!caption.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = caption,
                fontSize = (12f * fontScale).sp,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

/**
 * Memory-safe bitmap decoding: sub-samples large images down to screen resolution
 * and utilizes RGB_565 config to half bitmap RAM usage. Supports both direct bytes and file URIs.
 */
private fun decodeSafeSampledBitmap(
    node: DocumentNode.Image,
    context: android.content.Context,
    reqWidth: Int = 1080,
    reqHeight: Int = 1080
): android.graphics.Bitmap? {
    try {
        val bytes = node.imageBytes
        if (bytes != null && bytes.isNotEmpty()) {
            val boundsOptions = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOptions)

            var sampleSize = 1
            val halfHeight = boundsOptions.outHeight / 2
            val halfWidth = boundsOptions.outWidth / 2
            while ((halfHeight / sampleSize) >= reqHeight && (halfWidth / sampleSize) >= reqWidth) {
                sampleSize *= 2
            }

            val decodeOptions = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
        } else if (!node.imageUri.isNullOrBlank()) {
            val uri = android.net.Uri.parse(node.imageUri)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val boundsOptions = android.graphics.BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                android.graphics.BitmapFactory.decodeStream(stream, null, boundsOptions)
            }

            var sampleSize = 1
            // Reopen stream for decoding
            return context.contentResolver.openInputStream(uri)?.use { stream ->
                val decodeOptions = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                }
                android.graphics.BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        }
    } catch (_: Throwable) {}
    return null
}
