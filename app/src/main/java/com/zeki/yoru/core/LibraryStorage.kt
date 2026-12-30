package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class LibraryEntry(
    val mediaUrl: String,
    val title: String,
    val coverUrl: String? = null,
    val sourceId: String,
    val sourceName: String,
    val baseUrl: String,
    val searchPathTemplate: String,
    val isFavorite: Boolean = false,
    val watchLater: Boolean = false,
    val isCompleted: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toSource(): Source = Source(
        id = sourceId,
        name = sourceName,
        baseUrl = baseUrl,
        searchPathTemplate = searchPathTemplate,
    )
}

/**
 * Biblioteca local de animes (Favoritos / Ver después) con SharedPreferences + JSON.
 * El formato actual es versionado; si encuentra el array legado lo migra de
 * forma transparente en la siguiente escritura.
 */
class LibraryStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getAll(): List<LibraryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            val entries = parseEntries(raw)
            entries.sortByDescending { it.updatedAt }
            entries
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun getFavorites(): List<LibraryEntry> = getAll().filter { it.isFavorite }

    @Synchronized
    fun getWatchLater(): List<LibraryEntry> = getAll().filter { it.watchLater }

    @Synchronized
    fun getCompleted(): List<LibraryEntry> = getAll().filter { it.isCompleted }

    @Synchronized
    fun isFavorite(mediaUrl: String): Boolean =
        getAll().firstOrNull { it.mediaUrl == mediaUrl }?.isFavorite == true

    @Synchronized
    fun isWatchLater(mediaUrl: String): Boolean =
        getAll().firstOrNull { it.mediaUrl == mediaUrl }?.watchLater == true

    @Synchronized
    fun isCompleted(mediaUrl: String): Boolean =
        getAll().firstOrNull { it.mediaUrl == mediaUrl }?.isCompleted == true

    @Synchronized
    fun setFavorite(
        mediaUrl: String,
        title: String,
        coverUrl: String?,
        source: Source,
        favorite: Boolean,
    ) {
        updateEntry(mediaUrl, title, coverUrl, source) { it.copy(isFavorite = favorite) }
    }

    @Synchronized
    fun setWatchLater(
        mediaUrl: String,
        title: String,
        coverUrl: String?,
        source: Source,
        watchLater: Boolean,
    ) {
        updateEntry(mediaUrl, title, coverUrl, source) { it.copy(watchLater = watchLater) }
    }

    /**
     * Marca/desmarca el anime como completado o finalizado a nivel de serie.
     * Al completarlo deja de estar pendiente en "Ver después" para no duplicar
     * estados, pero conserva Favoritos y el historial de episodios (Vistos).
     */
    @Synchronized
    fun setCompleted(
        mediaUrl: String,
        title: String,
        coverUrl: String?,
        source: Source,
        completed: Boolean,
    ) {
        updateEntry(mediaUrl, title, coverUrl, source) { entry ->
            entry.copy(
                isCompleted = completed,
                watchLater = if (completed) false else entry.watchLater,
            )
        }
    }

    @Synchronized
    fun remove(mediaUrl: String) {
        val current = getAll()
        val filtered = current.filterNot { it.mediaUrl == mediaUrl }
        if (filtered.size != current.size) save(filtered)
    }

    private fun updateEntry(
        mediaUrl: String,
        title: String,
        coverUrl: String?,
        source: Source,
        transform: (LibraryEntry) -> LibraryEntry,
    ) {
        if (mediaUrl.isBlank()) return
        val entries = getAll().toMutableList()
        val index = entries.indexOfFirst { it.mediaUrl == mediaUrl }
        val existing = if (index >= 0) {
            entries[index]
        } else {
            LibraryEntry(
                mediaUrl = mediaUrl,
                title = title.trim(),
                coverUrl = coverUrl,
                sourceId = source.id,
                sourceName = source.name,
                baseUrl = source.baseUrl,
                searchPathTemplate = source.searchPathTemplate,
            )
        }

        val updated = transform(existing).copy(
            mediaUrl = mediaUrl,
            title = title.trim().ifBlank { existing.title },
            coverUrl = coverUrl ?: existing.coverUrl,
            sourceId = source.id,
            sourceName = source.name,
            baseUrl = source.baseUrl,
            searchPathTemplate = source.searchPathTemplate,
            updatedAt = System.currentTimeMillis(),
        )

        if (!updated.isFavorite && !updated.watchLater && !updated.isCompleted) {
            if (index >= 0) entries.removeAt(index)
        } else if (index >= 0) {
            entries[index] = updated
        } else {
            entries.add(updated)
        }
        save(entries)
    }

    private fun parseEntries(raw: String): List<LibraryEntry> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            // Formato legado v0: array plano de entradas; se migra al leer
            // (isCompleted=false por defecto) y se reescribe versionado al guardar.
            return parseEntriesArray(JSONArray(trimmed))
        }
        val root = JSONObject(trimmed)
        val version = root.optInt(KEY_VERSION, SCHEMA_VERSION)
        if (version > SCHEMA_VERSION) {
            // Versión futura: no destruir datos; arrancar vacío en esta versión.
            return emptyList()
        }
        return parseEntriesArray(root.optJSONArray(KEY_ITEMS) ?: JSONArray())
    }

    private fun parseEntriesArray(array: JSONArray): List<LibraryEntry> {
        val entries = ArrayList<LibraryEntry>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            obj.toEntryOrNull()?.let { entries.add(it) }
        }
        return entries
    }

    private fun save(entries: List<LibraryEntry>) {
        val array = JSONArray()
        entries.forEach { array.put(it.toJson()) }
        val root = JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_ITEMS, array)
        }
        prefs.edit().putString(KEY_ENTRIES, root.toString()).apply()
    }

    private fun LibraryEntry.toJson(): JSONObject = JSONObject().apply {
        put(KEY_MEDIA_URL, mediaUrl)
        put(KEY_TITLE, title)
        putOpt(KEY_COVER_URL, coverUrl)
        put(KEY_SOURCE_ID, sourceId)
        put(KEY_SOURCE_NAME, sourceName)
        put(KEY_BASE_URL, baseUrl)
        put(KEY_SEARCH_TEMPLATE, searchPathTemplate)
        put(KEY_FAVORITE, isFavorite)
        put(KEY_WATCH_LATER, watchLater)
        put(KEY_COMPLETED, isCompleted)
        put(KEY_UPDATED_AT, updatedAt)
    }

    private fun JSONObject.toEntryOrNull(): LibraryEntry? {
        val mediaUrl = optString(KEY_MEDIA_URL).takeIf { it.isNotBlank() } ?: return null
        val title = optString(KEY_TITLE).takeIf { it.isNotBlank() } ?: return null
        val baseUrl = optString(KEY_BASE_URL).takeIf { it.isNotBlank() } ?: return null
        val template = optString(KEY_SEARCH_TEMPLATE).takeIf { it.isNotBlank() } ?: return null
        val sourceName = optString(KEY_SOURCE_NAME).takeIf { it.isNotBlank() } ?: "Fuente"
        val sourceId = optString(KEY_SOURCE_ID).takeIf { it.isNotBlank() } ?: sourceName
        val cover = optString(KEY_COVER_URL).takeIf { it.isNotBlank() }

        return LibraryEntry(
            mediaUrl = mediaUrl,
            title = title,
            coverUrl = cover,
            sourceId = sourceId,
            sourceName = sourceName,
            baseUrl = baseUrl,
            searchPathTemplate = template,
            isFavorite = optBoolean(KEY_FAVORITE, false),
            watchLater = optBoolean(KEY_WATCH_LATER, false),
            isCompleted = optBoolean(KEY_COMPLETED, false),
            updatedAt = optLong(KEY_UPDATED_AT, 0L),
        )
    }

    private companion object {
        const val PREFS_NAME = "yoru_library"
        const val KEY_ENTRIES = "entries"
        const val KEY_VERSION = "version"
        const val KEY_ITEMS = "entries"
        const val SCHEMA_VERSION = 3

        const val KEY_MEDIA_URL = "mediaUrl"
        const val KEY_TITLE = "title"
        const val KEY_COVER_URL = "coverUrl"
        const val KEY_SOURCE_ID = "sourceId"
        const val KEY_SOURCE_NAME = "sourceName"
        const val KEY_BASE_URL = "baseUrl"
        const val KEY_SEARCH_TEMPLATE = "searchPathTemplate"
        const val KEY_FAVORITE = "isFavorite"
        const val KEY_WATCH_LATER = "watchLater"
        const val KEY_COMPLETED = "isCompleted"
        const val KEY_UPDATED_AT = "updatedAt"
    }
}
