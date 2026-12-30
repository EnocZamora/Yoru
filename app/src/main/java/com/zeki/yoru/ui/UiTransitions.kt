package com.zeki.yoru.ui

import android.app.Dialog
import android.view.animation.DecelerateInterpolator

private const val ENTER_DURATION_MS = 180L

/**
 * Entrada sutil para diálogos: opacidad + escala (0.96 -> 1) en 180 ms.
 * Solo anima propiedades de render, nunca layout, y siempre está acotada.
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
