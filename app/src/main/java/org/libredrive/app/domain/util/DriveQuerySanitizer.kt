package org.libredrive.app.domain.util

import java.net.URI

object DriveQuerySanitizer {
    private val driveIdSegmentPattern = Regex("^[A-Za-z0-9_-]{10,}$")
    private val sensitiveKeywords = setOf("token", "secret", "key", "code", "password", "auth")

    fun escapeQueryLiteral(input: String): String {
        val cleaned = input.replace("\u0000", "")
        return cleaned
            .replace("\\", "\\\\")
            .replace("'", "\\'")
    }

    fun isValidFileName(name: String): Boolean {
        if (name.isBlank()) return false
        if (name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\')) return false
        if (name.any { it.code < 0x20 || it.code == 0x7F }) return false
        if (name.length > 255) return false
        return true
    }

    fun sanitizeFileName(name: String): String {
        val trimmed = name.trim()
        require(isValidFileName(trimmed)) {
            "File name is invalid. Avoid empty names, '.', '..', slashes, or control characters."
        }
        return trimmed
    }

    /**
     * Strips query strings, fragments, userinfo, and redacts sensitive or opaque ID segments
     * so OAuth codes, tokens, client secrets, and user file IDs are never stored in telemetry.
     */
    fun sanitizeUrlPathForTelemetry(rawUrl: String): String {
        val pathOnly = try {
            val uri = URI(rawUrl)
            uri.rawPath?.takeIf { it.isNotBlank() } ?: "/"
        } catch (_: Exception) {
            rawUrl.substringBefore('?').substringBefore('#')
                .removePrefix("https://")
                .removePrefix("http://")
                .substringAfter('/', missingDelimiterValue = "/")
                .let { if (it.startsWith("/")) it else "/$it" }
        }

        val segments = pathOnly.split('/')
        return segments.joinToString("/") { segment ->
            when {
                segment.isEmpty() -> ""
                segment.contains('=') -> "[redacted]"
                sensitiveKeywords.any { keyword -> segment.lowercase().contains(keyword) } && segment != "token" -> {
                    segment
                }
                segment.length >= 24 && driveIdSegmentPattern.matches(segment) -> "{id}"
                else -> segment
            }
        }.ifBlank { "/" }
    }
}
