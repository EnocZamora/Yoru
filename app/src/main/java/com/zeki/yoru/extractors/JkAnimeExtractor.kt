package com.zeki.yoru.extractors

import android.net.Uri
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
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale

private data class EpisodeParseResult(
    val episodes: List<Episode>,
    val rawLinkCount: Int,
)

private data class AjaxEpisodeResult(
    val episodes: List<Episode> = emptyList(),
    val total: Int = 0,
)

class JkAnimeExtractor(override val source: Source) : SourceExtractor {

    override suspend fun search(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        val url = SourceResolver.buildSearchUrl(source, query)
        if (url.isBlank()) return@withContext emptyList()
        val html = HttpClient.fetchHtml(url, referer = source.baseUrl)
        runCatching { parseSearch(html, url) }.getOrDefault(emptyList())
    }

    override fun defaultCatalogUrl(): String = directoryUrl()

    override suspend fun getCatalogCategories(): List<CatalogCategory> =
        withContext(Dispatchers.IO) {
            val directoryUrl = directoryUrl()
            try {
                val html = HttpClient.fetchHtml(directoryUrl, referer = source.baseUrl)
                runCatching { parseCatalogCategories(html, directoryUrl) }
                    .getOrElse {
                        Log.w(TAG, "getCatalogCategories: no se pudo parsear $directoryUrl (${it.message})")
                        emptyList()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "getCatalogCategories: fallo al cargar $directoryUrl (${e.message})")
                emptyList()
            }
        }

