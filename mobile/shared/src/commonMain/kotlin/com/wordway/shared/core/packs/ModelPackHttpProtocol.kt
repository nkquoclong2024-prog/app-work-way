package com.wordway.shared.core.packs

import com.wordway.shared.core.CoreError
import kotlin.math.roundToInt

internal data class ParsedContentRange(
    val start: Long,
    val end: Long?,
    val total: Long?,
)

internal data class ParsedHttpUrl(
    val scheme: String,
    val authority: String,
    val path: String,
    val query: String?,
) {
    fun toUrlString(): String =
        buildString {
            append(scheme)
            append("://")
            append(authority)
            append(path)
            if (query != null) {
                append('?')
                append(query)
            }
        }
}

/**
 * Pure-Kotlin HTTP URL validation, RFC 3986 relative `Location` redirect resolution,
 * `Content-Range` parsing, and display formatting shared identically by Android and iOS.
 */
internal object ModelPackHttpProtocol {
    const val MAX_REDIRECT_HOPS = 8
    const val HTTP_OK = 200
    const val HTTP_PARTIAL = 206
    const val HTTP_RANGE_NOT_SATISFIABLE = 416
    const val USER_AGENT = "Wordway/1.0.0"

    val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

    fun parseHttpUrl(rawUrl: String): ParsedHttpUrl? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.code <= 0x20 || it.code == 0x7F }) {
            return null
        }
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null

        val withoutFragment = trimmed.substring(schemeEnd + 3).substringBefore('#')
        val queryIdx = withoutFragment.indexOf('?')
        val authorityAndPath = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val query = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else null

        val slashIdx = authorityAndPath.indexOf('/')
        val authority = if (slashIdx >= 0) authorityAndPath.substring(0, slashIdx) else authorityAndPath
        if (authority.isEmpty() || authority.startsWith("@") || authority.endsWith("@")) {
            return null
        }
        val hostPart = authority.substringAfter('@').substringBefore(':')
        if (hostPart.isEmpty()) return null

        val path =
            if (slashIdx >= 0) {
                authorityAndPath.substring(slashIdx)
            } else {
                "/"
            }
        return ParsedHttpUrl(
            scheme = scheme,
            authority = authority,
            path = path,
            query = query,
        )
    }

    fun isHttpOrHttpsUrl(rawUrl: String): Boolean = parseHttpUrl(rawUrl) != null

    /**
     * Resolves [location] against [baseUrl] per RFC 3986 §5.2 and enforces `http`/`https` scheme.
     * Returns `null` when [location] is invalid or redirects to a disallowed scheme.
     */
    fun resolveRedirectUrl(
        baseUrl: String,
        location: String,
    ): String? {
        val base = parseHttpUrl(baseUrl) ?: return null
        val loc = location.trim()
        if (loc.isEmpty() || loc.any { it.code <= 0x20 || it.code == 0x7F }) {
            return null
        }
        val locNoFrag = loc.substringBefore('#')

        // 1. Explicit scheme (e.g. https://..., http://..., file://..., ftp://...)
        val schemeDelim = locNoFrag.indexOf(':')
        val firstSlash = locNoFrag.indexOf('/')
        val firstQuery = locNoFrag.indexOf('?')
        val hasScheme =
            schemeDelim > 0 &&
                (firstSlash < 0 || schemeDelim < firstSlash) &&
                (firstQuery < 0 || schemeDelim < firstQuery) &&
                locNoFrag.substring(0, schemeDelim).all { it.isLetterOrDigit() || it in "+-." }
        if (hasScheme) {
            return parseHttpUrl(locNoFrag)?.toUrlString()
        }

        // 2. Protocol-relative (//cdn.example.com/path)
        if (locNoFrag.startsWith("//")) {
            return parseHttpUrl("${base.scheme}:$locNoFrag")?.toUrlString()
        }

        // 3. Query-only (?token=xyz)
        if (locNoFrag.startsWith("?")) {
            val resolved = base.copy(query = locNoFrag.substring(1))
            return resolved.toUrlString()
        }

        // 4. Root-relative (/path) or path-relative (../other/file)
        val queryIdx = locNoFrag.indexOf('?')
        val rawPath = if (queryIdx >= 0) locNoFrag.substring(0, queryIdx) else locNoFrag
        val newQuery = if (queryIdx >= 0) locNoFrag.substring(queryIdx + 1) else null

        val mergedPath =
            if (rawPath.startsWith("/")) {
                rawPath
            } else {
                val baseDir =
                    if (base.path.contains('/')) {
                        base.path.substringBeforeLast('/') + "/"
                    } else {
                        "/"
                    }
                baseDir + rawPath
            }
        val normalizedPath = removeDotSegments(mergedPath)
        val candidate =
            ParsedHttpUrl(
                scheme = base.scheme,
                authority = base.authority,
                path = normalizedPath,
                query = newQuery,
            ).toUrlString()
        return parseHttpUrl(candidate)?.toUrlString()
    }

    /**
     * RFC 3986 §5.2.4 dot-segment normalization.
     */
    private fun removeDotSegments(path: String): String {
        val output = mutableListOf<String>()
        val rawSegments = path.split('/')
        val trailingSlash = path.endsWith("/") || path.endsWith("/.") || path.endsWith("/..")
        for (segment in rawSegments) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (output.isNotEmpty()) output.removeAt(output.lastIndex)
                else -> output.add(segment)
            }
        }
        return buildString {
            append('/')
            append(output.joinToString("/"))
            if (trailingSlash && output.isNotEmpty()) {
                append('/')
            }
        }
    }

    fun parseContentRange(header: String?): ParsedContentRange? {
        if (header.isNullOrBlank()) return null
        val trimmed = header.trim()
        if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
        val spec = trimmed.substring(6).trim()
        val slashIdx = spec.indexOf('/')
        if (slashIdx <= 0) return null
        val rangePart = spec.substring(0, slashIdx).trim()
        val totalPart = spec.substring(slashIdx + 1).trim()
        val dashIdx = rangePart.indexOf('-')
        if (dashIdx <= 0) return null
        val start = rangePart.substring(0, dashIdx).toLongOrNull() ?: return null
        if (start < 0L) return null
        val end = rangePart.substring(dashIdx + 1).toLongOrNull()
        val total = if (totalPart == "*") null else totalPart.toLongOrNull()
        return ParsedContentRange(start = start, end = end, total = total)
    }

    fun formatCoreErrorVi(error: CoreError): String =
        when (error) {
            is CoreError.WifiRequiredForModelPack ->
                "Cần kết nối Wi-Fi để tải gói model (hoặc bật tùy chọn cho phép tải qua 4G/5G)."
            is CoreError.InsufficientStorageForModelPack -> {
                val neededMb = formatOneDecimal(error.requiredBytes.toDouble() / (1024.0 * 1024.0))
                "Bộ nhớ trống không đủ để tải gói model (cần thêm $neededMb MB)."
            }
            is CoreError.ModelPackChecksumMismatch ->
                "Tệp tải về bị lỗi kiểm tra SHA-256 — nhấn thử lại."
            is CoreError.ModelPackNotFound ->
                "Không tìm thấy gói AI '${error.packId}'."
            is CoreError.InvalidModelPack -> error.reason
            else -> "Không thể thực hiện thao tác trên gói AI."
        }

    fun formatBenchmarkSummaryVi(
        metrics: OfflineBenchmarkMetrics,
        passed: Boolean,
    ): String {
        val statusVi =
            if (passed) {
                "chạy mượt ngoại tuyến"
            } else {
                "phản hồi hơi chậm trên máy này"
            }
        val tps = formatOneDecimal(metrics.decodeTokensPerSec)
        return "Đo xong: phản hồi đầu ${metrics.ttftMs} ms · $tps tok/s ($statusVi)."
    }

    fun formatOneDecimal(value: Double): String {
        val scaled = (value * 10.0).roundToInt()
        val whole = scaled / 10
        val frac = kotlin.math.abs(scaled % 10)
        return "$whole.$frac"
    }
}
