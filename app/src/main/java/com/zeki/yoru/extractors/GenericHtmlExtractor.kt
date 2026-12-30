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
            val urls = LinkedHashSet<String>()
            val selectors = buildList {
                if (config.serverSelector.isNotBlank()) add(config.serverSelector)
                add("iframe[src]")
                add("video[src]")
                add("video source[src]")
                add("embed[src]")
                add("[data-src]")
                add("[data-video]")
                add("[data-url]")
                add("[data-embed]")
            }
            for (selector in selectors) {
                for (element in doc.select(selector)) {
                    val candidates = listOf(
                        element.attr("src"),
                        element.attr("data-src"),
                        element.attr("data-video"),
                        element.attr("data-url"),
                        element.attr("data-embed"),
                    )
                    for (raw in candidates) {
                        val resolved = SourceResolver.resolveAgainst(pageUrl, raw) ?: continue
                        if (!isLikelyPlayerUrl(resolved) || resolved == pageUrl) continue
                        urls.add(resolved)
                    }
                }
            }
            val scriptText = doc.select("script").joinToString("\n") { it.data() }
                .replace("\\/", "/")
                .replace("\\u0026", "&")
            for (match in URL_REGEX.findAll(scriptText)) {
                val candidate = match.value.trimEnd(')', ',', ';', '.', ']', '}')
                if (!isLikelyPlayerUrl(candidate)) continue
                SourceResolver.resolveAgainst(pageUrl, candidate)?.let { urls.add(it) }
            }
            urls.map { url ->
                VideoServer(
                    name = ServerResolver.resolveName(url),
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
            // Heurística final: enlaces de contenido con texto razonable.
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
            ?: link.text().trim().takeIf { it.isNotEmpty() }
            ?: link.attr("title").trim().takeIf { it.isNotEmpty() }
            ?: block.selectFirst("h1, h2, h3, h4, h5, .title")?.text()?.trim()?.takeIf { it.isNotEmpty() }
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

    private fun parseEpisodes(doc: Document, pageUrl: String): List<Episode> {
        val anchors = LinkedHashSet<Element>()
        if (config.episodeSelector.isNotBlank()) {
            anchors.addAll(doc.select(config.episodeSelector))
        }
        if (anchors.isEmpty()) {
            for (selector in FALLBACK_EPISODE_SELECTORS) {
                anchors.addAll(doc.select(selector))
            }
        }
        if (anchors.isEmpty()) {
            for (anchor in doc.select("a[href]")) {
                val rawHref = SourceResolver.resolveAgainst(pageUrl, anchor.attr("href")) ?: continue
                if (isNumericChildOfPage(pageUrl, rawHref)) {
                    anchors.add(anchor)
                }
            }
        }
        val episodes = LinkedHashMap<String, Episode>()
        for (element in anchors) {
            val anchor = if (element.tagName().equals("a", ignoreCase = true)) {
                element
            } else {
                element.selectFirst("a[href]") ?: continue
            }
            val rawHref = SourceResolver.resolveAgainst(pageUrl, anchor.attr("href")) ?: continue
            val href = SourceResolver.resolveEpisodeUrl(source, rawHref)
            if (href == pageUrl || isAssetUrl(href)) continue
            val rawTitle = anchor.text().trim()
                .replace(Regex("""\s+"""), " ")
                .ifEmpty { episodeLabelFromUrl(href) }
            val looksLikeEpisode = isNumericChildOfPage(pageUrl, href) ||
                EPISODE_TEXT_REGEX.containsMatchIn(rawTitle) ||
                EPISODE_URL_REGEX.containsMatchIn(href) ||
                config.episodeSelector.isNotBlank()
            if (!looksLikeEpisode) continue
            val number = parseEpisodeNumber(rawTitle, href)
            episodes.putIfAbsent(href, Episode(title = rawTitle, url = href, number = number))
        }
        if (episodes.isEmpty()) {
            for (episode in parseEmbeddedEpisodes(doc, pageUrl)) {
                episodes.putIfAbsent(episode.url, episode)
            }
        }
        val result = episodes.values.sortedWith(
            compareBy<Episode> { it.number ?: Float.MAX_VALUE }
                .thenBy { it.url },
        )
        Log.d(
            TAG,
            "parseEpisodes url=${ServerResolver.safeUrlForLog(pageUrl)} " +
                "anchors=${anchors.size} episodes=${result.size}",
        )
        return result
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

    /**
     * Respaldo mínimo para datos SvelteKit incrustados cuando el DOM no trae
     * anclas utilizables: episodios:[{id,number}] -> /ruta-actual/<number>.
     */
    private fun parseEmbeddedEpisodes(doc: Document, pageUrl: String): List<Episode> {
        val baseUrl = pageUrl.substringBefore('#').substringBefore('?').trimEnd('/')
        if (baseUrl.isEmpty()) return emptyList()
        val scripts = doc.select("script").joinToString("\n") { it.data() }
        if (!scripts.contains("episodes", ignoreCase = true)) return emptyList()
        val result = LinkedHashMap<String, Episode>()
        for (arrayMatch in EMBEDDED_EPISODES_REGEX.findAll(scripts)) {
            val block = arrayMatch.groupValues[1]
            if (block.length > MAX_EMBEDDED_EPISODES_BLOCK) continue
            for (numberMatch in EMBEDDED_EPISODE_NUMBER_REGEX.findAll(block)) {
                val numberText = numberMatch.groupValues[1]
                val number = numberText.toFloatOrNull() ?: continue
                if (number <= 0f) continue
                val href = "$baseUrl/$numberText"
                if (isAssetUrl(href)) continue
                val episode = Episode(
                    title = "Episodio $numberText",
                    url = href,
                    number = number,
                )
                result.putIfAbsent(href, episode)
                if (result.size >= MAX_RESULTS) break
            }
            if (result.isNotEmpty()) break
        }
        return result.values.toList()
    }

    private fun episodeLabelFromUrl(url: String): String {
        val last = url.trimEnd('/').substringAfterLast('/').substringBefore('?')
        return if (last.isBlank()) "Episodio" else last.replace('-', ' ').replace('_', ' ')
    }

    private fun parseEpisodeNumber(text: String, href: String): Float? {
        EPISODE_NUMBER_REGEX.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.let { return it }
        val last = href.trimEnd('/').substringAfterLast('/').substringBefore('?')
        return NUMBER_REGEX.find(last)?.groupValues?.get(1)?.toFloatOrNull()
    }

    private fun isAssetUrl(url: String): Boolean {
        val path = url.lowercase(Locale.ROOT).substringBefore('?').substringBefore('#')
        return ASSET_EXTENSIONS.any { path.endsWith(it) }
    }

    private fun isLikelyPlayerUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isAssetUrl(lower) && !ServerResolver.isDirectMediaUrl(lower)) return false
        if (TRACKER_HOSTS.any { lower.contains(it) }) return false
        val path = lower.substringBefore('?').substringBefore('#')
        if (path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".map")) return false
        return ServerResolver.isDirectMediaUrl(lower) ||
            PLAYER_HINTS.any { lower.contains(it) } ||
            lower.contains("iframe") ||
            lower.contains("/embed")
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
        val EPISODE_URL_REGEX = Regex("""(?i)/(episodio|episode|capitulo|ver)/""")
        val EPISODE_NUMBER_REGEX = Regex("""(?i)(?:episodio|cap[ií]tulo|episode|ep\.?)\s*(\d+(?:\.\d+)?)""")
        val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        val NUMERIC_SEGMENT_REGEX = Regex("""\d+(?:\.\d+)?""")
        val EMBEDDED_EPISODES_REGEX = Regex("""(?is)["']?\bepisodes["']?\s*:\s*\[(.*?)]""")
        val EMBEDDED_EPISODE_NUMBER_REGEX =
            Regex("""(?is)["']?\bnumber["']?\s*:\s*(\d+(?:\.\d+)?)""")
        const val MAX_EMBEDDED_EPISODES_BLOCK = 200_000
        val URL_REGEX = Regex("""https?://[^\s"'<>\\]+""")

        val ASSET_EXTENSIONS = listOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico",
            ".woff", ".woff2", ".ttf", ".otf", ".eot", ".css", ".js",
        )

        val PLAYER_HINTS = listOf(
            "embed", "player", "stream", "reproductor", "m3u8", "mp4",
            "filemoon", "streamtape", "mp4upload", "mixdrop", "fembed",
            "dood", "vidhide", "voe", "netu", "waaw", "yourupload",
        )

        val TRACKER_HOSTS = listOf(
            "doubleclick", "googlesyndication", "google-analytics", "googletagmanager",
            "facebook.com/plugins", "disqus", "recaptcha",
        )
    }
}
