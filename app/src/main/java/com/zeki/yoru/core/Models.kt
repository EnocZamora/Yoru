package com.zeki.yoru.core

/**
 * Configuración opcional del extractor HTML genérico. Todos los selectores son
 * CSS de Jsoup; si quedan vacíos se usan heurísticas conservadoras.
 */
data class ExtractorConfig(
    val resultSelector: String = "",
    val titleSelector: String = "",
    val linkSelector: String = "",
    val coverSelector: String = "",
    val episodeSelector: String = "",
    val serverSelector: String = "",
    val paginationSelector: String = "",
    val detailTitleSelector: String = "",
    val detailCoverSelector: String = "",
    val synopsisSelector: String = "",
    val customCategories: String = "",
    val detailTemplate: String = "",
    val episodeTemplate: String = "",
)

data class Source(
    val id: String,
    val name: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val enabled: Boolean = true,
    val adapterId: String = AdapterIds.AUTO,
    val extractorConfig: ExtractorConfig = ExtractorConfig(),
)

object AdapterIds {
    const val AUTO = "auto"
    const val JKANIME = "jkanime"
    const val GENERIC = "generic"
}

data class SearchResult(
    val title: String,
    val url: String,
    val coverUrl: String? = null,
    val sourceName: String,
    val genres: List<String> = emptyList(),
)

data class CatalogCategory(
    val id: String,
    val name: String,
    val url: String,
    val isGenre: Boolean = false,
    val section: String = "",
    val userDefined: Boolean = false,
)

data class Episode(
    val title: String,
    val url: String,
    val number: Float? = null,
)

data class MediaInfo(
    val title: String,
    val coverUrl: String? = null,
    val synopsis: String? = null,
    val episodes: List<Episode> = emptyList(),
)

data class VideoServer(
    val name: String,
    val embedUrl: String,
    val headers: Map<String, String> = emptyMap(),
)

data class VideoSource(
    val url: String,
    val isHls: Boolean,
    val headers: Map<String, String> = emptyMap(),
)
