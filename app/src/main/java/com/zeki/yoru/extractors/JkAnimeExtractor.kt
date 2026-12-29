package com.zeki.yoru.extractors

import android.net.Uri
import android.util.Log
import com.zeki.yoru.core.Episode
import com.zeki.yoru.core.HttpClient
import com.zeki.yoru.core.MediaInfo
import com.zeki.yoru.core.SearchResult
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceExtractor
import com.zeki.yoru.core.VideoServer
import com.zeki.yoru.core.VideoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

class JkAnimeExtractor(override val source: Source) : SourceExtractor {

    override suspend fun search(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        val encoded = Uri.encode(query.trim())
        val template = source.searchPathTemplate
        val path = if (template.contains(PLACEHOLDER_QUERY)) {
            template.replace(PLACEHOLDER_QUERY, encoded)
        } else {
            "/buscar/$encoded/"
        }
        val url = resolveUrl(path)
        val html = HttpClient.fetchHtml(url, referer = source.baseUrl)
        runCatching { parseSearch(html, url) }.getOrDefault(emptyList())
    }

    override suspend fun getMediaInfo(url: String): MediaInfo = withContext(Dispatchers.IO) {
        val html = HttpClient.fetchHtml(url, referer = source.baseUrl)
        runCatching { parseMediaInfo(html, url) }.getOrElse {
            MediaInfo(title = url.trimEnd('/').substringAfterLast('/'))
        }
    }

    override suspend fun getVideoServers(episodeUrl: String): List<VideoServer> =
        withContext(Dispatchers.IO) {
            val html = HttpClient.fetchHtml(episodeUrl, referer = source.baseUrl)
            val servers = runCatching { parseVideoServers(html, episodeUrl) }.getOrElse {
                Log.w(TAG, "getVideoServers: no se pudo parsear $episodeUrl (${it.message})")
                emptyList()
            }
            if (servers.isEmpty()) {
                Log.w(TAG, "getVideoServers: sin servidores para $episodeUrl")
            } else {
                servers.forEachIndexed { index, server ->
                    val host = server.embedUrl.toHttpUrlOrNull()?.host ?: "(desconocido)"
                    Log.d(
                        TAG,
                        "getVideoServers[$index] url=${server.embedUrl} host=$host " +
                            "headers=${server.headers}",
                    )
                }
            }
            servers
        }

    override suspend fun resolveVideo(server: VideoServer): VideoSource? {
        val url = server.embedUrl
        val host = url.toHttpUrlOrNull()?.host ?: "(desconocido)"
        val isHls = url.contains(".m3u8", ignoreCase = true)
        val isDirect = isHls || url.contains(".mp4", ignoreCase = true)
        return if (isDirect) {
            Log.d(TAG, "resolveVideo: directo isHls=$isHls url=$url host=$host headers=${server.headers}")
            VideoSource(url = url, isHls = isHls, headers = server.headers)
        } else {
            Log.w(
                TAG,
                "resolveVideo: null, requiere extracción url=$url host=$host " +
                    "headers=${server.headers}",
            )
            null
        }
    }

    private fun parseSearch(html: String, pageUrl: String): List<SearchResult> {
        val doc = Jsoup.parse(html, pageUrl)
        val results = mutableListOf<SearchResult>()

        for (block in doc.select("div.anime__item")) {
            val link = block.selectFirst(".anime__item__text h5 a")
                ?: block.selectFirst(".anime__item__text a")
                ?: block.selectFirst("h5 a")
                ?: block.selectFirst("h3 a")
                ?: block.selectFirst("a[href]")
                ?: continue

            val href = absoluteHref(link.attr("href"), pageUrl) ?: continue
            val rawTitle = link.text().trim().ifBlank {
                block.selectFirst("h5, h3, .anime__item__text")?.text()?.trim().orEmpty()
            }.ifBlank { href }
            val title = cleanTitle(rawTitle).ifBlank { rawTitle }

            val cover = block.selectFirst("[data-setbg]")?.let {
                absolutize(pageUrl, it.attr("data-setbg"))
            } ?: block.selectFirst("img[src]")?.let {
                absolutize(pageUrl, it.attr("src"))
            }

            results.add(
                SearchResult(
                    title = title,
                    url = href,
                    coverUrl = cover,
                    sourceName = source.name,
                ),
            )
        }

        return results.distinctBy { it.url }
    }

    private fun parseMediaInfo(html: String, pageUrl: String): MediaInfo {
        val doc = Jsoup.parse(html, pageUrl)

        val rawTitle = doc.selectFirst(".anime__details__title h3")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst(".anime__details__title")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.title().trim()
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }

