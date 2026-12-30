package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.concurrent.CopyOnWriteArraySet

/** Paletas cerradas de Yoru. No se combinan entre sí. */
enum class ThemeId(val storageValue: String) {
    JADE("JADE"),
    EMBER("EMBER"),
    PAPEL("PAPEL"),
    NEUTRAL("NEUTRAL");

    companion object {
        fun fromStorage(value: String?): ThemeId? =
            entries.firstOrNull { it.storageValue.equals(value?.trim(), ignoreCase = true) }
    }
}

enum class DataSaverMode(val storageValue: String) {
    OFF("OFF"),
    CELLULAR("CELLULAR"),
    ALWAYS("ALWAYS");

    companion object {
        fun fromStorage(value: String?): DataSaverMode {
            val normalized = value?.trim().orEmpty()
            return entries.firstOrNull { it.storageValue.equals(normalized, ignoreCase = true) }
                ?: OFF
        }
    }
}

data class NetworkStatus(
    val connected: Boolean,
    val cellular: Boolean,
    val metered: Boolean,
    val systemDataSaver: Boolean,
    val vpn: Boolean,
)

object AppSettings {

    private const val PREFS_NAME = "yoru_settings"
    private const val KEY_DATA_SAVER = "dataSaverMode"
    private const val KEY_USER_LABEL = "userLabel"
    private const val KEY_THEME_ID = "themeId"
    private const val LEGACY_KEY_THEME_MODE = "themeMode"
    private const val LEGACY_KEY_THEME_ACCENT = "themeAccent"
    private const val KEY_WEBVIEW_STRICT = "webViewStrict"
    private const val KEY_LAST_DIAGNOSTIC = "lastDiagnostic"

    fun interface ThemeChangeListener {
        fun onThemeChanged()
    }

    private val themeListeners = CopyOnWriteArraySet<ThemeChangeListener>()

    fun addThemeListener(listener: ThemeChangeListener) {
        themeListeners.add(listener)
    }

    fun removeThemeListener(listener: ThemeChangeListener) {
        themeListeners.remove(listener)
    }

    /**
     * Migración retrocompatible del esquema anterior (themeMode + themeAccent):
     * LIGHT -> Papel; DARK + JADE -> Yoru Jade; cualquier otro DARK -> Kintsugi Ember.
     * Instalación nueva (sin ninguna clave) -> Yoru Jade.
     */
    fun getThemeId(context: Context): ThemeId {
        val prefs = prefs(context)
        ThemeId.fromStorage(prefs.getString(KEY_THEME_ID, null))?.let { return it }
        val legacyMode = prefs.getString(LEGACY_KEY_THEME_MODE, null)
        val legacyAccent = prefs.getString(LEGACY_KEY_THEME_ACCENT, null)
        val migrated = when {
            legacyMode == null && legacyAccent == null -> ThemeId.JADE
            legacyMode.equals("LIGHT", ignoreCase = true) -> ThemeId.PAPEL
            legacyAccent.equals("JADE", ignoreCase = true) -> ThemeId.JADE
            else -> ThemeId.EMBER
        }
        prefs.edit()
            .putString(KEY_THEME_ID, migrated.storageValue)
            .remove(LEGACY_KEY_THEME_MODE)
            .remove(LEGACY_KEY_THEME_ACCENT)
            .apply()
        return migrated
    }

    fun setThemeId(context: Context, themeId: ThemeId) {
        if (getThemeId(context) == themeId) return
        prefs(context).edit()
            .putString(KEY_THEME_ID, themeId.storageValue)
            .remove(LEGACY_KEY_THEME_MODE)
            .remove(LEGACY_KEY_THEME_ACCENT)
            .apply()
        notifyThemeChanged()
    }

    fun themeSignature(context: Context): String = getThemeId(context).storageValue

    private fun notifyThemeChanged() {
        themeListeners.forEach { listener -> runCatching { listener.onThemeChanged() } }
    }

    fun isWebViewStrict(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WEBVIEW_STRICT, false)

    fun setWebViewStrict(context: Context, strict: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEBVIEW_STRICT, strict).apply()
    }

    fun getLastDiagnostic(context: Context): String =
        prefs(context).getString(KEY_LAST_DIAGNOSTIC, "").orEmpty()

    fun setLastDiagnostic(context: Context, reason: String) {
        prefs(context).edit()
            .putString(KEY_LAST_DIAGNOSTIC, reason.trim().take(240))
            .apply()
    }

    fun clearLastDiagnostic(context: Context) {
        prefs(context).edit().remove(KEY_LAST_DIAGNOSTIC).apply()
    }

    fun getDataSaverMode(context: Context): DataSaverMode =
        DataSaverMode.fromStorage(
            prefs(context).getString(KEY_DATA_SAVER, DataSaverMode.OFF.storageValue),
        )

    fun setDataSaverMode(context: Context, mode: DataSaverMode) {
        prefs(context).edit().putString(KEY_DATA_SAVER, mode.storageValue).apply()
    }

    fun getUserLabel(context: Context): String =
        prefs(context).getString(KEY_USER_LABEL, "").orEmpty()

    fun setUserLabel(context: Context, label: String) {
        prefs(context).edit().putString(KEY_USER_LABEL, label).apply()
    }

    /**
     * Estado real de red: transporte activo, medido (cellular/hotspot con
     * límite), VPN y restricción de datos en segundo plano del sistema.
     */
    fun getNetworkStatus(context: Context): NetworkStatus {
        return try {
            val connectivityManager = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (connectivityManager == null) {
                NetworkStatus(false, false, false, false, false)
            } else {
                val network = connectivityManager.activeNetwork
                val capabilities = network?.let {
                    connectivityManager.getNetworkCapabilities(it)
                }
                val connected = capabilities != null &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val cellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                val vpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                val metered = connected && (
                    !capabilities!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                        connectivityManager.isActiveNetworkMetered
                    )
                val systemSaver = connectivityManager.restrictBackgroundStatus ==
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
                NetworkStatus(
                    connected = connected,
                    cellular = cellular,
                    metered = metered,
                    systemDataSaver = systemSaver,
                    vpn = vpn,
                )
            }
        } catch (_: Exception) {
            NetworkStatus(false, false, false, false, false)
        }
    }

    fun isDataSaverActive(
        context: Context,
        mode: DataSaverMode = getDataSaverMode(context),
    ): Boolean = when (mode) {
        DataSaverMode.OFF -> false
        DataSaverMode.ALWAYS -> true
        DataSaverMode.CELLULAR -> {
            val status = getNetworkStatus(context)
            status.cellular || (status.connected && status.metered) || status.systemDataSaver
        }
    }

    fun isOnCellular(context: Context): Boolean = getNetworkStatus(context).cellular

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
