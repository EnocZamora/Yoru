package com.zeki.yoru.core

import android.net.Uri
import com.zeki.yoru.extractors.GenericHtmlExtractor
import com.zeki.yoru.extractors.JkAnimeExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.Normalizer
import java.util.Locale

data class SourceTestResult(
    val ok: Boolean,
    val adapterLabel: String,
    val requestedUrl: String,
    val finalUrl: String?,
    val httpCode: Int?,
    val message: String,
)

/**
 * Cadena de resolución por fuente:
 * adaptador específico (si existe) -> extractor HTML genérico configurable
 * -> (a nivel de UI) WebView efímera como respaldo.
 */
object SourceResolver {

    private const val PLACEHOLDER_QUERY = "{query}"
    private const val DEFAULT_JK_TEMPLATE = "/buscar/{query}/"
    private const val DEFAULT_GENERIC_TEMPLATE = "/?s={query}"

    fun resolvedAdapterId(source: Source): String {
        val requested = source.adapterId.trim().lowercase(Locale.ROOT)
        if (requested.isNotEmpty() && requested != AdapterIds.AUTO) return requested
        return if (isJkAnimeHost(source.baseUrl)) AdapterIds.JKANIME else AdapterIds.GENERIC
    }

    fun isJkAnimeHost(baseUrl: String): Boolean {
        val host = baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT)
            ?: return false
        return host == "jkanime.net" || host.endsWith(".jkanime.net") ||
            host == "jkanime.tv" || host.endsWith(".jkanime.tv")
    }

    fun adapterLabel(source: Source): String = when (resolvedAdapterId(source)) {
        AdapterIds.JKANIME -> "JkAnime"
        else -> "HTML genérico"
    }

    fun createExtractor(source: Source): SourceExtractor = when (resolvedAdapterId(source)) {
        AdapterIds.JKANIME -> JkAnimeExtractor(source)
        else -> GenericHtmlExtractor(source)
    }

    fun defaultSearchTemplate(source: Source): String =
        if (resolvedAdapterId(source) == AdapterIds.JKANIME) {
            DEFAULT_JK_TEMPLATE
        } else {
            DEFAULT_GENERIC_TEMPLATE
        }

    fun normalizedBaseUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return withScheme.trimEnd('/')
    }

    fun isValidBaseUrl(raw: String): Boolean =
        normalizedBaseUrl(raw).toHttpUrlOrNull() != null

    fun buildSearchUrl(source: Source, query: String, templateOverride: String? = null): String {
        val base = normalizedBaseUrl(source.baseUrl)
        if (base.isEmpty()) return ""
        val template = templateOverride?.trim().takeUnless { it.isNullOrEmpty() }
            ?: source.searchPathTemplate.trim().takeUnless { it.isEmpty() }
            ?: defaultSearchTemplate(source)
        val encoded = Uri.encode(query.trim())
        val resolvedPath = if (template.contains(PLACEHOLDER_QUERY)) {
            template.replace(PLACEHOLDER_QUERY, encoded)
        } else if (template.contains("%s")) {
            template.replace("%s", encoded)
        } else {
            template.trimEnd('/') + "/" + normalizeSlug(query)
        }
        return resolveAgainst(base, resolvedPath) ?: base
    }

    fun previewSearchUrl(source: Source, templateOverride: String? = null): String =
        buildSearchUrl(source, "anime", templateOverride)

    fun normalizeSlug(raw: String): String {
        val normalized = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .lowercase(Locale.ROOT)
        return normalized
            .replace(Regex("""[^a-z0-9]+"""), "-")
            .trim('-')
            .ifEmpty { "buscar" }
    }

    fun resolveAgainst(baseUrl: String, raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
        ) {
            return value
        }
        val base = normalizedBaseUrl(baseUrl).toHttpUrlOrNull() ?: return value
        return base.resolve(value)?.toString() ?: value
    }

    suspend fun testConnection(source: Source): SourceTestResult = withContext(Dispatchers.IO) {
        val adapter = adapterLabel(source)
        val targetUrl = previewSearchUrl(source)
        if (targetUrl.isBlank()) {
            return@withContext SourceTestResult(
                ok = false,
                adapterLabel = adapter,
                requestedUrl = targetUrl,
                finalUrl = null,
                httpCode = null,
                message = "URL base inválida",
            )
        }
        try {
            val probe = HttpClient.probe(targetUrl, referer = source.baseUrl)
            val code = probe.httpCode
            val ok = code != null && code in 200..399 && probe.error == null
            val summary = if (ok) {
                "Conexión correcta · HTTP ${probe.httpCode} · Adaptador: $adapter"
            } else {
                "Fallo · HTTP ${probe.httpCode ?: "sin respuesta"} · Adaptador: $adapter" +
                    (probe.error?.let { " · $it" } ?: "")
            }
            SourceTestResult(
                ok = ok,
                adapterLabel = adapter,
                requestedUrl = targetUrl,
                finalUrl = probe.finalUrl ?: targetUrl,
                httpCode = probe.httpCode,
                message = summary,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceTestResult(
                ok = false,
                adapterLabel = adapter,
                requestedUrl = targetUrl,
                finalUrl = null,
                httpCode = null,
                message = "Fallo · Adaptador: $adapter · ${e.message ?: "error de red"}",
            )
        }
    }
}
