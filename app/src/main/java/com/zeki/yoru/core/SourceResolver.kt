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
    val redirected: Boolean,
    val possibleBlock: Boolean,
    val elapsedMs: Long,
    val message: String,
)

/**
 * Cadena de resolución por fuente:
 * adaptador específico (si existe) -> extractor HTML genérico configurable
 * -> (a nivel de UI) WebView efímera como respaldo.
 */
object SourceResolver {

    private const val PLACEHOLDER_QUERY = "{query}"
    private const val PLACEHOLDER_SLUG = "{slug}"
    private const val PLACEHOLDER_PERCENT = "%s"
    private const val DEFAULT_JK_TEMPLATE = "/buscar/{query}/"
    private const val DEFAULT_GENERIC_TEMPLATE = "/?s={query}"
    private val DUPLICATE_SLASH_REGEX = Regex("""/+""")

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

    fun hasOptionalTemplatePlaceholder(rawTemplate: String): Boolean {
        val normalized = normalizeTemplate(rawTemplate)
        return normalized.contains("{url}") ||
            normalized.contains("{id}") ||
            normalized.contains("{slug}")
    }

    fun isOptionalTemplateValid(rawTemplate: String?): Boolean {
        val normalized = normalizeTemplate(rawTemplate.orEmpty())
        return normalized.isEmpty() || hasOptionalTemplatePlaceholder(normalized)
    }

    /**
     * Aplica detailTemplate/episodeTemplate solo si están configuradas.
     * Placeholders soportados: {url}, {id} y {slug}. Sin plantilla no altera la URL.
     */
    fun applyOptionalTemplate(
        baseUrl: String,
        rawTemplate: String,
        rawUrl: String,
    ): String {
        val template = normalizeTemplate(rawTemplate)
        if (template.isEmpty()) return rawUrl
        if (!hasOptionalTemplatePlaceholder(template)) return rawUrl
        val sourceUrl = rawUrl.trim()
        val cleanPath = sourceUrl.substringBefore('?').substringBefore('#').trimEnd('/')
        val segment = cleanPath.substringAfterLast('/').substringBefore('.')
        val id = sourceUrl.toHttpUrlOrNull()?.queryParameter("id")
            ?.takeIf { it.isNotBlank() }
            ?: segment
        val resolved = template
            .replace("{url}", Uri.encode(sourceUrl))
            .replace("{id}", Uri.encode(id))
            .replace("{slug}", normalizeSlug(segment))
        return resolveAgainst(baseUrl, resolved) ?: sourceUrl
    }

    fun resolveDetailUrl(source: Source, rawUrl: String): String =
        applyOptionalTemplate(source.baseUrl, source.extractorConfig.detailTemplate, rawUrl)

    fun resolveEpisodeUrl(source: Source, rawUrl: String): String =
        applyOptionalTemplate(source.baseUrl, source.extractorConfig.episodeTemplate, rawUrl)

    fun normalizeTemplate(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val schemePrefix = when {
            trimmed.startsWith("https://", ignoreCase = true) -> "https://"
            trimmed.startsWith("http://", ignoreCase = true) -> "http://"
            else -> ""
        }
        val rest = if (schemePrefix.isNotEmpty()) trimmed.substring(schemePrefix.length) else trimmed
        return schemePrefix + rest.replace(DUPLICATE_SLASH_REGEX, "/")
    }

    private fun containsTemplatePlaceholder(normalizedTemplate: String): Boolean =
        normalizedTemplate.contains(PLACEHOLDER_QUERY) ||
            normalizedTemplate.contains(PLACEHOLDER_SLUG) ||
            normalizedTemplate.contains(PLACEHOLDER_PERCENT)

    fun hasTemplatePlaceholder(rawTemplate: String): Boolean =
        containsTemplatePlaceholder(normalizeTemplate(rawTemplate))

    fun isTemplateValid(rawTemplate: String?): Boolean {
        val normalized = normalizeTemplate(rawTemplate.orEmpty())
        return normalized.isEmpty() || containsTemplatePlaceholder(normalized)
    }

    fun buildSearchUrl(source: Source, query: String, templateOverride: String? = null): String {
        val base = normalizedBaseUrl(source.baseUrl)
        if (base.isEmpty()) return ""
        val rawTemplate = templateOverride?.trim().takeUnless { it.isNullOrEmpty() }
            ?: source.searchPathTemplate.trim().takeUnless { it.isEmpty() }
            ?: defaultSearchTemplate(source)
        val template = normalizeTemplate(rawTemplate)
        // Sin marcador no se inventa ninguna ruta ni se concatena el slug en silencio.
        if (!containsTemplatePlaceholder(template)) return ""
        val encoded = Uri.encode(query.trim())
        val slug = normalizeSlug(query)
        val resolvedPath = template
            .replace(PLACEHOLDER_QUERY, encoded)
            .replace(PLACEHOLDER_SLUG, slug)
            .replace(PLACEHOLDER_PERCENT, encoded)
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
        val effectiveTemplate = source.searchPathTemplate.trim().takeUnless { it.isEmpty() }
            ?: defaultSearchTemplate(source)
        if (!isTemplateValid(effectiveTemplate)) {
            return@withContext SourceTestResult(
                ok = false,
                adapterLabel = adapter,
                requestedUrl = "",
                finalUrl = null,
                httpCode = null,
                redirected = false,
                possibleBlock = false,
                elapsedMs = 0L,
                message = "Plantilla inválida: falta {query}, {slug} o %s",
            )
        }
        val targetUrl = previewSearchUrl(source)
        if (targetUrl.isBlank()) {
            return@withContext SourceTestResult(
                ok = false,
                adapterLabel = adapter,
                requestedUrl = targetUrl,
                finalUrl = null,
                httpCode = null,
                redirected = false,
                possibleBlock = false,
                elapsedMs = 0L,
                message = "URL base inválida",
            )
        }
        try {
            val probe = HttpClient.probe(targetUrl, referer = source.baseUrl)
            val code = probe.httpCode
            val ok = code != null && code in 200..399 && probe.error == null
            val finalUrl = probe.finalUrl ?: targetUrl
            val redirected = probe.redirected || finalUrl != targetUrl
            val possibleBlock = probe.blockedHint || code == 403 || code == 429 || code == 503
            val summary = if (ok) {
                "Conexión correcta"
            } else {
                "Fallo" + (probe.error?.let { " · $it" } ?: "")
            }
            SourceTestResult(
                ok = ok,
                adapterLabel = adapter,
                requestedUrl = targetUrl,
                finalUrl = finalUrl,
                httpCode = code,
                redirected = redirected,
                possibleBlock = possibleBlock,
                elapsedMs = probe.elapsedMs,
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
                redirected = false,
                possibleBlock = false,
                elapsedMs = 0L,
                message = "Fallo · ${e.message ?: "error de red"}",
            )
        }
    }
}
