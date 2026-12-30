package com.zeki.yoru.core

interface SourceExtractor {
    val source: Source

    suspend fun search(query: String): List<SearchResult>

    /** Categorías/géneros expuestos por la fuente. Vacío si no soporta catálogo. */
    suspend fun getCatalogCategories(): List<CatalogCategory> = emptyList()

    /** Listado de una categoría del catálogo. Vacío si no está disponible. */
    suspend fun getCatalog(category: CatalogCategory): List<SearchResult> = emptyList()

    suspend fun getMediaInfo(url: String): MediaInfo

    suspend fun getVideoServers(episodeUrl: String): List<VideoServer>

    suspend fun resolveVideo(server: VideoServer): VideoSource?

    /** URL del feed/catálogo general usado por la pestaña "Todo". */
    fun defaultCatalogUrl(): String = source.baseUrl
}
