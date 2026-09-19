package com.core.model

/**
 * Metadata associated with an imported document.
 */
data class DocumentMeta(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long = 0L
) {
    val isPdf: Boolean
        get() = mimeType.equals("application/pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)

    val isDocx: Boolean
        get() = mimeType.equals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            ignoreCase = true
        ) || mimeType.equals("application/msword", ignoreCase = true) || name.endsWith(".docx", ignoreCase = true)
}
