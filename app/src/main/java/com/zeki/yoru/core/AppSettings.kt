package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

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

object AppSettings {

    private const val PREFS_NAME = "yoru_settings"
    private const val KEY_DATA_SAVER = "dataSaverMode"
    private const val KEY_USER_LABEL = "userLabel"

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

    fun isDataSaverActive(
        context: Context,
        mode: DataSaverMode = getDataSaverMode(context),
    ): Boolean = when (mode) {
        DataSaverMode.OFF -> false
        DataSaverMode.ALWAYS -> true
        DataSaverMode.CELLULAR -> isOnCellular(context)
    }

    fun isOnCellular(context: Context): Boolean {
        return try {
            val connectivityManager = context.applicationContext
                .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = connectivityManager.activeNetwork ?: return false
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        } catch (_: Exception) {
            false
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
