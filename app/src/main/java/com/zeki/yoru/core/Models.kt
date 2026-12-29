package com.zeki.yoru.core

data class Source(
    val id: String,
    val name: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val enabled: Boolean = true,
)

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
