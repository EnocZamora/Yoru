package com.zeki.yoru.extractors

import android.util.Log
import com.zeki.yoru.core.CatalogCategory
import com.zeki.yoru.core.Episode
import com.zeki.yoru.core.HttpClient
import com.zeki.yoru.core.MediaInfo
import com.zeki.yoru.core.SearchResult
import com.zeki.yoru.core.ServerResolver
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceExtractor
import com.zeki.yoru.core.SourceResolver
import com.zeki.yoru.core.VideoServer
import com.zeki.yoru.core.VideoSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale

/**
 * Extractor HTML genérico configurable. Usa selectores CSS opcionales y
 * heurísticas conservadoras, normaliza URLs/slugs y sigue paginación simple.
 * No requiere JavaScript: si la página no expone datos útiles, la UI ofrece
 * la WebView efímera como respaldo.
 */
class GenericHtmlExtractor(override val source: Source) : SourceExtractor {

    private val config = source.extractorConfig

    override suspend fun search(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        try {
            val url = SourceResolver.buildSearchUrl(source, query)
            if (url.isBlank()) return@withContext emptyList()
            val pages = fetchPages(url, maxPages = MAX_SEARCH_PAGES, referer = source.baseUrl)
            val results = LinkedHashMap<String, SearchResult>()
            for ((pageUrl, doc) in pages) {
                parseResults(doc, pageUrl).forEach { results.putIfAbsent(it.url, it) }
            }
            results.values.take(MAX_RESULTS).toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "search falló: ${e.message}")
            emptyList()
        }
    }

    override suspend fun getCatalogCategories(): List<CatalogCategory> =
        withContext(Dispatchers.IO) {
            val base = source.baseUrl
            val fallbackAll = CatalogCategory(
                id = CATALOG_ALL_ID,
                name = "Todo",
                url = defaultCatalogUrl(),
                section = "all",
            )
            try {
                val html = HttpClient.fetchHtml(defaultCatalogUrl(), referer = source.baseUrl)
                val doc = Jsoup.parse(html, defaultCatalogUrl())
                val categories = LinkedHashMap<String, CatalogCategory>()
                categories[CATALOG_ALL_ID] = fallbackAll
                for (anchor in doc.select("a[href]")) {
                    val href = SourceResolver.resolveAgainst(defaultCatalogUrl(), anchor.attr("href"))
                        ?: continue
                    val lower = href.lowercase(Locale.ROOT)
                    val section = when {
                        lower.contains("genero") || lower.contains("genre") -> "genero"
                        lower.contains("categoria") || lower.contains("category") -> "categoria"
                        lower.contains("tipo") || lower.contains("type") -> "tipo"
                        else -> continue
                    }
                    val label = anchor.text().trim().replace(Regex("""\s+"""), " ")
                    if (label.isEmpty() || label.length > 40) continue
                    val slug = SourceResolver.normalizeSlug(label)
                    val id = "$section:$slug"
                    if (categories.containsKey(id)) continue
                    if (categories.size >= MAX_CATEGORIES) break
                    categories[id] = CatalogCategory(
                        id = id,
                        name = label.replaceFirstChar { char ->
                            if (char.isLowerCase()) char.titlecase(Locale.ROOT)
                            else char.toString()
                        },
                        url = href,
                        isGenre = section == "genero",
                        section = section,
                    )
                }
                if (categories.size <= 1) emptyList() else categories.values.toList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "getCatalogCategories falló: ${e.message}")
                emptyList()
            }
        }

    override suspend fun getCatalog(category: CatalogCategory): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val startUrl = SourceResolver.resolveAgainst(source.baseUrl, category.url)
                ?: return@withContext emptyList()
            try {
                val pages = fetchPages(startUrl, maxPages = MAX_CATALOG_PAGES, referer = source.baseUrl)
                val results = LinkedHashMap<String, SearchResult>()
                for ((pageUrl, doc) in pages) {
                    parseResults(doc, pageUrl).forEach { result ->
                        val withGenre = if (category.isGenre &&
                            result.genres.none { it.equals(category.name, ignoreCase = true) }
                        ) {
                            result.copy(genres = listOf(category.name) + result.genres)
                        } else {
                            result
                        }
                        results.putIfAbsent(result.url, withGenre)
                    }
                }
                results.values.take(MAX_RESULTS).toList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "getCatalog falló (${category.id}): ${e.message}")
                emptyList()
            }
        }

    override suspend fun getMediaInfo(url: String): MediaInfo = withContext(Dispatchers.IO) {
        val resolved = SourceResolver.resolveAgainst(source.baseUrl, url) ?: url
        val pageUrl = SourceResolver.resolveDetailUrl(source, resolved)
        val html = HttpClient.fetchHtml(pageUrl, referer = source.baseUrl)
        val doc = Jsoup.parse(html, pageUrl)
        val title = firstText(doc, listOf(config.detailTitleSelector, config.titleSelector))
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: doc.title().trim().takeIf { it.isNotEmpty() }
            ?: pageUrl.trimEnd('/').substringAfterLast('/')

        val cover = firstAttr(doc, listOf(config.detailCoverSelector, config.coverSelector), "src")
            ?.let { SourceResolver.resolveAgainst(pageUrl, it) }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
                ?.let { SourceResolver.resolveAgainst(pageUrl, it) }
            ?: doc.selectFirst("article img[src], main img[src], .cover img[src], img[src]")
                ?.attr("src")
                ?.let { SourceResolver.resolveAgainst(pageUrl, it) }

        val synopsis = firstText(doc, listOf(config.synopsisSelector))
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")?.trim()

        val episodes = parseEpisodes(doc, pageUrl)
        MediaInfo(
            title = title.trim(),
            coverUrl = cover,
            synopsis = synopsis?.takeIf { it.isNotBlank() },
            episodes = episodes,
        )
    }

    override suspend fun getVideoServers(episodeUrl: String): List<VideoServer> =
        withContext(Dispatchers.IO) {
            val pageUrl = SourceResolver.resolveAgainst(source.baseUrl, episodeUrl) ?: episodeUrl
            val html = HttpClient.fetchHtml(pageUrl, referer = source.baseUrl)
            val doc = Jsoup.parse(html, pageUrl)
            val hits = LinkedHashMap<String, String?>()

            fun addHit(rawUrl: String?, label: String? = null, allowUnknown: Boolean = false) {
                val raw = rawUrl?.trim().orEmpty()
                if (raw.isEmpty()) return
                val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: return
                if (resolved == pageUrl) return
                if (!isLikelyPlayerUrl(resolved) && !(allowUnknown && isUsableCustomServerUrl(resolved))) {
                    return
                }
                val cleanLabel = label?.replace(WHITESPACE_REGEX, " ")?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.take(MAX_SERVER_LABEL_CHARS)
                if (!hits.containsKey(resolved)) {
                    hits[resolved] = cleanLabel
                } else if (hits[resolved].isNullOrBlank() && cleanLabel != null) {
                    hits[resolved] = cleanLabel
                }
            }

            if (config.serverSelector.isNotBlank()) {
                for (element in doc.select(config.serverSelector)) {
                    for (attribute in SERVER_ATTRIBUTES) {
                        val raw = element.attr(attribute)
                        if (raw.isNotBlank()) addHit(raw, allowUnknown = true)
                    }
                    if (element.tagName().equals("a", ignoreCase = true)) {
                        addHit(element.attr("href"), allowUnknown = true)
                    }
                }
            }

            val elements = doc.select(
                "iframe, embed, video, video source, object, " +
                    "[data-src], [data-video], [data-url], [data-embed], [data-player]",
            )
            for (element in elements) {
                val tag = element.tagName().lowercase(Locale.ROOT)
                val playerContext = isPlayerElement(element)
                val attributes = when (tag) {
                    "iframe", "embed", "object" -> listOf("src", "data", "data-src")
                    "video", "source" -> listOf("src", "data-src")
                    else -> SERVER_ATTRIBUTES
                }
                for (attribute in attributes) {
                    val raw = element.attr(attribute)
                    if (raw.isBlank()) continue
                    val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: continue
                    if (resolved == pageUrl) continue
                    if (isLikelyPlayerUrl(resolved) ||
                        (playerContext && isUsableCustomServerUrl(resolved))
                    ) {
                        addHit(resolved)
                    }
                }
            }

            extractStructuredServers(doc, pageUrl) { rawUrl, label ->
                addHit(rawUrl, label)
            }

            val scriptText = doc.select("script")
                .joinToString("\n") { it.data() }
                .replace("\\/", "/")
                .replace("\\u0026", "&")
            for (match in URL_REGEX.findAll(scriptText)) {
                val candidate = match.value.trimEnd(')', ',', ';', '.', ']', '}')
                if (!isLikelyPlayerUrl(candidate)) continue
                addHit(candidate)
            }

            hits.map { (url, label) ->
                VideoServer(
                    name = label ?: ServerResolver.resolveName(url),
                    embedUrl = url,
                    headers = mapOf("Referer" to pageUrl),
                )
            }
        }

    override suspend fun resolveVideo(server: VideoServer): VideoSource? =
        ServerResolver.directVideoSource(server)

    override fun defaultCatalogUrl(): String = source.baseUrl.trimEnd('/') + "/"

    private suspend fun fetchPages(
        startUrl: String,
        maxPages: Int,
        referer: String?,
    ): List<Pair<String, Document>> {
        val pages = ArrayList<Pair<String, Document>>()
        val visited = HashSet<String>()
        var next: String? = startUrl
        var count = 0
        while (!next.isNullOrBlank() && count < maxPages) {
            val cleanUrl = next.substringBefore('#')
            if (!visited.add(cleanUrl)) break
            count++
            val html = try {
                HttpClient.fetchHtml(cleanUrl, referer = referer ?: source.baseUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (pages.isEmpty()) throw e
                Log.w(TAG, "Paginación detenida en ${ServerResolver.safeUrlForLog(cleanUrl)}: ${e.message}")
                break
            }
            val doc = Jsoup.parse(html, cleanUrl)
            pages.add(cleanUrl to doc)
            next = findNextPageUrl(doc, cleanUrl)
        }
        return pages
    }

    private fun findNextPageUrl(doc: Document, pageUrl: String): String? {
        val selectors = buildList {
            if (config.paginationSelector.isNotBlank()) {
                add("${config.paginationSelector} a[href]")
                add(config.paginationSelector)
            }
            add("a[rel=next]")
            add("link[rel=next]")
            add("a.next[href]")
            add(".pagination a.next[href]")
            add(".pager a.next[href]")
            add("a[aria-label=Next]")
        }
        for (selector in selectors) {
            val element = doc.selectFirst(selector) ?: continue
            val raw = element.attr("href").ifBlank { element.attr("data-href") }
            val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: continue
            if (resolved.substringBefore('#') != pageUrl.substringBefore('#')) {
                return resolved
            }
        }
        return null
    }

    private fun parseResults(doc: Document, pageUrl: String): List<SearchResult> {
        val results = LinkedHashMap<String, SearchResult>()
        val blocks = LinkedHashSet<Element>()
        if (config.resultSelector.isNotBlank()) {
            blocks.addAll(doc.select(config.resultSelector))
        } else {
            for (selector in FALLBACK_RESULT_SELECTORS) {
                blocks.addAll(doc.select(selector))
            }
        }

        if (blocks.isEmpty()) {
            // Heurística final: enlaces de contenido con portada, título o texto razonable.
            val scope = doc.selectFirst("main, #main, .content, .catalog, .list, .animes") ?: doc
            for (anchor in scope.select("a[href]")) {
                val parent = anchor.parent() ?: continue
                if (parseResultBlock(parent, anchor, pageUrl) != null) {
                    blocks.add(parent)
                }
                if (blocks.size >= MAX_RESULTS) break
            }
        }

        for (block in blocks) {
            val result = parseResultBlock(block, null, pageUrl) ?: continue
            results.putIfAbsent(result.url, result)
            if (results.size >= MAX_RESULTS) break
        }
        return results.values.toList()
    }

    private fun parseResultBlock(
        block: Element,
        explicitAnchor: Element?,
        pageUrl: String,
    ): SearchResult? {
        val link = explicitAnchor
            ?: selectFirstNonBlank(block, config.linkSelector)
            ?: block.selectFirst("h1 a[href], h2 a[href], h3 a[href], h4 a[href], h5 a[href]")
            ?: block.selectFirst("a[href]")
            ?: return null
        val href = SourceResolver.resolveAgainst(pageUrl, link.attr("href")) ?: return null
        if (!href.startsWith("http://", ignoreCase = true) &&
            !href.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        if (href == pageUrl || isAssetUrl(href)) return null

        val title = firstText(block, listOf(config.titleSelector))
            ?: block.selectFirst("h1, h2, h3, h4, h5, .title")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: link.text().trim().takeIf { it.isNotEmpty() }
            ?: link.attr("title").trim().takeIf { it.isNotEmpty() }
            ?: return null
        if (title.length < 2) return null

        val cover = firstAttr(block, listOf(config.coverSelector), "src")
            ?.let { SourceResolver.resolveAgainst(pageUrl, it) }
            ?: block.selectFirst("img[src], img[data-src], [data-setbg], [data-bg]")?.let { el ->
                val raw = el.attr("src").ifBlank { el.attr("data-src") }
                    .ifBlank { el.attr("data-setbg") }
                    .ifBlank { el.attr("data-bg") }
                SourceResolver.resolveAgainst(pageUrl, raw)
            }
        return SearchResult(
            title = title.replace(Regex("""\s+"""), " ").trim(),
            url = href,
            coverUrl = cover,
            sourceName = source.name,
        )
    }

    private suspend fun parseEpisodes(doc: Document, pageUrl: String): List<Episode> {
        val direct = extractEpisodes(doc, pageUrl)
        if (direct.isNotEmpty()) {
            Log.d(
                TAG,
                "parseEpisodes url=${ServerResolver.safeUrlForLog(pageUrl)} " +
                    "origen=html episodios=${direct.size}",
            )
            return direct
        }

        val watchUrl = findWatchPageUrl(doc, pageUrl)
        if (!watchUrl.isNullOrBlank() && watchUrl != pageUrl) {
            try {
                val html = HttpClient.fetchHtml(watchUrl, referer = pageUrl)
                val watchDoc = Jsoup.parse(html, watchUrl)
                val followed = extractEpisodes(watchDoc, watchUrl)
                if (followed.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "parseEpisodes url=${ServerResolver.safeUrlForLog(pageUrl)} " +
                            "destino=${ServerResolver.safeUrlForLog(watchUrl)} " +
                            "origen=enlace episodios=${followed.size}",
                    )
                    return followed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "parseEpisodes no pudo seguir ${ServerResolver.safeUrlForLog(watchUrl)}: ${e.message}",
                )
            }
        }

        Log.d(
            TAG,
            "parseEpisodes url=${ServerResolver.safeUrlForLog(pageUrl)} origen=html episodios=0",
        )
        return emptyList()
    }

    private fun extractEpisodes(doc: Document, pageUrl: String): List<Episode> {
        val episodes = LinkedHashMap<String, Episode>()

        fun collectAnchors(elements: Collection<Element>, requireEpisodeShape: Boolean) {
            for (element in elements) {
                if (episodes.size >= MAX_RESULTS) break
                val anchor = if (element.tagName().equals("a", ignoreCase = true)) {
                    element
                } else {
                    element.selectFirst("a[href]") ?: continue
                }
                val rawHref = SourceResolver.resolveAgainst(pageUrl, anchor.attr("href")) ?: continue
                if (!rawHref.startsWith("http://", ignoreCase = true) &&
                    !rawHref.startsWith("https://", ignoreCase = true)
                ) {
                    continue
                }
                val href = SourceResolver.resolveEpisodeUrl(source, rawHref)
                if (isAssetUrl(href)) continue
                if (href == pageUrl && episodeQueryNumber(href) == null) continue
                val heading = anchor.selectFirst("h1, h2, h3, h4, h5, h6, .title")
                    ?.text()
                    ?.trim()
                    ?.replace(WHITESPACE_REGEX, " ")
                    ?.takeIf { it.isNotEmpty() }
                val rawTitle = (heading ?: anchor.text().trim().replace(WHITESPACE_REGEX, " "))
                    .ifEmpty { episodeLabelFromUrl(href) }
                    .take(MAX_EPISODE_TITLE_CHARS)
                val looksLikeEpisode = !requireEpisodeShape ||
                    isEpisodeUrlForPage(pageUrl, rawHref) ||
                    EPISODE_TEXT_REGEX.containsMatchIn(rawTitle) ||
                    NUMBER_ONLY_REGEX.matches(rawTitle)
                if (!looksLikeEpisode) continue
                val number = parseEpisodeNumber(rawTitle, href)
                episodes.putIfAbsent(href, Episode(title = rawTitle, url = href, number = number))
            }
        }

        if (config.episodeSelector.isNotBlank()) {
            collectAnchors(doc.select(config.episodeSelector), requireEpisodeShape = false)
        }
        if (episodes.isEmpty()) {
            val selectorAnchors = LinkedHashSet<Element>()
            for (selector in FALLBACK_EPISODE_SELECTORS) {
                selectorAnchors.addAll(doc.select(selector))
            }
            collectAnchors(selectorAnchors, requireEpisodeShape = true)
        }
        if (episodes.isEmpty()) {
            val genericAnchors = ArrayList<Element>()
            for (anchor in doc.select("a[href]")) {
                val resolved = SourceResolver.resolveAgainst(pageUrl, anchor.attr("href")) ?: continue
                val title = anchor.text().trim().replace(WHITESPACE_REGEX, " ")
                if (isEpisodeUrlForPage(pageUrl, resolved) ||
                    EPISODE_TEXT_REGEX.containsMatchIn(title)
                ) {
                    genericAnchors.add(anchor)
                }
            }
            collectAnchors(genericAnchors, requireEpisodeShape = true)
        }
        if (episodes.isEmpty()) {
            val canonicalUrl = canonicalUrlFor(doc, pageUrl)
            for (episode in parseEmbeddedEpisodes(doc, pageUrl, canonicalUrl)) {
                episodes.putIfAbsent(episode.url, episode)
            }
        }
        return episodes.values.sortedWith(
            compareBy<Episode> { it.number ?: Float.MAX_VALUE }
                .thenBy { it.url },
        )
    }

    private fun findWatchPageUrl(doc: Document, pageUrl: String): String? {
        val currentClean = pageUrl.substringBefore('#')
        for (anchor in doc.select("a[href]")) {
            val raw = anchor.attr("href")
            if (raw.isBlank()) continue
            val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: continue
            if (resolved == currentClean || isAssetUrl(resolved)) continue
            if (!sameOrigin(pageUrl, resolved)) continue
            val parsed = resolved.toHttpUrlOrNull() ?: continue
            if (WATCH_PATH_REGEX.containsMatchIn(parsed.encodedPath)) {
                return resolved
            }
        }
        return null
    }

    private fun canonicalUrlFor(doc: Document, pageUrl: String): String {
        val raw = doc.selectFirst("link[rel=canonical]")?.attr("href")?.trim().orEmpty()
        if (raw.isEmpty()) return pageUrl
        val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: return pageUrl
        if (!sameOrigin(pageUrl, resolved)) return pageUrl
        val pagePath = pageUrl.toHttpUrlOrNull()?.encodedPath?.trimEnd('/') ?: return pageUrl
        val canonicalPath = resolved.toHttpUrlOrNull()?.encodedPath?.trimEnd('/') ?: return pageUrl
        return if (canonicalPath == pagePath) resolved else pageUrl
    }

    private fun isNumericChildOfPage(pageUrl: String, candidateUrl: String): Boolean {
        val page = pageUrl.toHttpUrlOrNull() ?: return false
        val candidate = candidateUrl.toHttpUrlOrNull() ?: return false
        if (page.scheme != candidate.scheme || page.host != candidate.host ||
            page.port != candidate.port
        ) {
            return false
        }
        val basePath = page.encodedPath.trimEnd('/')
        val candidatePath = candidate.encodedPath.trimEnd('/')
        if (basePath.isEmpty() || !candidatePath.startsWith("$basePath/")) return false
        val remainder = candidatePath.removePrefix("$basePath/")
        return NUMERIC_SEGMENT_REGEX.matches(remainder)
    }

    private fun isEpisodeUrlForPage(pageUrl: String, candidateUrl: String): Boolean {
        if (!sameOrigin(pageUrl, candidateUrl)) return false
        if (isNumericChildOfPage(pageUrl, candidateUrl)) return true
        val candidate = candidateUrl.toHttpUrlOrNull() ?: return false
        if (EPISODE_PATH_REGEX.containsMatchIn(candidate.encodedPath)) return true
        return episodeQueryNumber(candidateUrl) != null
    }

    private fun sameOrigin(firstUrl: String, secondUrl: String): Boolean {
        val first = firstUrl.toHttpUrlOrNull() ?: return false
        val second = secondUrl.toHttpUrlOrNull() ?: return false
        return first.scheme == second.scheme &&
            first.host == second.host &&
            first.port == second.port
    }

    private fun parseEmbeddedEpisodes(
        doc: Document,
        pageUrl: String,
        canonicalUrl: String,
    ): List<Episode> {
        val result = LinkedHashMap<String, Episode>()
        for (script in doc.select("script")) {
            if (result.size >= MAX_RESULTS) break
            val rawScript = script.data()
            if (rawScript.isEmpty() ||
                rawScript.length > MAX_SCRIPT_SCAN_CHARS ||
                !rawScript.contains("episodes", ignoreCase = true)
            ) {
                continue
            }
            val scriptText = decodePayloadText(rawScript)
            var searchFrom = 0
            var blocks = 0
            while (searchFrom < scriptText.length &&
                blocks < MAX_EMBEDDED_BLOCKS &&
                result.size < MAX_RESULTS
            ) {
                val match = EMBEDDED_EPISODES_START_REGEX.find(scriptText, searchFrom) ?: break
                val openIndex = match.range.last
                searchFrom = openIndex + 1
                val end = findBalancedEnd(scriptText, openIndex, '[', ']')
                if (end < 0) continue
                searchFrom = end
                blocks++
                val block = scriptText.substring(openIndex + 1, end - 1)
                if (block.length > MAX_EMBEDDED_EPISODES_BLOCK) continue
                parseEmbeddedBlock(block, pageUrl, canonicalUrl, result)
            }
        }
        return result.values.toList()
    }

    private fun parseEmbeddedBlock(
        block: String,
        pageUrl: String,
        canonicalUrl: String,
        target: LinkedHashMap<String, Episode>,
    ) {
        var index = 0
        val length = block.length
        while (index < length && target.size < MAX_RESULTS) {
            while (index < length && (block[index].isWhitespace() || block[index] == ',')) index++
            if (index >= length) break
            val start = index
            val first = block[index]
            val endExclusive: Int
            if (first == '{' || first == '[') {
                val close = if (first == '{') '}' else ']'
                val balancedEnd = findBalancedEnd(block, index, first, close)
                if (balancedEnd < 0) {
                    index++
                    continue
                }
                endExclusive = balancedEnd
            } else {
                var cursor = index
                var quote: Char? = null
                var escaped = false
                while (cursor < length) {
                    val c = block[cursor]
                    if (quote != null) {
                        when {
                            escaped -> escaped = false
                            c == '\\' -> escaped = true
                            c == quote -> quote = null
                        }
                    } else {
                        if (c == '"' || c == '\'' || c == '`') {
                            quote = c
                        } else if (c == ',') {
                            break
                        }
                    }
                    cursor++
                }
                endExclusive = cursor
            }
            val entry = block.substring(start, endExclusive).trim()
            index = endExclusive
            if (entry.isNotEmpty()) {
                parseEmbeddedEntry(entry, pageUrl, canonicalUrl, target)
            }
        }
    }

    private fun parseEmbeddedEntry(
        entry: String,
        pageUrl: String,
        canonicalUrl: String,
        target: LinkedHashMap<String, Episode>,
    ) {
        val isObject = entry.startsWith("{")
        val isArray = entry.startsWith("[")
        var numberText: String? = null
        var explicitUrl: String? = null
        var title: String? = null

        if (isObject) {
            numberText = EMBEDDED_NUMBER_FIELD_REGEX.find(entry)?.groupValues?.get(1)
            for (match in EMBEDDED_URL_FIELD_REGEX.findAll(entry)) {
                val candidate = resolvePayloadUrl(pageUrl, match.groupValues[1]) ?: continue
                if (isUsableExplicitEpisodeUrl(pageUrl, candidate)) {
                    explicitUrl = candidate
                    break
                }
            }
            title = EMBEDDED_TITLE_FIELD_REGEX.find(entry)?.groupValues?.get(1)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(MAX_EPISODE_TITLE_CHARS)
        } else if (isArray) {
            val inner = entry.removePrefix("[").removeSuffix("]")
            numberText = EMBEDDED_ARRAY_NUMBER_REGEX.find(inner)?.groupValues?.get(1)
            explicitUrl = findEpisodeUrlInQuotedText(entry, pageUrl)
        } else {
            val raw = entry.trim().trim('"', '\'')
            if (NUMERIC_TEXT_REGEX.matches(raw)) {
                numberText = raw
            } else {
                return
            }
        }

        if (explicitUrl == null && isObject) {
            explicitUrl = findEpisodeUrlInQuotedText(entry, pageUrl)
        }

        val urlNumber = explicitUrl?.let { parseEpisodeNumberFromUrl(it) }
        val fieldNumber = numberText?.toFloatOrNull()?.takeIf { it > 0f }
        val number = urlNumber ?: fieldNumber
        val label = number?.let { formatEpisodeNumber(it) } ?: numberText
        val href = explicitUrl ?: label?.let { buildDerivedEpisodeUrl(pageUrl, canonicalUrl, it) } ?: return
        if (href.isBlank() || isAssetUrl(href) || isTrackerUrl(href)) return
        if (!href.startsWith("http://", ignoreCase = true) &&
            !href.startsWith("https://", ignoreCase = true)
        ) {
            return
        }

        val finalTitle = title?.takeIf { it.isNotBlank() }
            ?: label?.let { "Episodio $it" }
            ?: episodeLabelFromUrl(href)
        val finalNumber = number ?: parseEpisodeNumberFromUrl(href)
        target.putIfAbsent(
            href,
            Episode(
                title = finalTitle.take(MAX_EPISODE_TITLE_CHARS),
                url = href,
                number = finalNumber,
            ),
        )
    }

    private fun buildDerivedEpisodeUrl(
        pageUrl: String,
        canonicalUrl: String,
        numberText: String,
    ): String {
        val pageParsed = pageUrl.toHttpUrlOrNull()
        val canonicalParsed = canonicalUrl.toHttpUrlOrNull()
        val usableCanonical = canonicalParsed != null &&
            pageParsed != null &&
            sameOrigin(pageUrl, canonicalUrl) &&
            canonicalParsed.encodedPath.trimEnd('/') == pageParsed.encodedPath.trimEnd('/')
        val templateUrl = if (usableCanonical) canonicalUrl else pageUrl
        val clean = templateUrl.substringBefore('#')
        val queryIndex = clean.indexOf('?')
        if (queryIndex >= 0) {
            val path = clean.substring(0, queryIndex)
            val query = clean.substring(queryIndex + 1)
            var replaced = false
            val parts = query.split('&').map { part ->
                val rawName = part.substringBefore('=')
                val value = if (part.contains('=')) part.substringAfter('=') else ""
                if (!replaced &&
                    EPISODE_QUERY_PARAM_REGEX.matches(rawName) &&
                    NUMERIC_TEXT_REGEX.matches(value)
                ) {
                    replaced = true
                    "$rawName=$numberText"
                } else {
                    part
                }
            }
            if (replaced) return "$path?${parts.joinToString("&")}"
        }
        val basePath = pageUrl.substringBefore('?').substringBefore('#').trimEnd('/')
        return "$basePath/$numberText"
    }

    private fun findEpisodeUrlInQuotedText(text: String, pageUrl: String): String? {
        for (match in QUOTED_STRING_REGEX.findAll(text)) {
            val candidate = resolvePayloadUrl(pageUrl, match.groupValues[1]) ?: continue
            if (!isEpisodeUrlForPage(pageUrl, candidate)) continue
            if (isAssetUrl(candidate) || isTrackerUrl(candidate)) continue
            return candidate
        }
        return null
    }

    private fun resolvePayloadUrl(baseUrl: String, raw: String): String? {
        val cleaned = decodePayloadText(raw.trim())
        if (cleaned.isEmpty()) return null
        val resolved = SourceResolver.resolveAgainst(baseUrl, cleaned) ?: return null
        if (!resolved.startsWith("http://", ignoreCase = true) &&
            !resolved.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return resolved
    }

    private fun decodePayloadText(raw: String): String =
        raw.replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")

    private fun isUsableExplicitEpisodeUrl(pageUrl: String, candidateUrl: String): Boolean {
        if (candidateUrl == pageUrl || isAssetUrl(candidateUrl) || isTrackerUrl(candidateUrl)) {
            return false
        }
        return candidateUrl.startsWith("http://", ignoreCase = true) ||
            candidateUrl.startsWith("https://", ignoreCase = true)
    }

    private fun findBalancedEnd(
        text: String,
        openIndex: Int,
        openChar: Char,
        closeChar: Char,
    ): Int {
        if (openIndex !in text.indices || text[openIndex] != openChar) return -1
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var index = openIndex
        while (index < text.length) {
            if (index - openIndex > MAX_BALANCED_BLOCK_CHARS) return -1
            val c = text[index]
            if (quote != null) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == quote -> quote = null
                }
            } else {
                when (c) {
                    '"', '\'', '`' -> quote = c
                    openChar -> depth++
                    closeChar -> {
                        depth--
                        if (depth == 0) return index + 1
                    }
                }
            }
            index++
        }
        return -1
    }

    private fun extractStructuredServers(
        doc: Document,
        pageUrl: String,
        add: (String, String?) -> Unit,
    ) {
        for (script in doc.select("script")) {
            val rawScript = script.data()
            if (rawScript.isEmpty() || rawScript.length > MAX_SCRIPT_SCAN_CHARS) continue
            val lower = rawScript.lowercase(Locale.ROOT)
            if (!lower.contains("server") &&
                !lower.contains("embed") &&
                !lower.contains("video") &&
                !lower.contains("source") &&
                !lower.contains("player")
            ) {
                continue
            }
            val text = decodePayloadText(rawScript)
            var searchFrom = 0
            var blocks = 0
            while (searchFrom < text.length && blocks < MAX_EMBEDDED_BLOCKS) {
                val keyMatch = STRUCTURED_SERVERS_KEY_REGEX.find(text, searchFrom) ?: break
                searchFrom = keyMatch.range.last + 1
                var openIndex = searchFrom
                while (openIndex < text.length && text[openIndex].isWhitespace()) openIndex++
                if (openIndex >= text.length) break
                val openChar = text[openIndex]
                if (openChar != '[' && openChar != '{') continue
                val closeChar = if (openChar == '[') ']' else '}'
                val end = findBalancedEnd(text, openIndex, openChar, closeChar)
                if (end < 0) continue
                searchFrom = end
                blocks++
                val block = text.substring(openIndex, end)
                var objects = 0
                for (objectMatch in STRUCTURED_SERVER_OBJECT_REGEX.findAll(block)) {
                    objects++
                    if (objects > MAX_STRUCTURED_OBJECTS) break
                    val obj = objectMatch.value
                    val rawUrl = EMBEDDED_URL_FIELD_REGEX.find(obj)?.groupValues?.get(1) ?: continue
                    val label = SERVER_LABEL_FIELD_REGEX.find(obj)?.groupValues?.get(1)
                    val resolved = resolvePayloadUrl(pageUrl, rawUrl) ?: continue
                    add(resolved, label)
                }
            }
        }
    }

    private fun episodeQueryNumber(url: String): Float? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        for (name in parsed.queryParameterNames) {
            if (!EPISODE_QUERY_PARAM_REGEX.matches(name)) continue
            val value = parsed.queryParameter(name) ?: continue
            val number = value.toFloatOrNull() ?: continue
            if (number > 0f) return number
        }
        return null
    }

    private fun parseEpisodeNumberFromUrl(href: String): Float? {
        episodeQueryNumber(href)?.let { return it }
        val last = href.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/')
        return TRAILING_NUMBER_REGEX.find(last)?.groupValues?.get(1)?.toFloatOrNull()
            ?.takeIf { it > 0f }
    }

    private fun parseEpisodeNumber(text: String, href: String): Float? {
        EPISODE_NUMBER_REGEX.find(text)?.groupValues?.get(1)?.toFloatOrNull()
            ?.takeIf { it > 0f }
            ?.let { return it }
        parseEpisodeNumberFromUrl(href)?.let { return it }
        return TRAILING_NUMBER_REGEX.find(text.trim())?.groupValues?.get(1)?.toFloatOrNull()
            ?.takeIf { it > 0f }
    }

    private fun formatEpisodeNumber(number: Float): String {
        val whole = number.toLong()
        return if (number == whole.toFloat()) whole.toString() else number.toString()
    }

    private fun episodeLabelFromUrl(url: String): String {
        val last = url.trimEnd('/').substringAfterLast('/').substringBefore('?')
        return if (last.isBlank()) "Episodio" else last.replace('-', ' ').replace('_', ' ')
    }

    private fun isAssetUrl(url: String): Boolean {
        val path = url.lowercase(Locale.ROOT).substringBefore('?').substringBefore('#')
        return ASSET_EXTENSIONS.any { path.endsWith(it) }
    }

    private fun isTrackerUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return TRACKER_HOSTS.any { lower.contains(it) }
    }

    private fun isUsableCustomServerUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isTrackerUrl(lower)) return false
        val path = lower.substringBefore('?').substringBefore('#')
        if (path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".map")) return false
        if (ASSET_EXTENSIONS.any { path.endsWith(it) } && !ServerResolver.isDirectMediaUrl(lower)) {
            return false
        }
        return true
    }

    private fun isPlayerElement(element: Element): Boolean {
        val tag = element.tagName().lowercase(Locale.ROOT)
        if (tag == "video") return true
        if (element.hasAttr("allowfullscreen")) return true
        val title = element.attr("title")
        val identity = element.className() + " " + element.id() + " " + element.attr("name")
        return PLAYER_ELEMENT_HINT_REGEX.containsMatchIn(title) ||
            PLAYER_ELEMENT_HINT_REGEX.containsMatchIn(identity)
    }

    private fun isLikelyPlayerUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isTrackerUrl(lower)) return false
        val path = lower.substringBefore('?').substringBefore('#')
        if (path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".map")) return false
        if (ASSET_EXTENSIONS.any { path.endsWith(it) } && !ServerResolver.isDirectMediaUrl(lower)) {
            return false
        }
        if (ServerResolver.isDirectMediaUrl(lower)) return true
        if (DOWNLOAD_PATH_HINTS.any { path.contains(it) }) return false
        return PLAYER_PATH_HINTS.any { path.contains(it) }
    }

    private fun selectFirstNonBlank(parent: Element, selector: String): Element? {
        if (selector.isBlank()) return null
        return parent.select(selector).firstOrNull { it.text().isNotBlank() || it.hasAttr("href") }
    }

    private fun firstText(doc: Document, selectors: List<String>): String? {
        for (selector in selectors) {
            if (selector.isBlank()) continue
            val text = doc.selectFirst(selector)?.text()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun firstText(parent: Element, selectors: List<String>): String? {
        for (selector in selectors) {
            if (selector.isBlank()) continue
            val text = parent.selectFirst(selector)?.text()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun firstAttr(doc: Document, selectors: List<String>, attr: String): String? {
        for (selector in selectors) {
            if (selector.isBlank()) continue
            val value = doc.selectFirst(selector)?.attr(attr)?.trim()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun firstAttr(parent: Element, selectors: List<String>, attr: String): String? {
        for (selector in selectors) {
            if (selector.isBlank()) continue
            val value = parent.selectFirst(selector)?.attr(attr)?.trim()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private companion object {
        const val TAG = "GenericHtmlExtractor"
        const val CATALOG_ALL_ID = "all"
        const val MAX_CATEGORIES = 20
        const val MAX_RESULTS = 80
        const val MAX_SEARCH_PAGES = 2
        const val MAX_CATALOG_PAGES = 3
        const val MAX_EMBEDDED_BLOCKS = 8
        const val MAX_EMBEDDED_EPISODES_BLOCK = 200_000
        const val MAX_BALANCED_BLOCK_CHARS = 200_000
        const val MAX_SCRIPT_SCAN_CHARS = 600_000
        const val MAX_STRUCTURED_OBJECTS = 120
        const val MAX_SERVER_LABEL_CHARS = 60
        const val MAX_EPISODE_TITLE_CHARS = 160

        val WHITESPACE_REGEX = Regex("""\s+""")

        val FALLBACK_RESULT_SELECTORS = listOf(
            "article",
            ".anime__item",
            ".anime-item",
            ".anime",
            ".item",
            ".card",
            ".post",
            ".result",
            ".entry",
            "li.item",
        )

        val FALLBACK_EPISODE_SELECTORS = listOf(
            "a[href*='/episodio/']",
            "a[href*='/episode/']",
            "a[href*='/capitulo/']",
            "a[href*='/ver/']",
            ".episodes a[href]",
            ".episodes-list a[href]",
            "#episodes a[href]",
            ".capitulos a[href]",
            ".chapter-list a[href]",
        )

        val EPISODE_TEXT_REGEX = Regex("""(?i)(episodio|cap[ií]tulo|episode|cap\.?)\s*\d+""")
        val EPISODE_PATH_REGEX = Regex("""(?i)/(episodio|episode|capitulo|ver)/""")
        val EPISODE_NUMBER_REGEX =
            Regex("""(?i)(?:episodio|cap[ií]tulo|episode|ep\.?)\s*(\d+(?:\.\d+)?)""")
        val TRAILING_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)$""")
        val NUMERIC_SEGMENT_REGEX = Regex("""\d+(?:\.\d+)?""")
        val NUMERIC_TEXT_REGEX = Regex("""\d+(?:\.\d+)?""")
        val NUMBER_ONLY_REGEX = Regex("""\d+(?:\.\d+)?""")
        val EPISODE_QUERY_PARAM_REGEX =
            Regex("""(?i)(ep|episode|episodio|cap|capitulo|chapter|ch|e|num|number)""")
        val WATCH_PATH_REGEX = Regex("""(?i)(^|/)(watch|play|player|stream)(/|$)""")

        val EMBEDDED_EPISODES_START_REGEX =
            Regex("""(?i)["']?episodes["']?\s*[:=]\s*\[""")
        val EMBEDDED_NUMBER_FIELD_REGEX = Regex(
            """(?i)(?:^|[^A-Za-z0-9_])["']?(?:episode_number|episodeNumber|number|episode|ep|num|chapter|capitulo)["']?\s*:\s*["']?(\d+(?:\.\d+)?)""",
        )
        val EMBEDDED_URL_FIELD_REGEX = Regex(
            """(?i)(?:^|[^A-Za-z0-9_])["']?(?:watchUrl|watch_url|episodeUrl|episode_url|url|href|link|path|code|src|file|embed)["']?\s*:\s*["']([^"']+)["']""",
        )
        val EMBEDDED_TITLE_FIELD_REGEX = Regex(
            """(?i)(?:^|[^A-Za-z0-9_])["']?(?:title|name)["']?\s*:\s*["']([^"']{1,160})["']""",
        )
        val EMBEDDED_ARRAY_NUMBER_REGEX =
            Regex("""(?:^|,)\s*["']?(\d+(?:\.\d+)?)["']?\s*(?=,|$)""")
        val QUOTED_STRING_REGEX = Regex("""["']([^"']{2,500})["']""")

        val STRUCTURED_SERVERS_KEY_REGEX = Regex(
            """(?i)(?:^|[^A-Za-z0-9_])["']?(?:videos|embeds|servers|sources|players|streams|videoServers|video_servers|videoSources|playerServers)["']?\s*[:=]\s*""",
        )
        val STRUCTURED_SERVER_OBJECT_REGEX = Regex("""\{[^{}]{1,2000}\}""")
        val SERVER_LABEL_FIELD_REGEX = Regex(
            """(?i)(?:^|[^A-Za-z0-9_])["']?(?:title|name|label|server|host)["']?\s*:\s*["']([^"']{1,80})["']""",
        )
        val SERVER_ATTRIBUTES = listOf(
            "src",
            "data-src",
            "data-video",
            "data-url",
            "data-embed",
            "data-player",
        )

        val URL_REGEX = Regex("""https?://[^\s"'<>\\]+""")

        val ASSET_EXTENSIONS = listOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico",
            ".woff", ".woff2", ".ttf", ".otf", ".eot", ".css", ".js",
        )

        val PLAYER_PATH_HINTS = listOf(
            "/embed",
            "/e/",
            "/play/",
            "/player",
            "/jkplayer/",
            "/stream/",
            "/iframe/",
            "/videoembed",
            "/preview",
            "/v/",
        )

        val DOWNLOAD_PATH_HINTS = listOf(
            "/download",
            "/file/",
            "/files/",
        )

        val PLAYER_ELEMENT_HINT_REGEX =
            Regex("""(?i)(player|video|embed|reproductor|episode|episodio|stream|server)""")

        val TRACKER_HOSTS = listOf(
            "doubleclick", "googlesyndication", "google-analytics", "googletagmanager",
            "googleadservices", "googletagservices", "amazon-adsystem", "adnxs",
            "facebook.com/plugins", "disqus", "recaptcha", "cloudflareinsights",
            "adtng", "exoclick", "juicyads", "popads", "propellerads", "adsterra",
            "highperformanceformat", "onclickads", "mgid", "taboola", "outbrain",
            "criteo", "pubmatic", "rubiconproject", "openx", "revcontent",
            "bidvertiser", "hilltopads", "clickadu", "adcash",
        )
    }
}
