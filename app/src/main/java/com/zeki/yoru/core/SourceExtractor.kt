package com.zeki.yoru.core

interface SourceExtractor {
    val source: Source

    suspend fun search(query: String): List<SearchResult>

    suspend fun getMediaInfo(url: String): MediaInfo

    suspend fun getVideoServers(episodeUrl: String): List<VideoServer>

    suspend fun resolveVideo(server: VideoServer): VideoSource?
}
