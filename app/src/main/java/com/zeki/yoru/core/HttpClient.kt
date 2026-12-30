package com.zeki.yoru.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class HttpProbeResult(
    val httpCode: Int?,
    val finalUrl: String?,
    val contentType: String?,
    val elapsedMs: Long,
    val redirected: Boolean,
    val blockedHint: Boolean,
    val error: String?,
)

/**
 * Cliente HTTP único de la app.
 * Timeouts cortos (12 s) pensados para redes móviles y cookies en memoria.
 */
object HttpClient {

    const val DEFAULT_UA: String =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private const val TIMEOUT_SECONDS = 12L
    private const val MAX_BYTES_RESPONSE = 8 * 1024 * 1024
    private const val PROBE_PREVIEW_BYTES = 4096L

    private val BLOCK_BODY_HINTS = listOf(
        "just a moment",
        "cf-chl",
        "challenge-platform",
        "captcha",
        "access denied",
        "attention required",
        "request blocked",
        "enable javascript",
        "javascript is required",
        "javascript disabled",
        "waf",
    )

    private val cookieJar = MemoryCookieJar()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .cookieJar(cookieJar)
        .build()

    /**
     * Descarga el HTML de [url] y lo devuelve como texto.
     *
     * @throws IOException si la petición falla o si el código HTTP no es 2xx.
     */
    @Throws(IOException::class)
    suspend fun fetchHtml(
        url: String,
        referer: String? = null,
        userAgent: String = DEFAULT_UA,
    ): String {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .get()

        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }

        return execute(requestBuilder.build()) { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} ${response.message} al solicitar $url")
            }
            response.body?.string()
                ?: throw IOException("Respuesta sin cuerpo al solicitar $url")
        }
    }

    /**
     * Envía un formulario [formFields] por POST y devuelve la respuesta como texto.
     * Usado para endpoints AJAX de la fuente que requieren token CSRF y cookies
     * de la misma sesión en memoria.
     *
     * @throws IOException si la petición falla o si el código HTTP no es 2xx.
     */
    @Throws(IOException::class)
    suspend fun postForm(
        url: String,
        formFields: Map<String, String>,
        referer: String? = null,
        userAgent: String = DEFAULT_UA,
    ): String {
        val body = FormBody.Builder()
            .apply {
                formFields.forEach { (key, value) -> add(key, value) }
            }
            .build()
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(body)

        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }

        return execute(requestBuilder.build()) { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} ${response.message} al solicitar $url")
            }
            response.body?.string()
                ?: throw IOException("Respuesta sin cuerpo al solicitar $url")
        }
    }

    /**
     * Descarga [url] como bytes (p. ej. imágenes) con un límite de tamaño para
     * no comprometer la memoria en dispositivos modestos.
     *
     * @throws IOException si la petición falla, el HTTP no es 2xx o excede el límite.
     */
    @Throws(IOException::class)
    suspend fun fetchBytes(
        url: String,
        referer: String? = null,
        userAgent: String = DEFAULT_UA,
    ): ByteArray {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5")
            .get()

        if (!referer.isNullOrBlank()) {
            requestBuilder.header("Referer", referer)
        }

        return execute(requestBuilder.build()) { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} ${response.message} al solicitar $url")
            }
            val body = response.body ?: throw IOException("Respuesta sin cuerpo al solicitar $url")
            val declaredLength = body.contentLength()
            if (declaredLength > MAX_BYTES_RESPONSE) {
                throw IOException("Respuesta demasiado grande ($declaredLength bytes) para $url")
            }

            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_BYTES_RESPONSE) {
                        throw IOException("Respuesta demasiado grande para $url")
                    }
                    output.write(buffer, 0, read)
                }
            }
            output.toByteArray()
        }
    }

    /**
     * Prueba de una sola petición GET para diagnóstico de fuentes. Sigue
     * redirecciones y devuelve código HTTP, URL final y error legible sin
     * descargar el cuerpo completo.
     */
    suspend fun probe(
        url: String,
        referer: String? = null,
        userAgent: String = DEFAULT_UA,
    ): HttpProbeResult {
        val startedAt = System.currentTimeMillis()
        return try {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .get()
            if (!referer.isNullOrBlank()) {
                requestBuilder.header("Referer", referer)
            }
            execute(requestBuilder.build()) { response ->
                val bodyPreview = runCatching {
                    response.peekBody(PROBE_PREVIEW_BYTES).string()
                }.getOrDefault("").lowercase(Locale.ROOT)
                val server = response.header("Server").orEmpty().lowercase(Locale.ROOT)
                val blockedHint = response.code == 403 ||
                    response.code == 429 ||
                    response.code == 503 ||
                    response.header("cf-mitigated") != null ||
                    (response.code >= 400 && server.contains("cloudflare")) ||
                    BLOCK_BODY_HINTS.any { bodyPreview.contains(it) }
                HttpProbeResult(
                    httpCode = response.code,
                    finalUrl = response.request.url.toString(),
                    contentType = response.header("Content-Type"),
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    redirected = response.priorResponse != null,
                    blockedHint = blockedHint,
                    error = if (response.isSuccessful) null else response.message.ifBlank { null },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            HttpProbeResult(
                httpCode = null,
                finalUrl = null,
                contentType = null,
                elapsedMs = System.currentTimeMillis() - startedAt,
                redirected = false,
                blockedHint = false,
                error = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    /**
     * Ejecuta la llamada OkHttp en su dispatcher y la cancela si la coroutine
     * se cancela. La respuesta se cierra siempre tras transformar el body.
     */
    private suspend fun <T> execute(request: Request, transform: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isCancelled) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(transform) }
                    if (!continuation.isCancelled) {
                        result.fold(
                            onSuccess = { continuation.resume(it) },
                            onFailure = { continuation.resumeWithException(it) },
                        )
                    }
                }
            })
        }

    /** CookieJar simple en memoria, indexado por host. */
    private class MemoryCookieJar : CookieJar {

        private val cookiesByHost = mutableMapOf<String, MutableList<Cookie>>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val stored = cookiesByHost.getOrPut(url.host) { mutableListOf() }
            val now = System.currentTimeMillis()
            for (cookie in cookies) {
                if (cookie.expiresAt <= now) continue
                stored.removeAll { it.name == cookie.name && it.path == cookie.path }
                stored.add(cookie)
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val stored = cookiesByHost[url.host] ?: return emptyList()
            val now = System.currentTimeMillis()
            stored.removeAll { it.expiresAt <= now }
            return stored.filter { it.matches(url) }
        }
    }
}
