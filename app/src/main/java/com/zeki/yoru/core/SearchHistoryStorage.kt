package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Historial corto de búsquedas recientes (máximo [MAX_QUERIES]) guardado en
 * SharedPreferences + JSON versionado, sin duplicados y con la consulta más
 * reciente primero. Migra de forma segura el formato legado (JSONArray).
 */
class SearchHistoryStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getQueries(): List<String> {
        val raw = prefs.getString(KEY_QUERIES, null) ?: return emptyList()
        return try {
            val array = parseQueries(raw)
            val queries = ArrayList<String>(array.size())
            for (query in array) {
                if (query.isNotEmpty() && queries.none { it.equals(query, ignoreCase = true) }) {
                    queries.add(query)
                }
            }
            queries
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun addQuery(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return

        val updated = ArrayList<String>(MAX_QUERIES)
        updated.add(query)
        for (existing in getQueries()) {
            if (updated.size >= MAX_QUERIES) break
            if (!existing.equals(query, ignoreCase = true)) {
                updated.add(existing)
            }
        }
        save(updated)
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_QUERIES).apply()
    }

    private fun parseQueries(raw: String): List<String> {
        val trimmed = raw.trim()
        val array = if (trimmed.startsWith("[")) {
            // Migración legado: array plano sin envoltura versionada.
            JSONArray(trimmed)
        } else {
            val root = JSONObject(trimmed)
            root.optJSONArray(KEY_ITEMS) ?: JSONArray()
        }
        val queries = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i).trim()
            if (value.isNotEmpty()) queries.add(value)
        }
        return queries
    }

    private fun save(queries: List<String>) {
        val array = JSONArray()
        queries.forEach { array.put(it) }
        val root = JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_ITEMS, array)
        }
        prefs.edit().putString(KEY_QUERIES, root.toString()).apply()
    }

    private companion object {
        const val PREFS_NAME = "yoru_search_history"
        const val KEY_QUERIES = "queries"
        const val KEY_VERSION = "version"
        const val KEY_ITEMS = "queries"
        const val SCHEMA_VERSION = 1
        const val MAX_QUERIES = 10
    }
}
