package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Historial corto de búsquedas recientes (máximo [MAX_QUERIES]) guardado en
 * SharedPreferences + JSON, sin duplicados y con la consulta más reciente primero.
 */
class SearchHistoryStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getQueries(): List<String> {
        val raw = prefs.getString(KEY_QUERIES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val queries = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val query = array.optString(i).trim()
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

        val array = JSONArray()
        updated.forEach { array.put(it) }
        prefs.edit().putString(KEY_QUERIES, array.toString()).apply()
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_QUERIES).apply()
    }

    private companion object {
        const val PREFS_NAME = "yoru_search_history"
        const val KEY_QUERIES = "queries"
        const val MAX_QUERIES = 10
    }
}
