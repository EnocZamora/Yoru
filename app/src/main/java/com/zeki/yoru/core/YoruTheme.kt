package com.zeki.yoru.core

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.zeki.yoru.R

/** Tokens resueltos para aplicar el tema en vivo sin recrear reproductor/WebView. */
object YoruTheme {

    data class Palette(
        val themeId: ThemeId,
        val background: Int,
        val surface: Int,
        val elevated: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val disabledText: Int,
        val accent: Int,
        val onAccent: Int,
        val accentPressed: Int,
        val error: Int,
        val overlay: Int,
        val noticeBackground: Int,
        val playerScrim: Int,
        val healthGreen: Int,
        val healthAmber: Int,
        val healthRed: Int,
        val healthGray: Int,
    ) {
        fun actionTextCsl(): ColorStateList = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_pressed),
                intArrayOf(),
            ),
            intArrayOf(disabledText, onAccent, onAccent),
        )

        fun chipTextCsl(): ColorStateList = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_selected),
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(android.R.attr.state_pressed),
                intArrayOf(),
            ),
            intArrayOf(disabledText, onAccent, onAccent, textPrimary, textPrimary),
        )

        fun controlTintCsl(): ColorStateList = ColorStateList(
            arrayOf(
                intArrayOf(-android.R.attr.state_enabled),
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(android.R.attr.state_selected),
                intArrayOf(),
            ),
            intArrayOf(disabledText, accent, accent, textSecondary),
        )

    }

    fun themeRes(themeId: ThemeId): Int = when (themeId) {
        ThemeId.JADE -> R.style.Theme_Yoru
        ThemeId.EMBER -> R.style.Theme_Yoru_Ember
        ThemeId.PAPEL -> R.style.Theme_Yoru_Papel
        ThemeId.NEUTRAL -> R.style.Theme_Yoru_Neutral
    }

    /** Debe llamarse antes de super.onCreate() para que el layout use el tema correcto. */
    fun prepare(activity: AppCompatActivity) {
        activity.setTheme(themeRes(AppSettings.getThemeId(activity)))
    }

    /**
     * Resuelve la paleta según la preferencia persistida, no según la
     * configuración congelada de la Activity: así Player/WebView pueden
     * actualizar colores en vivo sin recrearse ni perder su sesión.
     */
    fun palette(context: Context): Palette {
        val id = AppSettings.getThemeId(context)
        fun c(resId: Int): Int = ContextCompat.getColor(context, resId)
        return when (id) {
            ThemeId.JADE -> Palette(
                themeId = id,
                background = c(R.color.jade_bg),
                surface = c(R.color.jade_surface),
                elevated = c(R.color.jade_elevated),
                border = c(R.color.jade_border),
                textPrimary = c(R.color.jade_text_primary),
                textSecondary = c(R.color.jade_text_secondary),
                disabledText = c(R.color.jade_disabled_text),
                accent = c(R.color.jade_accent),
                onAccent = c(R.color.jade_on_accent),
                accentPressed = c(R.color.jade_accent_pressed),
                error = c(R.color.jade_error),
                overlay = c(R.color.jade_overlay),
                noticeBackground = c(R.color.jade_notice_bg),
                playerScrim = c(R.color.jade_player_scrim),
                healthGreen = c(R.color.jade_health_green),
                healthAmber = c(R.color.jade_health_amber),
                healthRed = c(R.color.jade_health_red),
                healthGray = c(R.color.jade_health_gray),
            )
            ThemeId.EMBER -> Palette(
                themeId = id,
                background = c(R.color.ember_bg),
                surface = c(R.color.ember_surface),
                elevated = c(R.color.ember_elevated),
                border = c(R.color.ember_border),
                textPrimary = c(R.color.ember_text_primary),
                textSecondary = c(R.color.ember_text_secondary),
                disabledText = c(R.color.ember_disabled_text),
                accent = c(R.color.ember_accent),
                onAccent = c(R.color.ember_on_accent),
                accentPressed = c(R.color.ember_accent_pressed),
                error = c(R.color.ember_error),
                overlay = c(R.color.ember_overlay),
                noticeBackground = c(R.color.ember_notice_bg),
                playerScrim = c(R.color.ember_player_scrim),
                healthGreen = c(R.color.ember_health_green),
                healthAmber = c(R.color.ember_health_amber),
                healthRed = c(R.color.ember_health_red),
                healthGray = c(R.color.ember_health_gray),
            )
            ThemeId.PAPEL -> Palette(
                themeId = id,
                background = c(R.color.papel_bg),
                surface = c(R.color.papel_surface),
                elevated = c(R.color.papel_elevated),
                border = c(R.color.papel_border),
                textPrimary = c(R.color.papel_text_primary),
                textSecondary = c(R.color.papel_text_secondary),
                disabledText = c(R.color.papel_disabled_text),
                accent = c(R.color.papel_accent),
                onAccent = c(R.color.papel_on_accent),
                accentPressed = c(R.color.papel_accent_pressed),
                error = c(R.color.papel_error),
                overlay = c(R.color.papel_overlay),
                noticeBackground = c(R.color.papel_notice_bg),
                playerScrim = c(R.color.papel_player_scrim),
                healthGreen = c(R.color.papel_health_green),
                healthAmber = c(R.color.papel_health_amber),
                healthRed = c(R.color.papel_health_red),
                healthGray = c(R.color.papel_health_gray),
            )
            ThemeId.NEUTRAL -> Palette(
                themeId = id,
                background = c(R.color.neutral_bg),
                surface = c(R.color.neutral_surface),
                elevated = c(R.color.neutral_elevated),
                border = c(R.color.neutral_border),
                textPrimary = c(R.color.neutral_text_primary),
                textSecondary = c(R.color.neutral_text_secondary),
                disabledText = c(R.color.neutral_disabled_text),
                accent = c(R.color.neutral_accent),
                onAccent = c(R.color.neutral_on_accent),
                accentPressed = c(R.color.neutral_accent_pressed),
                error = c(R.color.neutral_error),
                overlay = c(R.color.neutral_overlay),
                noticeBackground = c(R.color.neutral_notice_bg),
                playerScrim = c(R.color.neutral_player_scrim),
                healthGreen = c(R.color.neutral_health_green),
                healthAmber = c(R.color.neutral_health_amber),
                healthRed = c(R.color.neutral_health_red),
                healthGray = c(R.color.neutral_health_gray),
            )
        }
    }

    fun healthColor(palette: Palette, status: SourceHealthStatus): Int = when (status) {
        SourceHealthStatus.GREEN -> palette.healthGreen
        SourceHealthStatus.AMBER -> palette.healthAmber
        SourceHealthStatus.RED -> palette.healthRed
        SourceHealthStatus.UNTESTED -> palette.healthGray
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
