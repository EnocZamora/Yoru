package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class SourceTaxonomy(
    val sourceId: String,
    val baseUrl: String,
    val detected: List<CatalogCategory>,
    val userDefined: List<CatalogCategory>,
    val updatedAt: Long,
) {
    fun allCategories(): List<CatalogCategory> = detected + userDefined
}

/**
 * Taxonomía por fuente cacheada en SharedPreferences + JSON versionado.
 * Guarda categorías detectadas y definidas por el usuario con TTL para evitar
 * escaneos repetidos en cada apertura de la pantalla de búsqueda.
 */
class TaxonomyStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getFresh(source: Source, now: Long = System.currentTimeMillis()): SourceTaxonomy? {
        val cached = getAny(source) ?: return null
        if (now - cached.updatedAt > DEFAULT_TTL_MS) return null
        return cached
    }

    @Synchronized
    fun getAny(source: Source): SourceTaxonomy? {
        val taxonomy = readAll()[source.id] ?: return null
        if (!sameBaseUrl(taxonomy.baseUrl, source.baseUrl)) return null
        return taxonomy
    }

    @Synchronized
    fun saveDetected(source: Source, categories: List<CatalogCategory>) {
        val all = readAll()
        val existing = all[source.id]
        val user = if (existing != null && sameBaseUrl(existing.baseUrl, source.baseUrl)) {
            existing.userDefined
        } else {
            existing?.userDefined.orEmpty()
        }
        all[source.id] = SourceTaxonomy(
            sourceId = source.id,
            baseUrl = source.baseUrl,
            detected = categories.filterNot { it.userDefined },
            userDefined = user,
            updatedAt = System.currentTimeMillis(),
        )
        writeAll(all)
    }

    @Synchronized
    fun saveUserCategories(source: Source, categories: List<CatalogCategory>) {
        val all = readAll()
        val existing = all[source.id]
        val detected = if (existing != null && sameBaseUrl(existing.baseUrl, source.baseUrl)) {
            existing.detected
        } else {
            existing?.detected.orEmpty()
        }
        all[source.id] = SourceTaxonomy(
            sourceId = source.id,
            baseUrl = source.baseUrl,
            detected = detected,
            userDefined = categories,
            updatedAt = System.currentTimeMillis(),
        )
        writeAll(all)
    }

    /** Parsea el texto opcional "Nombre=/ruta; Otro=https://..." del diálogo. */
    fun parseUserCategories(source: Source, raw: String): List<CatalogCategory> {
        if (raw.isBlank()) return emptyList()
        val resolved = ArrayList<CatalogCategory>()
        val seen = HashSet<String>()
        val chunks = raw.split('\n', ';')
        for (chunk in chunks) {
            val line = chunk.trim()
            if (line.isEmpty()) continue
            val separatorIndex = line.indexOf('=')
            if (separatorIndex <= 0) continue
            val name = line.substring(0, separatorIndex).trim()
            val rawUrl = line.substring(separatorIndex + 1).trim()
            if (name.isEmpty() || rawUrl.isEmpty()) continue
            val url = SourceResolver.resolveAgainst(source.baseUrl, rawUrl) ?: continue
            val id = "user:${SourceResolver.normalizeSlug(name)}"
            if (!seen.add(id)) continue
            resolved.add(
                CatalogCategory(
                    id = id,
                    name = name,
                    url = url,
                    isGenre = false,
                    section = "custom",
                    userDefined = true,
                ),
            )
            if (resolved.size >= MAX_USER_CATEGORIES) break
        }
        return resolved
    }

    @Synchronized
    fun clearSource(sourceId: String) {
        val all = readAll()
        if (all.remove(sourceId) != null) writeAll(all)
    }

    @Synchronized
    fun clearAll() = writeAll(emptyMap())

    private fun sameBaseUrl(a: String, b: String): Boolean =
        SourceResolver.normalizedBaseUrl(a) == SourceResolver.normalizedBaseUrl(b)

    private fun readAll(): MutableMap<String, SourceTaxonomy> {
        val raw = prefs.getString(KEY_DATA, null) ?: return LinkedHashMap()
        return try {
            val root = JSONObject(raw)
            val array = root.optJSONArray(KEY_ENTRIES) ?: JSONArray()
            val result = LinkedHashMap<String, SourceTaxonomy>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val taxonomy = parseTaxonomy(obj) ?: continue
                result[taxonomy.sourceId] = taxonomy
            }
            result
        } catch (_: Exception) {
            LinkedHashMap()
        }
    }

    private fun writeAll(items: Map<String, SourceTaxonomy>) {
        val array = JSONArray()
        items.values.forEach { array.put(taxonomyToJson(it)) }
        val root = JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_ENTRIES, array)
        }
        prefs.edit().putString(KEY_DATA, root.toString()).apply()
    }

    private fun taxonomyToJson(item: SourceTaxonomy): JSONObject = JSONObject().apply {
        put(KEY_SOURCE_ID, item.sourceId)
        put(KEY_BASE_URL, item.baseUrl)
        put(KEY_UPDATED_AT, item.updatedAt)
        put(KEY_DETECTED, categoriesToJson(item.detected))
        put(KEY_USER_DEFINED, categoriesToJson(item.userDefined))
    }

    private fun parseTaxonomy(obj: JSONObject): SourceTaxonomy? {
        val sourceId = obj.optString(KEY_SOURCE_ID).takeIf { it.isNotBlank() } ?: return null
        val baseUrl = obj.optString(KEY_BASE_URL).orEmpty()
        val updatedAt = obj.optLong(KEY_UPDATED_AT, 0L)
        return SourceTaxonomy(
            sourceId = sourceId,
            baseUrl = baseUrl,
            detected = parseCategories(obj.optJSONArray(KEY_DETECTED)),
            userDefined = parseCategories(obj.optJSONArray(KEY_USER_DEFINED)),
            updatedAt = updatedAt,
        )
    }

    private fun categoriesToJson(categories: List<CatalogCategory>): JSONArray {
        val array = JSONArray()
        categories.forEach { category ->
            array.put(
                JSONObject().apply {
                    put(KEY_ID, category.id)
                    put(KEY_NAME, category.name)
                    put(KEY_URL, category.url)
                    put(KEY_IS_GENRE, category.isGenre)
                    put(KEY_SECTION, category.section)
                    put(KEY_USER_DEFINED, category.userDefined)
                },
            )
        }
        return array
    }

    private fun parseCategories(array: JSONArray?): List<CatalogCategory> {
        if (array == null) return emptyList()
        val result = ArrayList<CatalogCategory>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString(KEY_ID).takeIf { it.isNotBlank() } ?: continue
            val name = obj.optString(KEY_NAME).takeIf { it.isNotBlank() } ?: continue
            val url = obj.optString(KEY_URL).takeIf { it.isNotBlank() } ?: continue
            result.add(
                CatalogCategory(
                    id = id,
                    name = name,
                    url = url,
                    isGenre = obj.optBoolean(KEY_IS_GENRE, false),
                    section = obj.optString(KEY_SECTION),
                    userDefined = obj.optBoolean(KEY_USER_DEFINED, false),
                ),
            )
        }
        return result
    }

    companion object {
        const val DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_USER_CATEGORIES = 12
        private const val PREFS_NAME = "yoru_taxonomy"
        private const val KEY_DATA = "taxonomy"
        private const val SCHEMA_VERSION = 1
        private const val KEY_VERSION = "version"
        private const val KEY_ENTRIES = "entries"
        private const val KEY_SOURCE_ID = "sourceId"
        private const val KEY_BASE_URL = "baseUrl"
        private const val KEY_UPDATED_AT = "updatedAt"
        private const val KEY_DETECTED = "detected"
        private const val KEY_USER_DEFINED = "userDefined"
        private const val KEY_ID = "id"
        private const val KEY_NAME = "name"
        private const val KEY_URL = "url"
        private const val KEY_IS_GENRE = "isGenre"
        private const val KEY_SECTION = "section"
    }
}
