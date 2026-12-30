package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class HistoryMetadata(
    val mediaUrl: String,
    val mediaTitle: String,
    val coverUrl: String? = null,
    val sourceId: String,
    val sourceName: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val episodeUrl: String,
    val episodeTitle: String,
) {
    fun toSource(): Source = Source(
        id = sourceId,
        name = sourceName,
        baseUrl = baseUrl,
        searchPathTemplate = searchPathTemplate,
    )
}

enum class ViewingOrigin {
    PLAYER,
    WEBVIEW,
}

data class ViewingHistoryEntry(
    val mediaUrl: String,
    val title: String,
    val coverUrl: String? = null,
    val sourceId: String,
    val sourceName: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val episodeUrl: String,
    val episodeTitle: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val origin: ViewingOrigin = ViewingOrigin.PLAYER,
) {
    val progressPercent: Int
        get() = if (durationMs > 0L) {
            ((positionMs.toDouble() / durationMs.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 100)
        } else {
            0
        }

    fun toSource(): Source = Source(
        id = sourceId,
        name = sourceName,
        baseUrl = baseUrl,
        searchPathTemplate = searchPathTemplate,
    )
}

data class WatchedEntry(
    val mediaUrl: String,
    val title: String,
    val coverUrl: String? = null,
    val sourceId: String,
    val sourceName: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val episodeUrl: String,
    val episodeTitle: String,
    val watchedAt: Long,
) {
    fun toSource(): Source = Source(
        id = sourceId,
        name = sourceName,
        baseUrl = baseUrl,
        searchPathTemplate = searchPathTemplate,
    )
}

/**
 * Historial local de visualización (posición/progreso) y elementos vistos.
 * JSON versionado en SharedPreferences, con límites de entradas para evitar
 * logs basura. Se escribe solo en eventos de salida/completado, nunca con
 * timers durante la reproducción.
 */
class HistoryStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getViewingHistory(): List<ViewingHistoryEntry> =
        readData().first.sortedByDescending { it.updatedAt }

    @Synchronized
    fun getWatched(): List<WatchedEntry> =
        readData().second.sortedByDescending { it.watchedAt }

    @Synchronized
    fun getResumePositionMs(mediaUrl: String, episodeUrl: String): Long {
        val entry = getViewingHistory().firstOrNull {
            it.mediaUrl == mediaUrl && it.episodeUrl == episodeUrl
        } ?: return 0L
        if (entry.durationMs > 0L && entry.positionMs >= entry.durationMs - COMPLETION_MARGIN_MS) {
            return 0L
        }
        return entry.positionMs.coerceAtLeast(0L)
    }

    @Synchronized
    fun isWatched(mediaUrl: String, episodeUrl: String): Boolean =
        getWatched().any { it.mediaUrl == mediaUrl && it.episodeUrl == episodeUrl }

    /**
     * Registra el estado al salir del reproductor o al completar la reproducción.
     * Si el episodio está prácticamente completo se mueve a "Vistos" y se quita
     * el progreso pendiente; si el avance es mínimo no guarda ruido.
     */
    @Synchronized
    fun recordPlayback(metadata: HistoryMetadata, positionMs: Long, durationMs: Long) {
        if (metadata.mediaUrl.isBlank() || metadata.episodeUrl.isBlank()) return
        val position = positionMs.coerceAtLeast(0L)
        val duration = durationMs.coerceAtLeast(0L)
        val completed = (duration > 0L && position >= duration - COMPLETION_MARGIN_MS) ||
            (duration > 0L && position.toDouble() / duration.toDouble() >= 0.92)

        if (completed) {
            markWatchedInternal(metadata)
            removeViewingInternal(metadata.mediaUrl, metadata.episodeUrl)
            return
        }
        if (position < MIN_PROGRESS_MS && (duration <= 0L || position.toDouble() / duration < 0.02)) {
            return
        }
        val current = readData()
        val viewing = current.first.toMutableList()
        viewing.removeAll { it.mediaUrl == metadata.mediaUrl && it.episodeUrl == metadata.episodeUrl }
        viewing.add(
            0,
            ViewingHistoryEntry(
                mediaUrl = metadata.mediaUrl,
                title = metadata.mediaTitle.trim(),
                coverUrl = metadata.coverUrl,
                sourceId = metadata.sourceId,
                sourceName = metadata.sourceName,
                baseUrl = metadata.baseUrl,
                searchPathTemplate = metadata.searchPathTemplate,
                episodeUrl = metadata.episodeUrl,
                episodeTitle = metadata.episodeTitle.trim().ifBlank { metadata.episodeTitle },
                positionMs = position,
                durationMs = duration,
                updatedAt = System.currentTimeMillis(),
                origin = ViewingOrigin.PLAYER,
            ),
        )
        writeData(viewing.take(MAX_VIEWING_ENTRIES), current.second)
    }

    /** Marca el episodio actual como visto (evento STATE_ENDED, sin timers). */
    @Synchronized
    fun markCompleted(metadata: HistoryMetadata) {
        if (metadata.mediaUrl.isBlank() || metadata.episodeUrl.isBlank()) return
        markWatchedInternal(metadata)
        removeViewingInternal(metadata.mediaUrl, metadata.episodeUrl)
    }

    /** Registro de visualización desde la WebView efímera (sin progreso medible). */
    @Synchronized
    fun recordWebView(metadata: HistoryMetadata) {
        if (metadata.mediaUrl.isBlank() || metadata.episodeUrl.isBlank()) return
        val current = readData()
        val viewing = current.first.toMutableList()
        viewing.removeAll { it.mediaUrl == metadata.mediaUrl && it.episodeUrl == metadata.episodeUrl }
        viewing.add(
            0,
            ViewingHistoryEntry(
                mediaUrl = metadata.mediaUrl,
                title = metadata.mediaTitle.trim(),
                coverUrl = metadata.coverUrl,
                sourceId = metadata.sourceId,
                sourceName = metadata.sourceName,
                baseUrl = metadata.baseUrl,
                searchPathTemplate = metadata.searchPathTemplate,
                episodeUrl = metadata.episodeUrl,
                episodeTitle = metadata.episodeTitle.trim(),
                positionMs = 0L,
                durationMs = 0L,
                updatedAt = System.currentTimeMillis(),
                origin = ViewingOrigin.WEBVIEW,
            ),
        )
        writeData(viewing.take(MAX_VIEWING_ENTRIES), current.second)
    }

    /** Borra solo registros de videos vistos/progreso; no toca Favoritos ni Ver después. */
    @Synchronized
    fun clearPlaybackHistory() {
        writeData(emptyList(), emptyList())
    }

    /** Quita el progreso pendiente de una serie (p. ej. al marcarla completada). */
    @Synchronized
    fun removeViewingForMedia(mediaUrl: String) {
        val current = readData()
        val filtered = current.first.filterNot { it.mediaUrl == mediaUrl }
        if (filtered.size != current.first.size) writeData(filtered, current.second)
    }

    @Synchronized
    fun removeViewing(mediaUrl: String, episodeUrl: String) {
        val current = readData()
        val filtered = current.first.filterNot {
            it.mediaUrl == mediaUrl && it.episodeUrl == episodeUrl
        }
        if (filtered.size != current.first.size) writeData(filtered, current.second)
    }

    @Synchronized
    fun removeWatched(mediaUrl: String, episodeUrl: String) {
        val current = readData()
        val filtered = current.second.filterNot {
            it.mediaUrl == mediaUrl && it.episodeUrl == episodeUrl
        }
        if (filtered.size != current.second.size) writeData(current.first, filtered)
    }

    private fun markWatchedInternal(metadata: HistoryMetadata) {
        val current = readData()
        val watched = current.second.toMutableList()
        watched.removeAll { it.mediaUrl == metadata.mediaUrl && it.episodeUrl == metadata.episodeUrl }
        watched.add(
            0,
            WatchedEntry(
                mediaUrl = metadata.mediaUrl,
                title = metadata.mediaTitle.trim(),
                coverUrl = metadata.coverUrl,
                sourceId = metadata.sourceId,
                sourceName = metadata.sourceName,
                baseUrl = metadata.baseUrl,
                searchPathTemplate = metadata.searchPathTemplate,
                episodeUrl = metadata.episodeUrl,
                episodeTitle = metadata.episodeTitle.trim(),
                watchedAt = System.currentTimeMillis(),
            ),
        )
        writeData(current.first, watched.take(MAX_WATCHED_ENTRIES))
    }

    private fun removeViewingInternal(mediaUrl: String, episodeUrl: String) {
        val current = readData()
        val filtered = current.first.filterNot {
            it.mediaUrl == mediaUrl && it.episodeUrl == episodeUrl
        }
        if (filtered.size != current.first.size) writeData(filtered, current.second)
    }

    private fun readData(): Pair<List<ViewingHistoryEntry>, List<WatchedEntry>> {
        val raw = prefs.getString(KEY_DATA, null)
            ?: return emptyList<ViewingHistoryEntry>() to emptyList<WatchedEntry>()
        return try {
            val root = JSONObject(raw)
            val version = root.optInt(KEY_VERSION, SCHEMA_VERSION)
            if (version > SCHEMA_VERSION) {
                // Versión futura: no destruir datos, arrancar vacío en esta versión.
                emptyList<ViewingHistoryEntry>() to emptyList<WatchedEntry>()
            } else {
                val viewing = parseViewing(root.optJSONArray(KEY_VIEWING))
                val watched = parseWatched(root.optJSONArray(KEY_WATCHED))
                viewing.take(MAX_VIEWING_ENTRIES) to watched.take(MAX_WATCHED_ENTRIES)
            }
        } catch (_: Exception) {
            emptyList<ViewingHistoryEntry>() to emptyList<WatchedEntry>()
        }
    }

    private fun writeData(viewing: List<ViewingHistoryEntry>, watched: List<WatchedEntry>) {
        val root = JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_VIEWING, JSONArray().apply { viewing.forEach { put(it.toJson()) } })
            put(KEY_WATCHED, JSONArray().apply { watched.forEach { put(it.toJson()) } })
        }
        prefs.edit().putString(KEY_DATA, root.toString()).apply()
    }

    private fun parseViewing(array: JSONArray?): List<ViewingHistoryEntry> {
        if (array == null) return emptyList()
        val result = ArrayList<ViewingHistoryEntry>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val mediaUrl = obj.optString(KEY_MEDIA_URL).takeIf { it.isNotBlank() } ?: continue
            val episodeUrl = obj.optString(KEY_EPISODE_URL).takeIf { it.isNotBlank() } ?: continue
            val positionMs = obj.optLong(KEY_POSITION_MS, 0L)
            val durationMs = obj.optLong(KEY_DURATION_MS, 0L)
            result.add(
                ViewingHistoryEntry(
                    mediaUrl = mediaUrl,
                    title = obj.optString(KEY_TITLE).ifBlank { mediaUrl },
                    coverUrl = obj.optString(KEY_COVER_URL).takeIf { it.isNotBlank() },
                    sourceId = obj.optString(KEY_SOURCE_ID).ifBlank { "Fuente" },
                    sourceName = obj.optString(KEY_SOURCE_NAME).ifBlank { "Fuente" },
                    baseUrl = obj.optString(KEY_BASE_URL),
                    searchPathTemplate = obj.optString(KEY_SEARCH_TEMPLATE),
                    episodeUrl = episodeUrl,
                    episodeTitle = obj.optString(KEY_EPISODE_TITLE).ifBlank { episodeUrl },
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = obj.optLong(KEY_UPDATED_AT, 0L),
                    origin = parseOrigin(obj.optString(KEY_ORIGIN), positionMs, durationMs),
                ),
            )
        }
        return result
    }

    private fun parseOrigin(raw: String, positionMs: Long, durationMs: Long): ViewingOrigin {
        if (raw.isNotBlank()) {
            return runCatching { ViewingOrigin.valueOf(raw) }.getOrDefault(ViewingOrigin.PLAYER)
        }
        // Migración desde esquema v1: sin origen y sin progreso => registro WebView.
        return if (positionMs <= 0L && durationMs <= 0L) {
            ViewingOrigin.WEBVIEW
        } else {
            ViewingOrigin.PLAYER
        }
    }

    private fun parseWatched(array: JSONArray?): List<WatchedEntry> {
        if (array == null) return emptyList()
        val result = ArrayList<WatchedEntry>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val mediaUrl = obj.optString(KEY_MEDIA_URL).takeIf { it.isNotBlank() } ?: continue
            val episodeUrl = obj.optString(KEY_EPISODE_URL).takeIf { it.isNotBlank() } ?: continue
            result.add(
                WatchedEntry(
                    mediaUrl = mediaUrl,
                    title = obj.optString(KEY_TITLE).ifBlank { mediaUrl },
                    coverUrl = obj.optString(KEY_COVER_URL).takeIf { it.isNotBlank() },
                    sourceId = obj.optString(KEY_SOURCE_ID).ifBlank { "Fuente" },
                    sourceName = obj.optString(KEY_SOURCE_NAME).ifBlank { "Fuente" },
                    baseUrl = obj.optString(KEY_BASE_URL),
                    searchPathTemplate = obj.optString(KEY_SEARCH_TEMPLATE),
                    episodeUrl = episodeUrl,
                    episodeTitle = obj.optString(KEY_EPISODE_TITLE).ifBlank { episodeUrl },
                    watchedAt = obj.optLong(KEY_WATCHED_AT, 0L),
                ),
            )
        }
        return result
    }

    private fun ViewingHistoryEntry.toJson(): JSONObject = JSONObject().apply {
        put(KEY_MEDIA_URL, mediaUrl)
        put(KEY_TITLE, title)
        putOpt(KEY_COVER_URL, coverUrl)
        put(KEY_SOURCE_ID, sourceId)
        put(KEY_SOURCE_NAME, sourceName)
        put(KEY_BASE_URL, baseUrl)
        put(KEY_SEARCH_TEMPLATE, searchPathTemplate)
        put(KEY_EPISODE_URL, episodeUrl)
        put(KEY_EPISODE_TITLE, episodeTitle)
        put(KEY_POSITION_MS, positionMs)
        put(KEY_DURATION_MS, durationMs)
        put(KEY_UPDATED_AT, updatedAt)
        put(KEY_ORIGIN, origin.name)
    }

    private fun WatchedEntry.toJson(): JSONObject = JSONObject().apply {
        put(KEY_MEDIA_URL, mediaUrl)
        put(KEY_TITLE, title)
        putOpt(KEY_COVER_URL, coverUrl)
        put(KEY_SOURCE_ID, sourceId)
        put(KEY_SOURCE_NAME, sourceName)
        put(KEY_BASE_URL, baseUrl)
        put(KEY_SEARCH_TEMPLATE, searchPathTemplate)
        put(KEY_EPISODE_URL, episodeUrl)
        put(KEY_EPISODE_TITLE, episodeTitle)
        put(KEY_WATCHED_AT, watchedAt)
    }

    companion object {
        const val MAX_VIEWING_ENTRIES = 100
        const val MAX_WATCHED_ENTRIES = 300
        private const val COMPLETION_MARGIN_MS = 2_000L
        private const val MIN_PROGRESS_MS = 2_000L
        private const val PREFS_NAME = "yoru_history"
        private const val KEY_DATA = "data"
        private const val KEY_VERSION = "version"
        private const val SCHEMA_VERSION = 2
        private const val KEY_VIEWING = "viewing"
        private const val KEY_WATCHED = "watched"
        private const val KEY_MEDIA_URL = "mediaUrl"
        private const val KEY_TITLE = "title"
        private const val KEY_COVER_URL = "coverUrl"
        private const val KEY_SOURCE_ID = "sourceId"
        private const val KEY_SOURCE_NAME = "sourceName"
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_SEARCH_TEMPLATE = "searchPathTemplate"
        private const val KEY_EPISODE_URL = "episodeUrl"
        private const val KEY_EPISODE_TITLE = "episodeTitle"
        private const val KEY_POSITION_MS = "positionMs"
        private const val KEY_DURATION_MS = "durationMs"
        private const val KEY_UPDATED_AT = "updatedAt"
        private const val KEY_ORIGIN = "origin"
        private const val KEY_WATCHED_AT = "watchedAt"
    }
}