        val synopsis = doc.selectFirst(".anime__details__text p")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[name=description]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }

        val cover = doc.selectFirst(".anime__details__pic[data-setbg]")?.let {
            absolutize(pageUrl, it.attr("data-setbg"))
        } ?: doc.selectFirst(".anime__details__pic img[src]")?.let {
            absolutize(pageUrl, it.attr("src"))
        } ?: doc.selectFirst("meta[property=og:image]")
            ?.attr("content")?.takeIf { it.isNotBlank() }
            ?.let { absolutize(pageUrl, it) }

        return MediaInfo(
            title = title,
            coverUrl = cover,
            synopsis = synopsis,
            episodes = parseEpisodes(doc, pageUrl),
        )
    }

    private fun parseEpisodes(doc: Document, pageUrl: String): List<Episode> {
        val selectors = listOf(
            "div.anime__pagination a[href]",
            "#episodesList a[href]",
            ".episodes a[href]",
            ".capitulos a[href]",
            "a[href*='/episodio/']",
        )

        val episodes = LinkedHashMap<String, Episode>()

        for (selector in selectors) {
            for (anchor in doc.select(selector)) {
                val href = absoluteHref(anchor.attr("href"), pageUrl) ?: continue
                val text = anchor.text().trim()
                val number = parseEpisodeNumber(text, href)
                val looksLikeEpisode = number != null ||
                    text.contains("episodio", ignoreCase = true) ||
                    text.contains("capítulo", ignoreCase = true) ||
                    text.contains("capitulo", ignoreCase = true)
                if (!looksLikeEpisode) continue

                val title = when {
                    text.isNotEmpty() && !NUMERIC_TEXT_REGEX.matches(text) -> text
                    number != null -> "Episodio ${formatEpisodeNumber(number)}"
                    else -> "Episodio"
                }

                episodes.putIfAbsent(
                    href,
                    Episode(title = title, url = href, number = number),
                )
            }
        }

        if (episodes.isNotEmpty()) {
            return episodes.values.sortedWith(
                compareBy<Episode> { it.number ?: Float.MAX_VALUE },
            )
        }

        val total = findTotalEpisodes(doc) ?: return emptyList()
        if (total <= 0) return emptyList()

        val episodeBaseUrl = pageUrl.trimEnd('/') + "/"
        return (1..total.coerceAtMost(MAX_GENERATED_EPISODES)).map { index ->
            Episode(
                title = "Episodio $index",
                url = "$episodeBaseUrl$index/",
                number = index.toFloat(),
            )
        }
    }

    private fun findTotalEpisodes(doc: Document): Int? {
        val relevantText = doc
            .select(".anime__details__widget, .anime__details__text, .anime__details__content")
            .joinToString(" ") { it.text() }
            .ifBlank { doc.text() }

        for (pattern in TOTAL_EPISODES_PATTERNS) {
            val value = pattern.find(relevantText)?.groupValues?.get(1)?.toIntOrNull()
            if (value != null) return value
        }
        return null
    }

    private fun parseEpisodeNumber(text: String, href: String): Float? {
        NUMBER_REGEX.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.let { return it }
        val lastSegment = href.trimEnd('/').substringAfterLast('/')
        return NUMBER_REGEX.find(lastSegment)?.groupValues?.get(1)?.toFloatOrNull()
    }

    private fun parseVideoServers(html: String, episodeUrl: String): List<VideoServer> {
        val doc = Jsoup.parse(html, episodeUrl)
        val urls = LinkedHashSet<String>()

        doc.select("iframe[src]").forEach { element ->
            addServerUrl(urls, element.attr("src"), episodeUrl, episodeUrl)
        }

        doc.select("video[src], video source[src], embed[src]").forEach { element ->
            addServerUrl(urls, element.attr("src"), episodeUrl, episodeUrl)
        }

        doc.select("[data-src], [data-video], [data-url], [data-embed], [data-player]")
            .forEach { element ->
                for (attribute in DATA_URL_ATTRIBUTES) {
                    val value = element.attr(attribute)
                    if (value.isNotBlank()) {
                        addServerUrl(urls, value, episodeUrl, episodeUrl, requirePlayerHint = true)
                    }
                }
            }

        doc.select("a[href]").forEach { anchor ->
            val href = absoluteHref(anchor.attr("href"), episodeUrl) ?: return@forEach
            if (isPlayerLikeUrl(href)) {
                addServerUrl(urls, href, episodeUrl, episodeUrl)
            }
        }

        val scriptText = doc.select("script")
            .joinToString("\n") { it.data() }
            .replace("\\/", "/")
            .replace("\\u0026", "&")

        for (match in URL_REGEX.findAll(scriptText)) {
            val candidate = match.value.trimEnd(')', ',', ';', '.', ']', '}')
            if (isPlayerLikeUrl(candidate)) {
                addServerUrl(urls, candidate, episodeUrl, episodeUrl)
            }
        }

        return urls.mapIndexed { index, url ->
            VideoServer(
                name = serverName(url, index),
                embedUrl = url,
                headers = mapOf("Referer" to episodeUrl),
            )
        }
    }

    private fun addServerUrl(
        target: MutableSet<String>,
        rawUrl: String,
        baseUrl: String,
        episodeUrl: String,
        requirePlayerHint: Boolean = false,
    ) {
        val url = absolutize(baseUrl, rawUrl) ?: return
        if (url == episodeUrl || url == source.baseUrl) return
        if (isIgnoredUrl(url)) return
        if (requirePlayerHint && !isPlayerLikeUrl(url)) return
        target.add(url)
    }

    private fun isPlayerLikeUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (IGNORED_HOSTS.any { lower.contains(it) }) return false

        val path = lower.substringBefore('?').substringBefore('#')
        if (STATIC_ASSET_EXTENSIONS.any { path.endsWith(it) }) return false

        if (DIRECT_MEDIA_EXTENSIONS.any { lower.contains(it) }) return true
        return PLAYER_HINTS.any { lower.contains(it) }
    }

    private fun isIgnoredUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("about:")) {
            return true
        }
        return IGNORED_HOSTS.any { lower.contains(it) }
    }

    private fun serverName(url: String, index: Int): String {
        val host = url.toHttpUrlOrNull()?.host
            ?.removePrefix("www.")
            ?.substringBefore('.')
            ?.takeIf { it.isNotBlank() }
            ?: return "Servidor ${index + 1}"
        return host.replaceFirstChar { char ->
            if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString()
        }
    }

    private fun absoluteHref(rawHref: String?, baseUrl: String): String? {
        val href = rawHref?.trim().orEmpty()
        if (href.isEmpty() || href == "#") return null
        val lower = href.lowercase(Locale.ROOT)
        if (lower.startsWith("javascript:") || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
            return null
        }
        return absolutize(baseUrl, href)
    }

    private fun absolutize(baseUrl: String, raw: String?): String? {
        val value = extractCssUrl(raw) ?: return null
        if (value.startsWith("data:", ignoreCase = true) ||
            value.startsWith("javascript:", ignoreCase = true)
        ) {
            return null
        }
        if (value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
        ) {
            return value
        }
        val base = baseUrl.toHttpUrlOrNull() ?: return value
        return base.resolve(value)?.toString() ?: value
    }

    private fun extractCssUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val match = CSS_URL_REGEX.find(value)
        return (match?.groupValues?.get(1) ?: value).trim().takeIf { it.isNotEmpty() }
    }

    private fun cleanTitle(rawTitle: String): String {
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return ""
        val cleaned = SEO_SUFFIX_REGEX.find(trimmed)?.let {
            trimmed.substring(0, it.range.first).trim()
        }.orEmpty()
        return cleaned.ifBlank { trimmed }
    }

    private fun resolveUrl(pathOrUrl: String): String {
        val value = pathOrUrl.trim()
        if (value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
        ) {
            return value
        }
        return source.baseUrl.trimEnd('/') + "/" + value.trimStart('/')
    }

    private fun formatEpisodeNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private companion object {
        const val TAG = "JkAnimeExtractor"
        const val PLACEHOLDER_QUERY = "{query}"
        const val MAX_GENERATED_EPISODES = 2000

        val NUMERIC_TEXT_REGEX = Regex("""^\d+(?:\.\d+)?$""")
        val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        val CSS_URL_REGEX = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
        val URL_REGEX = Regex("""https?://[^\s"'<>\\]+""")

        val TOTAL_EPISODES_PATTERNS = listOf(
            Regex("""(?i)episodios?\s*:?\s*(\d{1,4})"""),
            Regex("""(?i)(\d{1,4})\s*episodios?\b"""),
        )

        val SEO_SUFFIX_REGEX = Regex(
            """(?i)\s*[-–—|]\s*(?:anime\w*|ver\b|online\b|descargar\b|jkanime\b).*$""",
        )

        val DATA_URL_ATTRIBUTES = listOf(
            "data-src",
            "data-video",
            "data-url",
            "data-embed",
            "data-player",
        )

        val DIRECT_MEDIA_EXTENSIONS = listOf(".m3u8", ".mp4")

        val STATIC_ASSET_EXTENSIONS = listOf(
            ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".ico",
            ".woff", ".woff2", ".ttf", ".eot", ".map",
        )

        val PLAYER_HINTS = listOf(
            "embed", "player", "stream", "reproductor", "jkplayer", "filemoon",
            "streamtape", "mp4upload", "mixdrop", "fembed", "dood", "vidhide",
            "voe", "netu", "waaw", "yourupload", "hls", "manifest", "master.m3u8",
        )

        val IGNORED_HOSTS = listOf(
            "doubleclick", "googlesyndication", "googleads", "adservice", "adsystem",
            "googletagmanager", "google-analytics", "facebook.com/plugins", "disqus",
            "recaptcha", "gstatic.com",
        )
    }
}
