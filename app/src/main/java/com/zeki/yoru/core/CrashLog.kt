package com.zeki.yoru.core

import android.content.Context
import android.content.SharedPreferences
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Capturador local, opcional y seguro del último error no controlado.
 * Guarda solo el stacktrace saneado en SharedPreferences privadas de la app,
 * nunca cabeceras HTTP ni credenciales, y no cambia el flujo normal de crash.
 */
object CrashLog {

    private const val PREFS_NAME = "yoru_diagnostics"
    private const val KEY_LAST_CRASH = "lastCrash"
    private const val MAX_CHARS = 12_000

    private val SECRET_PATTERNS = listOf(
        Regex("""gh[pousr]_[A-Za-z0-9_]+"""),
        Regex("""github_pat_[A-Za-z0-9_]+"""),
        Regex("""(?i)Bearer\s+[A-Za-z0-9._\-]+"""),
        Regex("""(?i)(token|password|passwd|secret|authorization|api[_-]?key)\s*[=:]\s*[^\s&,;]+"""),
    )

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(appContext, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun recordCaught(context: Context, throwable: Throwable) {
        runCatching { record(context.applicationContext, Thread.currentThread(), throwable) }
    }

    fun getLast(context: Context): String? {
        val raw = prefs(context).getString(KEY_LAST_CRASH, null)
        return raw?.takeIf { it.isNotBlank() }
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_LAST_CRASH).apply()
    }

    private fun record(context: Context, thread: Thread, throwable: Throwable) {
        val trace = StringWriter()
        throwable.printStackTrace(PrintWriter(trace))
        val header = buildString {
            append("Hilo: ").append(thread.name).append('\n')
            append("Hora: ").append(
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
            ).append('\n')
        }
        val sanitized = sanitize(header + trace.toString()).take(MAX_CHARS)
        prefs(context).edit().putString(KEY_LAST_CRASH, sanitized).commit()
    }

    private fun sanitize(raw: String): String {
        var result = raw
        for (pattern in SECRET_PATTERNS) {
            result = pattern.replace(result, "[redactado]")
        }
        return result
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
