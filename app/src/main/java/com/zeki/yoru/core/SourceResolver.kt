package com.zeki.yoru.core

import android.net.Uri
import com.zeki.yoru.extractors.GenericHtmlExtractor
import com.zeki.yoru.extractors.JkAnimeExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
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

data class SourceCompatibilityResult(
    val status: SourceHealthStatus,
    val reason: String,
    val httpCode: Int?,
    val elapsedMs: Long,
    val finalUrl: String?,
)

data class SearchTemplateDetection(
    val template: String,
    val queryParam: String,
    val formAction: String,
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

    fun suggestedSourceName(rawBaseUrl: String): String {
        val host = normalizedBaseUrl(rawBaseUrl).toHttpUrlOrNull()?.host
            ?.lowercase(Locale.ROOT)
            ?: return ""
        val label = host.removePrefix("www.").substringBefore('.')
        if (label.isBlank()) return ""
        return label.split('-', '_').filter { it.isNotBlank() }.joinToString(" ") { token ->
            token.replaceFirstChar { char ->
                if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString()
            }
        }
    }

    /**
     * Detecta un formulario de búsqueda GET en la portada y devuelve una
     * plantilla con {query}. No ejecuta JavaScript ni guarda nada.
     */
    suspend fun detectSearchTemplate(baseUrl: String): SearchTemplateDetection? =
        withContext(Dispatchers.IO) {
            val base = normalizedBaseUrl(baseUrl)
            if (!isValidBaseUrl(base)) return@withContext null
            val html = HttpClient.fetchHtml(base, referer = base)
            val doc = Jsoup.parse(html, base)
            findSearchTemplate(doc, base)
        }

    private fun findSearchTemplate(doc: org.jsoup.nodes.Document, baseUrl: String): SearchTemplateDetection? {
        var best: SearchTemplateDetection? = null
        var bestScore = 0
        for (form in doc.select("form")) {
            val method = form.attr("method").trim().lowercase(Locale.ROOT)
            if (method.isNotEmpty() && method != "get") continue
            val rawAction = form.attr("action").trim()
            if (rawAction.startsWith("javascript:", ignoreCase = true)) continue
            val resolvedAction = resolveAgainst(baseUrl, rawAction.ifEmpty { baseUrl }) ?: continue
            if (!resolvedAction.startsWith("http://", ignoreCase = true) &&
                !resolvedAction.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            if (resolvedAction.toHttpUrlOrNull() == null) continue
            val formHint = (
                rawAction + " " + form.id() + " " + form.className() + " " + form.attr("role")
            ).lowercase(Locale.ROOT)
            val formLooksSearch = SEARCH_INPUT_HINT_REGEX.containsMatchIn(formHint)
            for (input in form.select("input")) {
                val name = input.attr("name").trim()
                if (name.isEmpty() || name.length > 40) continue
                val type = input.attr("type").trim().lowercase(Locale.ROOT)
                if (type in IGNORED_SEARCH_INPUT_TYPES) continue
                val nameLower = name.lowercase(Locale.ROOT)
                val idLower = input.id().lowercase(Locale.ROOT)
                val placeholderLower = input.attr("placeholder").lowercase(Locale.ROOT)
                val ariaLower = input.attr("aria-label").lowercase(Locale.ROOT)
                var score = 0
                if (type == "search") score += 5
                if (nameLower in SEARCH_PARAM_NAMES) {
                    score += 5
                } else if (SEARCH_INPUT_HINT_REGEX.containsMatchIn(nameLower)) {
                    score += 3
                }
                if (SEARCH_INPUT_HINT_REGEX.containsMatchIn(placeholderLower)) score += 2
                if (SEARCH_INPUT_HINT_REGEX.containsMatchIn(ariaLower)) score += 1
                if (idLower == "search" || idLower.contains("search") || idLower.contains("buscar")) {
                    score += 1
                }
                if (formLooksSearch) score += 2
                if (NON_SEARCH_INPUT_HINT_REGEX.containsMatchIn(nameLower) ||
                    NON_SEARCH_INPUT_HINT_REGEX.containsMatchIn(idLower)
                ) {
                    score -= 5
                }
                if (type.isEmpty() || type == "text" || type == "search") {
                    score += 1
                } else {
                    score -= 3
                }
                if (score < 2 || score <= bestScore) continue
                val template = buildSearchTemplate(baseUrl, resolvedAction, name) ?: continue
                bestScore = score
                best = SearchTemplateDetection(
                    template = template,
                    queryParam = name,
                    formAction = resolvedAction,
                )
            }
        }
        return best
    }

    private fun buildSearchTemplate(
        baseUrl: String,
        actionUrl: String,
        inputName: String,
    ): String? {
        val action = actionUrl.toHttpUrlOrNull() ?: return null
        val base = baseUrl.toHttpUrlOrNull()
        val cleanAction = actionUrl.substringBefore('#')
        val existingQuery = cleanAction.substringAfter('?', "")
        val encodedName = Uri.encode(inputName)
        val parts = existingQuery.split('&').filter { part ->
            val rawName = part.substringBefore('=')
            part.isNotBlank() && rawName != encodedName && rawName != inputName
        }.toMutableList()
        parts.add("$encodedName={query}")
        val query = parts.joinToString("&")
        val sameOrigin = base != null &&
            base.scheme == action.scheme &&
            base.host == action.host &&
            base.port == action.port
        val basePart = if (sameOrigin) {
            action.encodedPath.ifEmpty { "/" }
        } else {
            cleanAction.substringBefore('?')
        }
        return "$basePart?$query"
    }

    /**
     * Semáforo manual de compatibilidad (nunca se ejecuta solo):
     * VERDE = HTML parseable + señal de media directa; ÁMBAR = estructura OK
     * pero depende de embed/WebView; ROJO = SPA vacía, bloqueo, error HTTP o
     * timeout. Usa un cliente acotado y cancelable.
     */
    suspend fun probeCompatibility(source: Source): SourceCompatibilityResult =
        withContext(Dispatchers.IO) {
            val base = normalizedBaseUrl(source.baseUrl)
            if (base.isBlank() || !isValidBaseUrl(base)) {
                return@withContext SourceCompatibilityResult(
                    status = SourceHealthStatus.RED,
                    reason = "URL base inválida",
                    httpCode = null,
                    elapsedMs = 0L,
                    finalUrl = null,
                )
            }
            try {
                val result = HttpClient.compatFetch(base, referer = source.baseUrl)
                val code = result.httpCode
                val started = result.elapsedMs
                if (code == null) {
                    val rawError = result.error.orEmpty().lowercase(Locale.ROOT)
                    val timedOut = rawError.contains("timeout") || rawError.contains("timed out")
                    return@withContext SourceCompatibilityResult(
                        status = SourceHealthStatus.RED,
                        reason = if (timedOut) "Tiempo de espera agotado" else "Error de red: ${result.error ?: "sin respuesta"}",
                        httpCode = null,
                        elapsedMs = started,
                        finalUrl = result.finalUrl,
                    )
                }
                if (code !in 200..299) {
                    val suffix = if (result.blockedHint) " · bloqueo/captcha" else ""
                    return@withContext SourceCompatibilityResult(
                        status = SourceHealthStatus.RED,
                        reason = "HTTP $code$suffix",
                        httpCode = code,
                        elapsedMs = started,
                        finalUrl = result.finalUrl,
                    )
                }
                if (result.blockedHint) {
                    return@withContext SourceCompatibilityResult(
                        status = SourceHealthStatus.RED,
                        reason = "Bloqueo o captcha detectado",
                        httpCode = code,
                        elapsedMs = started,
                        finalUrl = result.finalUrl,
                    )
                }
                val body = result.body.orEmpty()
                if (body.isBlank()) {
                    return@withContext SourceCompatibilityResult(
                        status = SourceHealthStatus.RED,
                        reason = "Respuesta vacía",
                        httpCode = code,
                        elapsedMs = started,
                        finalUrl = result.finalUrl,
                    )
                }
                val doc = Jsoup.parse(body, result.finalUrl ?: base)
                val lower = body.lowercase(Locale.ROOT)
                val scripts = doc.select("script").joinToString("\n") { it.data() }
                val staticVars = scripts.contains("window.__") ||
                    scripts.contains("__NEXT_DATA__") ||
                    scripts.contains("__NUXT__") ||
                    lower.contains("application/ld+json") ||
                    Regex("""(?:var|const|let)\s+\w+\s*=""").containsMatchIn(scripts)
                val links = doc.select("a[href]").size
                val forms = doc.select("form").size
                val textLength = doc.body()?.text()?.trim()?.length ?: 0
                val parseable = links >= 3 || forms > 0 || staticVars || textLength >= 200
                val mediaRegex = Regex(
                    """(?i)(?:https?:)?//[^\s"'<>]+\.(?:m3u8|mp4|webm)(?:\?[^\s"'<>]*)?""",
                )
                val directMedia = doc.select("video, video source, source[src]").isNotEmpty() ||
                    mediaRegex.containsMatchIn(body)
                val spaShell = Regex(
                    """(?i)<div[^>]+id=["'](?:app|root|__next|__nuxt)["']""",
                ).containsMatchIn(body)
                // Un shell SPA con enlaces de navegación sigue siendo vacío si no
                // trae datos estáticos ni media directa en el HTML recibido.
                val emptySpa = spaShell && !staticVars && !directMedia
                val (status, reason) = when {
                    emptySpa ->
                        SourceHealthStatus.RED to "SPA vacía sin datos estáticos"
                    parseable && directMedia ->
                        SourceHealthStatus.GREEN to "HTML estático con señal de media directa"
                    parseable ->
                        SourceHealthStatus.AMBER to "Estructura HTML correcta; requiere embed/WebView"
                    directMedia ->
                        SourceHealthStatus.AMBER to "Media directo aislado sin estructura navegable"
                    else ->
                        SourceHealthStatus.RED to "HTML sin estructura ni datos extraíbles"
                }
                SourceCompatibilityResult(
                    status = status,
                    reason = reason,
                    httpCode = code,
                    elapsedMs = started,
                    finalUrl = result.finalUrl,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SourceCompatibilityResult(
                    status = SourceHealthStatus.RED,
                    reason = "Error: ${e.message ?: e.javaClass.simpleName}",
                    httpCode = null,
                    elapsedMs = 0L,
                    finalUrl = null,
                )
            }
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

    private val SEARCH_INPUT_HINT_REGEX =
        Regex("""(?i)(search|buscar|búsqueda|busqueda|query|keyword|termino|término|consulta)""")
    private val NON_SEARCH_INPUT_HINT_REGEX =
        Regex("""(?i)(token|csrf|nonce|email|password|passwd|user|username|login|captcha|newsletter|subscribe)""")
    private val SEARCH_PARAM_NAMES = setOf(
        "q", "s", "search", "query", "buscar", "keyword", "keywords", "k", "term",
        "termino", "término", "texto",
    )
    private val IGNORED_SEARCH_INPUT_TYPES = setOf(
        "hidden", "submit", "button", "reset", "image", "checkbox", "radio", "file",
        "password", "email", "tel", "number", "date", "datetime-local", "month",
        "week", "time", "color", "range",
    )
}