    override suspend fun getCatalog(category: CatalogCategory): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val url = category.url.trim()
            if (url.isEmpty() || url.toHttpUrlOrNull() == null) return@withContext emptyList()
            try {
                val html = HttpClient.fetchHtml(url, referer = source.baseUrl)
                runCatching { parseCatalog(html, url, category) }
                    .getOrElse {
                        Log.w(TAG, "getCatalog: no se pudo parsear ${category.id} en $url (${it.message})")
                        emptyList()
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "getCatalog: fallo al cargar ${category.id} en $url (${e.message})")
                emptyList()
            }
        }

    override suspend fun getMediaInfo(url: String): MediaInfo = withContext(Dispatchers.IO) {
        val pageUrl = SourceResolver.resolveDetailUrl(
            source,
            SourceResolver.resolveAgainst(source.baseUrl, url) ?: url,
        )
        val html = HttpClient.fetchHtml(pageUrl, referer = source.baseUrl)
        try {
            val doc = Jsoup.parse(html, pageUrl)
            val episodeResult = parseEpisodes(doc, pageUrl, html)
            val info = parseMediaInfo(doc, pageUrl, episodeResult.episodes)
            Log.d(
                TAG,
                "getMediaInfo url=${ServerResolver.safeUrlForLog(pageUrl)} " +
                    "rawLinks=${episodeResult.rawLinkCount} episodes=${info.episodes.size}",
            )
            info
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                TAG,
                "getMediaInfo: no se pudo parsear ${ServerResolver.safeUrlForLog(pageUrl)} (${e.message})",
            )
            MediaInfo(title = pageUrl.trimEnd('/').substringAfterLast('/'))
        }
    }

    override suspend fun getVideoServers(episodeUrl: String): List<VideoServer> =
        withContext(Dispatchers.IO) {
            val pageUrl = SourceResolver.resolveEpisodeUrl(
                source,
                SourceResolver.resolveAgainst(source.baseUrl, episodeUrl) ?: episodeUrl,
            )
            val html = HttpClient.fetchHtml(pageUrl, referer = source.baseUrl)
            val servers = runCatching { parseVideoServers(html, pageUrl) }.getOrElse {
                Log.w(
                    TAG,
                    "getVideoServers: no se pudo parsear ${ServerResolver.safeUrlForLog(pageUrl)} " +
                        "(${it.message})",
                )
                emptyList()
            }
            if (servers.isEmpty()) {
                Log.w(TAG, "getVideoServers: sin servidores para ${ServerResolver.safeUrlForLog(pageUrl)}")
            } else {
                servers.forEachIndexed { index, server ->
                    val host = server.embedUrl.toHttpUrlOrNull()?.host ?: "(desconocido)"
                    Log.d(
                        TAG,
                        "getVideoServers[$index] url=${ServerResolver.safeUrlForLog(server.embedUrl)} " +
                            "host=$host headers=${ServerResolver.redactHeaders(server.headers)}",
                    )
                }
            }
            servers
        }

    override suspend fun resolveVideo(server: VideoServer): VideoSource? {
        val direct = ServerResolver.directVideoSource(server)
        val safeUrl = ServerResolver.safeUrlForLog(server.embedUrl)
        val host = server.embedUrl.toHttpUrlOrNull()?.host ?: "(desconocido)"
        val safeHeaders = ServerResolver.redactHeaders(server.headers)
        if (direct != null) {
            Log.d(
                TAG,
                "resolveVideo: directo isHls=${direct.isHls} url=$safeUrl host=$host headers=$safeHeaders",
            )
            return direct
        }
        Log.w(
            TAG,
            "resolveVideo: null, requiere extracción url=$safeUrl host=$host headers=$safeHeaders",
        )
        return null
    }

    private fun parseSearch(html: String, pageUrl: String): List<SearchResult> =
        parseResults(html, pageUrl, emptyList())

    private fun parseCatalog(
        html: String,
        pageUrl: String,
        category: CatalogCategory,
    ): List<SearchResult> {
        val defaultGenres = if (category.isGenre) listOf(category.name) else emptyList()
        return parseResults(html, pageUrl, defaultGenres).take(MAX_CATALOG_RESULTS)
    }

    private fun parseCatalogCategories(
        html: String,
        directoryUrl: String,
    ): List<CatalogCategory> {
        val doc = Jsoup.parse(html, directoryUrl)
        val found = ArrayList<CatalogCategory>()
        val seenIds = HashSet<String>()

        fun addOption(param: String, rawValue: String, rawLabel: String, isGenre: Boolean) {
            val value = rawValue.trim()
            val lower = value.lowercase(Locale.ROOT)
            if (value.isEmpty() || lower.startsWith("sin ")) return
            val id = "$param:$value"
            if (!seenIds.add(id)) return
            val url = catalogUrl(directoryUrl, param, value) ?: return
            val name = formatCatalogLabel(rawLabel, value)
            if (name.isBlank()) return
            val section = when (param) {
                "genero" -> "genero"
                "tipo" -> "tipo"
                "categoria" -> "categoria"
                else -> "other"
            }
            found.add(
                CatalogCategory(
                    id = id,
                    name = name,
                    url = url,
                    isGenre = isGenre,
                    section = section,
                ),
            )
        }

        for (option in doc.select("select[name=genero] option[value]")) {
            addOption("genero", option.attr("value"), option.text(), isGenre = true)
        }
        for (option in doc.select("select[name=tipo] option[value]")) {
            addOption("tipo", option.attr("value"), option.text(), isGenre = false)
        }
        for (option in doc.select("select[name=categoria] option[value]")) {
            addOption("categoria", option.attr("value"), option.text(), isGenre = false)
        }

        if (found.isEmpty()) {
            for (anchor in doc.select("a[href*='genero='], a[href*='/genero/']")) {
                val href = absolutize(directoryUrl, anchor.attr("href")) ?: continue
                val httpUrl = href.toHttpUrlOrNull() ?: continue
                val queryValue = httpUrl.queryParameter("genero")
                val pathValue = if (queryValue == null) {
                    httpUrl.pathSegments.lastOrNull {
                        it.isNotBlank() && !it.equals("genero", ignoreCase = true)
                    }
                } else {
                    null
                }
                val value = (queryValue ?: pathValue ?: "").trim()
                if (value.isEmpty()) continue
                val id = "genero:$value"
                if (!seenIds.add(id)) continue
                val url = if (queryValue != null) {
                    catalogUrl(directoryUrl, "genero", value)
                } else {
                    href
                }
                if (url == null || url.isBlank()) continue
                val label = anchor.text().trim().ifBlank { value }
                found.add(
                    CatalogCategory(
                        id = id,
                        name = formatCatalogLabel(label, value),
                        url = url,
                        isGenre = true,
                        section = "genero",
                    ),
                )
            }
        }

        if (found.isEmpty()) return emptyList()
        found.sortBy { category ->
            CATALOG_PRIORITY.indexOf(category.id)
                .let { if (it >= 0) it else CATALOG_PRIORITY.size }
        }
        val all = CatalogCategory(
            id = CATALOG_ALL_ID,
            name = "Todo",
            url = directoryUrl,
            isGenre = false,
            section = "all",
        )
        return listOf(all) + found
    }

    private fun formatCatalogLabel(rawLabel: String, value: String): String {
        val cleaned = rawLabel.trim().replace(WHITESPACE_REGEX, " ")
        if (cleaned.isNotEmpty()) {
            return CATALOG_LABEL_OVERRIDES[value.lowercase(Locale.ROOT)] ?: cleaned
        }
        val fallback = value.replace('-', ' ').trim()
        if (fallback.isEmpty()) return ""
        return fallback.replaceFirstChar { char ->
            if (char.isLowerCase()) char.titlecase(Locale.ROOT) else char.toString()
        }
    }

    private fun catalogUrl(directoryUrl: String, param: String, value: String): String? =
        directoryUrl.toHttpUrlOrNull()
            ?.newBuilder()
            ?.setQueryParameter(param, value)
            ?.build()
            ?.toString()

    private fun parseResults(
        html: String,
        pageUrl: String,
        defaultGenres: List<String>,
    ): List<SearchResult> {
        val doc = Jsoup.parse(html, pageUrl)
        val results = LinkedHashMap<String, SearchResult>()
        parseDomResults(doc, pageUrl, defaultGenres, results)
        parseEmbeddedCatalogResults(doc, pageUrl, defaultGenres, results)
        return results.values.toList()
    }

    private fun parseDomResults(
        doc: Document,
        pageUrl: String,
        defaultGenres: List<String>,
        target: MutableMap<String, SearchResult>,
    ) {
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

            val genres = mergeGenres(defaultGenres, parseCardGenres(block))
            target.putIfAbsent(
                href,
                SearchResult(
                    title = title,
                    url = href,
                    coverUrl = cover,
                    sourceName = source.name,
                    genres = genres,
                ),
            )
        }
    }

    private fun parseEmbeddedCatalogResults(
        doc: Document,
        pageUrl: String,
        defaultGenres: List<String>,
        target: MutableMap<String, SearchResult>,
    ) {
        for (script in doc.select("script")) {
            val json = extractEmbeddedAnimesJson(script.data()) ?: continue
            val root = runCatching { JSONObject(json) }.getOrNull() ?: continue
            val items = root.optJSONArray("data") ?: continue
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val rawUrl = jsonString(item, "url").ifBlank { jsonString(item, "slug") }
                if (rawUrl.isEmpty()) continue
                val href = absolutize(pageUrl, rawUrl) ?: continue
                val rawTitle = jsonString(item, "title").ifBlank {
                    jsonString(item, "short_title")
                }
                if (rawTitle.isEmpty()) continue
                val rawImage = jsonString(item, "image").ifBlank {
                    jsonString(item, "image_url")
                }
                val cover = if (rawImage.isEmpty()) {
                    null
                } else {
                    absolutize(pageUrl, rawImage)
                }
                val genres = mergeGenres(defaultGenres, parseJsonGenres(item))
                target.putIfAbsent(
                    href,
                    SearchResult(
                        title = cleanTitle(rawTitle).ifBlank { rawTitle },
                        url = href,
                        coverUrl = cover,
                        sourceName = source.name,
                        genres = genres,
                    ),
                )
            }
        }
    }

    private fun extractEmbeddedAnimesJson(script: String): String? {
        val markerIndex = script.indexOf("var animes")
        if (markerIndex < 0) return null
        val equalsIndex = script.indexOf('=', markerIndex)
        if (equalsIndex < 0) return null
        val start = script.indexOf('{', equalsIndex)
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaping = false
        for (index in start until script.length) {
            val char = script[index]
            if (inString) {
                when {
                    escaping -> escaping = false
                    char == '\\' -> escaping = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return script.substring(start, index + 1)
                }
            }
        }
        return null
    }

    private fun parseJsonGenres(item: JSONObject): List<String> {
        val genres = ArrayList<String>()
        for (key in JSON_GENRE_KEYS) {
            when (val value = item.opt(key)) {
                is JSONArray -> {
                    for (index in 0 until value.length()) {
                        val raw = value.optString(index).trim()
                        if (raw.isNotEmpty()) genres.add(raw)
                    }
                }
                is String -> {
                    value.split(',', '|', '/')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { genres.add(it) }
                }
            }
        }
        return genres
    }

    private fun jsonString(obj: JSONObject, key: String): String =
        if (obj.isNull(key)) "" else obj.optString(key, "").trim()

    private fun parseCardGenres(block: Element): List<String> {
        val genres = ArrayList<String>()
        for (selector in CARD_GENRE_SELECTORS) {
            for (element in block.select(selector)) {
                val text = element.text().trim()
                if (text.isNotEmpty()) genres.add(text)
            }
        }
        for (element in block.select("[data-genres], [data-generos]")) {
            for (attribute in listOf("data-genres", "data-generos")) {
                val raw = element.attr(attribute)
                if (raw.isBlank()) continue
                raw.split(',', '|', '/')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { genres.add(it) }
            }
        }
        return genres
    }

    private fun mergeGenres(
        defaultGenres: List<String>,
        extra: List<String>,
    ): List<String> {
        val merged = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in defaultGenres + extra) {
            val value = raw.trim()
            if (value.isEmpty() || !seen.add(value.lowercase(Locale.ROOT))) continue
            merged.add(value)
            if (merged.size >= MAX_RESULT_GENRES) break
        }
        return merged
    }

    private fun parseMediaInfo(
        doc: Document,
        pageUrl: String,
        episodes: List<Episode>,
    ): MediaInfo {
        val rawTitle = doc.selectFirst(".anime__details__title h3")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst(".anime_info h3")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst(".anime__details__title")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.title().trim()
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }

        val synopsis = doc.selectFirst(".anime_info p.scroll")
            ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst(".anime_info p")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst(".anime__details__text p")
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[name=description]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }

        val cover = doc.selectFirst(".anime_pic img[src]")?.let {
            absolutize(pageUrl, it.attr("src"))
        } ?: doc.selectFirst(".movpic img[src]")?.let {
            absolutize(pageUrl, it.attr("src"))
        } ?: doc.selectFirst(".anime__details__pic[data-setbg]")?.let {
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
            episodes = episodes,
        )
    }

    private suspend fun parseEpisodes(
        doc: Document,
        pageUrl: String,
        html: String,
    ): EpisodeParseResult {
        val episodesByNumber = LinkedHashMap<Float, Episode>()
        val episodesWithoutNumber = LinkedHashMap<String, Episode>()
        val seenNumbers = HashSet<Float>()
        val seenUrls = HashSet<String>()
        var rawLinkCount = 0
        var maxExposedEpisode = 0

        fun addEpisode(episode: Episode): Boolean {
            val number = episode.number
            val url = episode.url
            if (number != null && number in seenNumbers) return false
            if (url.isNotEmpty() && url in seenUrls) return false
            if (url.isNotEmpty()) seenUrls.add(url)
            if (number != null) {
                seenNumbers.add(number)
                episodesByNumber.putIfAbsent(number, episode)
            } else {
                episodesWithoutNumber.putIfAbsent(url, episode)
            }
            return true
        }

        fun collectDocument(sourceDoc: Document, baseUrl: String) {
            maxExposedEpisode = maxOf(
                maxExposedEpisode,
                findPaginationRangeTotal(sourceDoc) ?: 0,
            )
            findLastEpisodeNumber(sourceDoc, baseUrl)?.let { last ->
                if (last > 0f) {
                    maxExposedEpisode = maxOf(maxExposedEpisode, last.toInt())
                }
            }

            val episodeAnchors = LinkedHashSet<Element>()
            for (selector in EPISODE_LINK_SELECTORS) {
                episodeAnchors.addAll(sourceDoc.select(selector))
            }
            val rawAnchors = LinkedHashSet<Element>(episodeAnchors)
            for (selector in LAST_EPISODE_LINK_SELECTORS) {
                rawAnchors.addAll(sourceDoc.select(selector))
            }
            rawLinkCount += rawAnchors.size

            for (anchor in episodeAnchors) {
                val href = absoluteHref(anchor.attr("href"), baseUrl) ?: continue
                val text = cleanEpisodeTitle(anchor.text())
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

                addEpisode(Episode(title = title, url = href, number = number))
            }
        }

        collectDocument(doc, pageUrl)

        val visited = HashSet<String>()
        visited.add(pageUrl.substringBefore('#'))
        val pending = ArrayList<String>()
        pending.addAll(collectPaginationUrls(doc, pageUrl))
        var pagesFetched = 0
        while (pending.isNotEmpty() && pagesFetched < MAX_PAGINATION_PAGES) {
            val nextUrl = pending.removeAt(0)
            if (!visited.add(nextUrl.substringBefore('#'))) continue
            pagesFetched++
            try {
                val pageHtml = HttpClient.fetchHtml(nextUrl, referer = pageUrl)
                val pageDoc = Jsoup.parse(pageHtml, nextUrl)
                collectDocument(pageDoc, nextUrl)
                for (moreUrl in collectPaginationUrls(pageDoc, nextUrl)) {
                    if (moreUrl.substringBefore('#') !in visited &&
                        pending.size < MAX_PAGINATION_PAGES * 2
                    ) {
                        pending.add(moreUrl)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "getMediaInfo: no se pudo leer paginación ${ServerResolver.safeUrlForLog(nextUrl)} (${e.message})",
                )
            }
        }

        val ajaxResult = try {
            fetchAjaxEpisodes(doc, pageUrl, html)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "getMediaInfo: fallo al obtener episodios AJAX (${e.message})")
            AjaxEpisodeResult()
        }
        ajaxResult.episodes.forEach { addEpisode(it) }

        val exposedTotal = listOf(
            ajaxResult.total,
            findTotalEpisodes(doc) ?: 0,
            maxExposedEpisode,
        ).maxOrNull() ?: 0
        val targetTotal = exposedTotal.coerceIn(0, MAX_GENERATED_EPISODES)

        if (targetTotal > 0) {
            val baseUrl = episodeBaseUrl(pageUrl)
            for (index in 1..targetTotal) {
                val number = index.toFloat()
                if (number in seenNumbers) continue
                val url = "$baseUrl$index/"
                if (url in seenUrls) continue
                addEpisode(
                    Episode(
                        title = "Episodio $index",
                        url = url,
                        number = number,
                    ),
                )
            }
        }

        val ordered = ArrayList<Episode>(episodesByNumber.size + episodesWithoutNumber.size)
        episodesByNumber.entries.sortedBy { it.key }.forEach { ordered.add(it.value) }
        episodesWithoutNumber.values
            .sortedWith(
                compareBy<Episode> { it.title.lowercase(Locale.ROOT) }
                    .thenBy { it.url },
            )
            .forEach { ordered.add(it) }

        return EpisodeParseResult(
            episodes = ordered,
            rawLinkCount = rawLinkCount,
        )
    }

    private suspend fun fetchAjaxEpisodes(
        doc: Document,
        pageUrl: String,
        html: String,
    ): AjaxEpisodeResult {
        val animeId = extractAnimeId(doc, html) ?: return AjaxEpisodeResult()
        val token = extractCsrfToken(doc) ?: return AjaxEpisodeResult()
        val endpoint = pageUrl.toHttpUrlOrNull()
            ?.resolve("/ajax/episodes/$animeId/1")
            ?.toString()
            ?: return AjaxEpisodeResult()

        val body = try {
            HttpClient.postForm(
                url = endpoint,
                formFields = mapOf("_token" to token),
                referer = pageUrl,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchAjaxEpisodes: fallo al cargar ${ServerResolver.safeUrlForLog(endpoint)} (${e.message})")
            return AjaxEpisodeResult()
        }

        val root = runCatching { JSONObject(body) }.getOrNull() ?: return AjaxEpisodeResult()
        val data = root.optJSONArray("data") ?: return AjaxEpisodeResult()
        val total = root.optInt("total", 0).coerceAtLeast(0)
        val baseUrl = episodeBaseUrl(pageUrl)
        val episodes = ArrayList<Episode>(data.length())

        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: continue
            val number = item.optDouble("number", Double.NaN)
                .takeIf { it.isFinite() }
                ?.toFloat()
                ?: continue
            if (number <= 0f) continue
            val numberText = formatEpisodeNumber(number)
            episodes.add(
                Episode(
                    title = "Episodio $numberText",
                    url = "$baseUrl$numberText/",
                    number = number,
                ),
            )
        }

        return AjaxEpisodeResult(episodes = episodes, total = total)
    }

    private fun collectPaginationUrls(doc: Document, baseUrl: String): List<String> {
        val urls = LinkedHashSet<String>()
        val baseWithoutFragment = baseUrl.substringBefore('#')
        val baseParsed = baseUrl.toHttpUrlOrNull()

        fun addCandidate(raw: String?) {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty() || value.startsWith("#")) return
            if (PURE_NUMBER_REGEX.matches(value)) return
            val resolved = absoluteHref(value, baseUrl) ?: return
            val clean = resolved.substringBefore('#')
            if (clean.isEmpty() || clean == baseWithoutFragment) return
            val parsed = clean.toHttpUrlOrNull() ?: return
            if (baseParsed != null && parsed.host != baseParsed.host) return
            urls.add(clean)
        }

        for (selector in PAGINATION_LINK_SELECTORS) {
            for (anchor in doc.select(selector)) {
                addCandidate(anchor.attr("href"))
            }
        }
        for (option in doc.select(PAGINATION_OPTION_SELECTORS)) {
            for (attribute in PAGINATION_URL_ATTRIBUTES) {
                val value = option.attr(attribute).trim()
                if (value.startsWith("http://", ignoreCase = true) ||
                    value.startsWith("https://", ignoreCase = true) ||
                    value.startsWith("/") ||
                    value.startsWith("?")
                ) {
                    addCandidate(value)
                }
            }
        }
        return urls.toList()
    }

    private fun findPaginationRangeTotal(doc: Document): Int? {
        var maxEnd: Int? = null
        val elements = doc.select(PAGINATION_RANGE_SELECTORS)
        for (element in elements) {
            val rangeCandidates = listOf(
                element.text(),
                element.attr("value"),
                element.attr("data-range"),
                element.attr("data-episode-range"),
                element.attr("data-episodes-range"),
            )
            for (raw in rangeCandidates) {
                for (match in EPISODE_RANGE_REGEX.findAll(raw)) {
                    val start = match.groupValues[1].toIntOrNull() ?: continue
                    val end = match.groupValues[2].toIntOrNull() ?: continue
                    if (end >= start && end > 0) {
                        maxEnd = maxOf(maxEnd ?: 0, end)
                    }
                }
            }
            for (attribute in PAGINATION_TOTAL_ATTRIBUTES) {
                val value = element.attr(attribute).trim().toIntOrNull() ?: continue
                if (value > 0) {
                    maxEnd = maxOf(maxEnd ?: 0, value)
                }
            }
        }
        return maxEnd
    }

    private fun findLastEpisodeNumber(doc: Document, pageUrl: String): Float? {
        val numbers = ArrayList<Float>()
        for (selector in LAST_EPISODE_LINK_SELECTORS) {
            for (anchor in doc.select(selector)) {
                val href = absoluteHref(anchor.attr("href"), pageUrl) ?: continue
                val text = cleanEpisodeTitle(anchor.text())
                val number = parseEpisodeNumber(text, href)
                if (number != null && number > 0f) numbers.add(number)
            }
        }
        val lastText = doc.select(LAST_EPISODE_TEXT_SELECTORS)
            .joinToString(" ") { it.text() }
        LAST_EPISODE_TEXT_REGEX.find(lastText)
            ?.groupValues
            ?.get(1)
            ?.toFloatOrNull()
            ?.takeIf { it > 0f }
            ?.let { numbers.add(it) }
        return numbers.maxOrNull()
    }

    private fun extractAnimeId(doc: Document, html: String): String? {
        val fromDom = doc.selectFirst("#guardar-anime[data-anime]")
            ?.attr("data-anime")
            ?.trim()
            .orEmpty()
        if (fromDom.isNotEmpty() && fromDom.all { it.isDigit() }) return fromDom
        val match = AJAX_EPISODES_REGEX.find(html) ?: return null
        return match.groupValues[1].takeIf { it.isNotEmpty() }
    }

    private fun extractCsrfToken(doc: Document): String? =
        doc.selectFirst("meta[name=csrf-token]")
            ?.attr("content")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("input[name=_token]")
                ?.attr("value")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

    private fun episodeBaseUrl(pageUrl: String): String =
        pageUrl.trimEnd('/') + "/"

    private fun findTotalEpisodes(doc: Document): Int? {
        val relevantText = doc
            .select(
                ".anime__details__widget, .anime__details__text, " +
                    ".anime__details__content, .anime_data, .anime_info",
            )
            .joinToString(" ") { it.text() }
            .ifBlank { doc.text() }

        var maxTotal: Int? = null
        for (pattern in TOTAL_EPISODES_PATTERNS) {
            for (match in pattern.findAll(relevantText)) {
                val raw = if (match.groupValues.size > 2) {
                    match.groupValues[2]
                } else {
                    match.groupValues[1]
                }
                val value = raw.toIntOrNull() ?: continue
                if (value <= 0) continue
                maxTotal = maxOf(maxTotal ?: 0, value)
            }
        }
        return maxTotal
    }

    private fun cleanEpisodeTitle(raw: String): String {
        var value = raw.replace(WHITESPACE_REGEX, " ").trim()
        while (value.isNotEmpty()) {
            val cleaned = EPISODE_SUFFIX_REGEX.replace(value, "").trim()
            if (cleaned == value) break
            value = cleaned
        }
        return value
    }

    private fun parseEpisodeNumber(text: String, href: String): Float? {
        val lastSegment = href.trimEnd('/')
            .substringAfterLast('/')
            .substringBefore('?')
            .substringBefore('#')
        NUMERIC_TEXT_REGEX.find(lastSegment)?.value?.toFloatOrNull()?.let { return it }
        EPISODE_NUMBER_HINT_REGEX.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.let { return it }
        TRAILING_NUMBER_REGEX.find(text)?.groupValues?.get(1)?.toFloatOrNull()?.let { return it }
        NUMBER_REGEX.findAll(text)
            .mapNotNull { it.groupValues[1].toFloatOrNull() }
            .lastOrNull()
            ?.let { return it }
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

        if (ServerResolver.isDirectMediaUrl(lower)) return true
        return PLAYER_HINTS.any { lower.contains(it) }
    }

    private fun isIgnoredUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("about:")) {
            return true
        }
        return IGNORED_HOSTS.any { lower.contains(it) }
    }

    private fun serverName(url: String, index: Int): String =
        ServerResolver.resolveName(url)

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

    private fun directoryUrl(): String =
        source.baseUrl.toHttpUrlOrNull()?.resolve("/directorio")?.toString()
            ?: resolveUrl("/directorio")

    private fun formatEpisodeNumber(number: Float): String =
        if (number % 1f == 0f) number.toInt().toString() else number.toString()

    private companion object {
        const val TAG = "JkAnimeExtractor"
        const val PLACEHOLDER_QUERY = "{query}"
        const val MAX_GENERATED_EPISODES = 2000
        const val MAX_PAGINATION_PAGES = 10
        const val MAX_CATALOG_RESULTS = 60
        const val MAX_RESULT_GENRES = 8
        const val CATALOG_ALL_ID = "all"

        val EPISODE_LINK_SELECTORS = listOf(
            "#episodes-content a[href]",
            ".epcontent a[href]",
            "#episodesList a[href]",
            ".episodes-list a[href]",
            ".episodes a[href]",
            ".capitulos .cap-post a[href]",
            "a[href*='/episodio/']",
        )

        val LAST_EPISODE_LINK_SELECTORS = listOf(
            "#uep[href]",
            "#ultimo-episodio a[href]",
            ".ultimo-episodio a[href]",
        )

        const val LAST_EPISODE_TEXT_SELECTORS =
            "#proxep, #ultimo-episodio, .ultimo-episodio"

        val PAGINATION_LINK_SELECTORS = listOf(
            ".anime__pagination a[href]",
            ".episodes-pagination a[href]",
            ".episode-pagination a[href]",
            ".capitulos .pagination a[href]",
        )

        const val PAGINATION_OPTION_SELECTORS =
            ".anime__pagination option, .episodes-pagination option, " +
                ".episode-pagination option"

        const val PAGINATION_RANGE_SELECTORS =
            ".anime__pagination option, .episodes-pagination option, " +
                ".episode-pagination option, .episode-range, .rango-episodios, " +
                "[data-episode-range], [data-episodes-range], [data-range], " +
                "[data-total-episodes], [data-last-episode]"

        val PAGINATION_URL_ATTRIBUTES = listOf("value", "data-url", "data-href")

        val PAGINATION_TOTAL_ATTRIBUTES = listOf(
            "data-total-episodes",
            "data-last-episode",
            "data-total",
            "data-end",
            "data-last",
        )

        val CATALOG_PRIORITY = listOf(
            "genero:accion",
            "genero:drama",
            "genero:romance",
            "tipo:peliculas",
            "genero:hentai",
        )

        val CATALOG_LABEL_OVERRIDES = mapOf(
            "accion" to "Acción",
            "peliculas" to "Películas",
            "fantasia" to "Fantasía",
            "musica" to "Música",
            "psicologico" to "Psicológico",
            "historico" to "Histórico",
        )

        val JSON_GENRE_KEYS = listOf("genres", "generos", "genero")

        val CARD_GENRE_SELECTORS = listOf(
            "a[href*='/genero/']",
            "a[href*='genero=']",
            "a[href*='/categoria/']",
            ".genres a",
            ".generos a",
            ".genre a",
            ".genero a",
        )

        val WHITESPACE_REGEX = Regex("""\s+""")
        val NUMERIC_TEXT_REGEX = Regex("""^\d+(?:\.\d+)?$""")
        val PURE_NUMBER_REGEX = Regex("""^\d+$""")
        val NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)""")
        val EPISODE_NUMBER_HINT_REGEX =
            Regex("""(?i)(?:episodio|cap[ií]tulo|ep\.?)\s*(\d+(?:\.\d+)?)""")
        val TRAILING_NUMBER_REGEX = Regex("""(\d+(?:\.\d+)?)\s*$""")
        val EPISODE_RANGE_REGEX =
            Regex("""(?i)(\d{1,4})\s*(?:-|–|—|a)\s*(\d{1,4})""")
        val EPISODE_SUFFIX_REGEX =
            Regex("""(?i)(?:\s*[-–—|:·•]\s*|\s+)(?:nuevo|nueva|new)\s*$""")
        val LAST_EPISODE_TEXT_REGEX =
            Regex("""(?i)[uú]ltimo\s+episodio\s*:?\s*[^0-9]{0,30}?(\d{1,4}(?:\.\d+)?)""")
        val AJAX_EPISODES_REGEX = Regex("""/ajax/episodes/(\d+)/""")
        val CSS_URL_REGEX = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
        val URL_REGEX = Regex("""https?://[^\s"'<>\\]+""")

        val TOTAL_EPISODES_PATTERNS = listOf(
            Regex("""(?i)episodios?\s*:?\s*(\d{1,4})\s*(?:-|–|—|a)\s*(\d{1,4})"""),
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
