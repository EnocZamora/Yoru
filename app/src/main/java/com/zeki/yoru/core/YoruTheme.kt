package com.zeki.yoru.core

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.zeki.yoru.R

/** Tokens resueltos para aplicar el tema en vivo sin recrear reproductor/WebView. */
object YoruTheme {

    data class Palette(
        val background: Int,
        val surface: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val error: Int,
        val overlay: Int,
        val noticeBackground: Int,
        val accent: Int,
        val onAccent: Int,
    )

    fun prepare(activity: AppCompatActivity) {
        val dark = AppSettings.getThemeMode(activity) == ThemeMode.DARK
        activity.delegate.localNightMode = if (dark) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        val overlay = when (AppSettings.getThemeAccent(activity)) {
            ThemeAccent.AMBER -> R.style.ThemeOverlay_Yoru_AccentAmber
            ThemeAccent.JADE -> R.style.ThemeOverlay_Yoru_AccentJade
            ThemeAccent.YORU -> 0
        }
        if (overlay != 0) activity.theme.applyStyle(overlay, true)
    }

    /**
     * Resuelve la paleta según la preferencia persistida, no según la
     * configuración congelada de la Activity: así Player/WebView pueden
     * actualizar colores en vivo sin recrearse ni perder su sesión.
     */
    fun palette(context: Context): Palette {
        val themed = paletteContext(context)
        val (accentRes, onAccentRes) = when (AppSettings.getThemeAccent(context)) {
            ThemeAccent.YORU -> R.color.yoru_accent_yoru to R.color.yoru_on_accent_yoru
            ThemeAccent.AMBER -> R.color.yoru_accent_amber to R.color.yoru_on_accent_amber
            ThemeAccent.JADE -> R.color.yoru_accent_jade to R.color.yoru_on_accent_jade
        }
        return Palette(
            background = ContextCompat.getColor(themed, R.color.yoru_bg),
            surface = ContextCompat.getColor(themed, R.color.yoru_surface),
            border = ContextCompat.getColor(themed, R.color.yoru_border),
            textPrimary = ContextCompat.getColor(themed, R.color.yoru_text_primary),
            textSecondary = ContextCompat.getColor(themed, R.color.yoru_text_secondary),
            error = ContextCompat.getColor(themed, R.color.yoru_error),
            overlay = ContextCompat.getColor(themed, R.color.yoru_overlay),
            noticeBackground = ContextCompat.getColor(themed, R.color.yoru_notice_bg),
            accent = ContextCompat.getColor(themed, accentRes),
            onAccent = ContextCompat.getColor(themed, onAccentRes),
        )
    }

    private fun paletteContext(context: Context): Context {
        val dark = AppSettings.getThemeMode(context) == ThemeMode.DARK
        val config = Configuration(context.resources.configuration)
        val nightBits = if (dark) {
            Configuration.UI_MODE_NIGHT_YES
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBits
        return context.createConfigurationContext(config)
    }

    fun applySystemBars(activity: Activity, background: Int) {
        activity.window?.apply {
            statusBarColor = background
            navigationBarColor = background
            decorView.setBackgroundColor(background)
            val darkIcons = Color.red(background) * 0.299 +
                Color.green(background) * 0.587 +
                Color.blue(background) * 0.114 > 150
            WindowCompat.getInsetsController(this, decorView).apply {
                isAppearanceLightStatusBars = darkIcons
                isAppearanceLightNavigationBars = darkIcons
            }
        }
    }
}
