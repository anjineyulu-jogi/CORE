package com.core.model

/**
 * Metadata associated with an imported document.
 */
data class DocumentMeta(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val documentId: String? = null
) {
    val isPdf: Boolean
        get() = mimeType.equals("application/pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)

    val isDocx: Boolean
        get() = mimeType.equals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            ignoreCase = true
        ) || mimeType.equals("application/msword", ignoreCase = true) || name.endsWith(".docx", ignoreCase = true)

    val isSpreadsheet: Boolean
        get() = mimeType.contains("sheet", ignoreCase = true) ||
            mimeType.contains("excel", ignoreCase = true) ||
            mimeType.contains("csv", ignoreCase = true) ||
            mimeType.contains("tab-separated", ignoreCase = true) ||
            name.endsWith(".xlsx", ignoreCase = true) ||
            name.endsWith(".xlsm", ignoreCase = true) ||
            name.endsWith(".xls", ignoreCase = true) ||
            name.endsWith(".csv", ignoreCase = true) ||
            name.endsWith(".tsv", ignoreCase = true)
}
