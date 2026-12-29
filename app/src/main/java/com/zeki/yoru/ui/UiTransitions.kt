package com.zeki.yoru.ui

import android.app.Dialog
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

private const val ENTER_DURATION_MS = 180L
private const val EXIT_DURATION_MS = 150L

/** Fade-in corto usando solo alpha (sin animar propiedades de layout). */
fun View.fadeIn(durationMs: Long = ENTER_DURATION_MS) {
    animate().cancel()
    animate().withEndAction(null)
    if (visibility == View.VISIBLE && alpha >= 1f) return
    if (visibility != View.VISIBLE) {
        alpha = 0f
        visibility = View.VISIBLE
    }
    animate()
        .alpha(1f)
        .setDuration(durationMs)
        .setInterpolator(DecelerateInterpolator())
        .start()
}

/**
 * Fade-out corto usando solo alpha. Con [keepSpace] la vista queda INVISIBLE
 * para reservar su espacio y evitar saltos de layout.
 */
fun View.fadeOut(
    durationMs: Long = EXIT_DURATION_MS,
    keepSpace: Boolean = false,
) {
    if (visibility != View.VISIBLE) {
        if (!keepSpace && visibility == View.INVISIBLE) visibility = View.GONE
        return
    }
    animate().cancel()
    animate().withEndAction(null)
    animate()
        .alpha(0f)
        .setDuration(durationMs)
        .setInterpolator(FastOutSlowInInterpolator())
        .withEndAction {
            if (alpha <= 0.01f) {
                visibility = if (keepSpace) View.INVISIBLE else View.GONE
                alpha = 1f
            }
        }
        .start()
}

/** Alterna visibilidad con fade; útil para estados y barras de progreso. */
fun View.fadeToggle(
    show: Boolean,
    keepSpace: Boolean = false,
    durationMs: Long = if (show) ENTER_DURATION_MS else EXIT_DURATION_MS,
) {
    if (show) fadeIn(durationMs) else fadeOut(durationMs, keepSpace)
}

/**
 * Entrada sutil para diálogos: opacidad + escala (0.96 -> 1) en 180 ms.
 * Solo anima propiedades de render, nunca layout.
 */
fun Dialog.animateIn(durationMs: Long = ENTER_DURATION_MS) {
    val decorView = window?.decorView ?: return
    decorView.animate().cancel()
    decorView.alpha = 0f
    decorView.scaleX = 0.96f
    decorView.scaleY = 0.96f
    decorView.animate()
        .alpha(1f)
        .scaleX(1f)
        .scaleY(1f)
        .setDuration(durationMs)
        .setInterpolator(DecelerateInterpolator())
        .start()
}
