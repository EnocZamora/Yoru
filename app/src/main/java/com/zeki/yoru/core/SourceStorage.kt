package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistencia local de las fuentes usando SharedPreferences + JSON versionado.
 * No contiene fuentes por defecto: si no hay nada guardado devuelve una lista vacía.
 * Migra de forma segura el formato legado (array plano).
 */
class SourceStorage(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getSources(): List<Source> {
        val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
        return try {
            val array = parseSourcesArray(raw)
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
        val root = JSONObject().apply {
            put(KEY_VERSION, SCHEMA_VERSION)
            put(KEY_ITEMS, array)
        }
        prefs.edit().putString(KEY_SOURCES, root.toString()).apply()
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

    /** Persiste el resultado de la comprobación manual de compatibilidad de una fuente. */
    @Synchronized
    fun updateHealth(
        id: String,
        status: SourceHealthStatus,
        reason: String,
        checkedAt: Long = System.currentTimeMillis(),
    ) {
        val current = getSources().toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return
        current[index] = current[index].copy(
            healthStatus = status,
            healthReason = reason.trim().take(240),
            healthCheckedAt = checkedAt,
        )
        saveSources(current)
    }

    @Synchronized
    fun clearOptionalTemplates(): Int {
        val current = getSources()
        var changed = 0
        val updated = current.map { source ->
            val config = source.extractorConfig
            if (config.detailTemplate.isBlank() && config.episodeTemplate.isBlank()) {
                source
            } else {
                changed++
                source.copy(
                    extractorConfig = config.copy(
                        detailTemplate = "",
                        episodeTemplate = "",
                    ),
                )
            }
        }
        if (changed > 0) saveSources(updated)
        return changed
    }

    private fun parseSourcesArray(raw: String): JSONArray {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val root = JSONObject(trimmed)
            root.optJSONArray(KEY_ITEMS) ?: JSONArray()
        }
    }

    private fun Source.toJson(): JSONObject = JSONObject().apply {
        put(KEY_ID, id)
        put(KEY_NAME, name)
        put(KEY_BASE_URL, baseUrl)
        put(KEY_SEARCH_PATH_TEMPLATE, searchPathTemplate)
        put(KEY_ENABLED, enabled)
        put(KEY_ADAPTER_ID, adapterId)
        put(KEY_EXTRACTOR_CONFIG, extractorConfig.toJson())
        put(KEY_HEALTH_STATUS, healthStatus.storageValue)
        put(KEY_HEALTH_REASON, healthReason)
        put(KEY_HEALTH_CHECKED_AT, healthCheckedAt)
    }

    private fun JSONObject.toSourceOrNull(): Source? {
        val id = optString(KEY_ID).takeIf { it.isNotBlank() } ?: return null
        val name = optString(KEY_NAME).takeIf { it.isNotBlank() } ?: return null
        val baseUrl = optString(KEY_BASE_URL).takeIf { it.isNotBlank() } ?: return null
        val template = optString(KEY_SEARCH_PATH_TEMPLATE).trim()
            .ifBlank { DEFAULT_SEARCH_TEMPLATE }
        val adapter = optString(KEY_ADAPTER_ID, AdapterIds.AUTO)
            .takeIf { it.isNotBlank() } ?: AdapterIds.AUTO
        return Source(
            id = id,
            name = name,
            baseUrl = baseUrl,
            searchPathTemplate = template,
            enabled = optBoolean(KEY_ENABLED, true),
            adapterId = adapter,
            extractorConfig = optJSONObject(KEY_EXTRACTOR_CONFIG)?.toExtractorConfigOrEmpty()
                ?: ExtractorConfig(),
            healthStatus = SourceHealthStatus.fromStorage(optString(KEY_HEALTH_STATUS, null)),
            healthReason = optString(KEY_HEALTH_REASON, ""),
            healthCheckedAt = optLong(KEY_HEALTH_CHECKED_AT, 0L),
        )
    }

    private fun ExtractorConfig.toJson(): JSONObject = JSONObject().apply {
        put(KEY_RESULT_SELECTOR, resultSelector)
        put(KEY_TITLE_SELECTOR, titleSelector)
        put(KEY_LINK_SELECTOR, linkSelector)
        put(KEY_COVER_SELECTOR, coverSelector)
        put(KEY_EPISODE_SELECTOR, episodeSelector)
        put(KEY_SERVER_SELECTOR, serverSelector)
        put(KEY_PAGINATION_SELECTOR, paginationSelector)
        put(KEY_DETAIL_TITLE_SELECTOR, detailTitleSelector)
        put(KEY_DETAIL_COVER_SELECTOR, detailCoverSelector)
        put(KEY_SYNOPSIS_SELECTOR, synopsisSelector)
        put(KEY_CUSTOM_CATEGORIES, customCategories)
        put(KEY_DETAIL_TEMPLATE, detailTemplate)
        put(KEY_EPISODE_TEMPLATE, episodeTemplate)
    }

    private fun JSONObject.toExtractorConfigOrEmpty(): ExtractorConfig = ExtractorConfig(
        resultSelector = optString(KEY_RESULT_SELECTOR),
        titleSelector = optString(KEY_TITLE_SELECTOR),
        linkSelector = optString(KEY_LINK_SELECTOR),
        coverSelector = optString(KEY_COVER_SELECTOR),
        episodeSelector = optString(KEY_EPISODE_SELECTOR),
        serverSelector = optString(KEY_SERVER_SELECTOR),
        paginationSelector = optString(KEY_PAGINATION_SELECTOR),
        detailTitleSelector = optString(KEY_DETAIL_TITLE_SELECTOR),
        detailCoverSelector = optString(KEY_DETAIL_COVER_SELECTOR),
        synopsisSelector = optString(KEY_SYNOPSIS_SELECTOR),
        customCategories = optString(KEY_CUSTOM_CATEGORIES),
        detailTemplate = optString(KEY_DETAIL_TEMPLATE),
        episodeTemplate = optString(KEY_EPISODE_TEMPLATE),
    )

    private companion object {
        const val DEFAULT_SEARCH_TEMPLATE = "/?s={query}"
        const val PREFS_NAME = "yoru_sources"
        const val KEY_SOURCES = "sources"
        const val KEY_VERSION = "version"
        const val KEY_ITEMS = "sources"
        const val SCHEMA_VERSION = 4

        const val KEY_HEALTH_STATUS = "healthStatus"
        const val KEY_HEALTH_REASON = "healthReason"
        const val KEY_HEALTH_CHECKED_AT = "healthCheckedAt"

        const val KEY_ID = "id"
        const val KEY_NAME = "name"
        const val KEY_BASE_URL = "baseUrl"
        const val KEY_SEARCH_PATH_TEMPLATE = "searchPathTemplate"
        const val KEY_ENABLED = "enabled"
        const val KEY_ADAPTER_ID = "adapterId"
        const val KEY_EXTRACTOR_CONFIG = "extractorConfig"

        const val KEY_RESULT_SELECTOR = "resultSelector"
        const val KEY_TITLE_SELECTOR = "titleSelector"
        const val KEY_LINK_SELECTOR = "linkSelector"
        const val KEY_COVER_SELECTOR = "coverSelector"
        const val KEY_EPISODE_SELECTOR = "episodeSelector"
        const val KEY_SERVER_SELECTOR = "serverSelector"
        const val KEY_PAGINATION_SELECTOR = "paginationSelector"
        const val KEY_DETAIL_TITLE_SELECTOR = "detailTitleSelector"
        const val KEY_DETAIL_COVER_SELECTOR = "detailCoverSelector"
        const val KEY_SYNOPSIS_SELECTOR = "synopsisSelector"
        const val KEY_CUSTOM_CATEGORIES = "customCategories"
        const val KEY_DETAIL_TEMPLATE = "detailTemplate"
        const val KEY_EPISODE_TEMPLATE = "episodeTemplate"
    }
}
