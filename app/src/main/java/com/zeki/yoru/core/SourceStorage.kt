package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistencia local de las fuentes usando SharedPreferences + JSON.
 * No contiene fuentes por defecto: si no hay nada guardado devuelve una lista vacía.
 */
class SourceStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getSources(): List<Source> {
        val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    obj.toSourceOrNull()?.let(::add)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveSources(sources: List<Source>) {
        val array = JSONArray()
        sources.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_SOURCES, array.toString()).apply()
    }

    @Synchronized
    fun addOrUpdate(source: Source) {
        val current = getSources().toMutableList()
        val index = current.indexOfFirst { it.id == source.id }
        if (index >= 0) {
            current[index] = source
        } else {
            current.add(source)
        }
        saveSources(current)
    }

    @Synchronized
    fun toggleEnabled(id: String) {
        val current = getSources().toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return
        val existing = current[index]
        current[index] = existing.copy(enabled = !existing.enabled)
        saveSources(current)
    }

    @Synchronized
    fun delete(id: String) {
        val current = getSources()
        val filtered = current.filterNot { it.id == id }
        if (filtered.size != current.size) {
            saveSources(filtered)
        }
    }

    private fun Source.toJson(): JSONObject = JSONObject().apply {
        put(KEY_ID, id)
        put(KEY_NAME, name)
        put(KEY_BASE_URL, baseUrl)
        put(KEY_SEARCH_PATH_TEMPLATE, searchPathTemplate)
        put(KEY_ENABLED, enabled)
    }

    private fun JSONObject.toSourceOrNull(): Source? {
        val id = optString(KEY_ID).takeIf { it.isNotBlank() } ?: return null
        val name = optString(KEY_NAME).takeIf { it.isNotBlank() } ?: return null
        val baseUrl = optString(KEY_BASE_URL).takeIf { it.isNotBlank() } ?: return null
        val searchPathTemplate =
            optString(KEY_SEARCH_PATH_TEMPLATE).takeIf { it.isNotBlank() } ?: return null
        return Source(
            id = id,
            name = name,
            baseUrl = baseUrl,
            searchPathTemplate = searchPathTemplate,
            enabled = optBoolean(KEY_ENABLED, true),
        )
    }

    private companion object {
        const val PREFS_NAME = "yoru_sources"
        const val KEY_SOURCES = "sources"

        const val KEY_ID = "id"
        const val KEY_NAME = "name"
        const val KEY_BASE_URL = "baseUrl"
        const val KEY_SEARCH_PATH_TEMPLATE = "searchPathTemplate"
        const val KEY_ENABLED = "enabled"
    }
}
