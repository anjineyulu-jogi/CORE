package com.core.parser.api

/**
 * Exception thrown when document parsing fails or unsupported formats are encountered.
 */
class ParserException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)
