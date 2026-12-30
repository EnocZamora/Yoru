package com.zeki.yoru.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Cargador de portadas ligero: descarga con [HttpClient], decodifica en
 * RGB_565 con inSampleSize según el tamaño real destino, cachea en memoria
 * (LruCache) y en disco (cacheDir con límite y limpieza segura).
 * Cancela cargas al reciclar/desatender la vista y reduce la resolución
 * objetivo cuando el ahorro de datos está activo.
 */
object CoverLoader {

    private const val TAG = "CoverLoader"
    private const val DISK_DIR = "covers"
    private const val DISK_MAX_BYTES_NORMAL = 24L * 1024 * 1024
    private const val DISK_MAX_BYTES_SAVER = 12L * 1024 * 1024
    private const val DISK_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    private const val CLEANUP_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val FALLBACK_TARGET_PX = 360
    private const val MAX_TARGET_PX_NORMAL = 640
    private const val MAX_TARGET_PX_SAVER = 320
    private const val SAVER_SCALE = 0.65f
    private const val COVER_FADE_MS = 160L
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    private val normalSemaphore = Semaphore(6)
    private val saverSemaphore = Semaphore(3)
    private val decodeConfigs = listOf(Bitmap.Config.RGB_565, Bitmap.Config.ARGB_8888)

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L)
            .toInt()
            .coerceIn(4 * 1024, 12 * 1024)
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    @Volatile
    private var lastCleanupMs = 0L

    private class CoverRequest(
        val url: String,
        val referer: String?,
        val scope: CoroutineScope,
        val appContext: Context,
        val targetWidth: Int,
        val targetHeight: Int,
        val cacheKey: String,
        val imageView: ImageView,
    ) {
        var job: Job? = null
        var finished: Boolean = false
        var attachListener: View.OnAttachStateChangeListener? = null
    }

    /**
     * Carga [url] en [imageView]. Cancela cualquier carga anterior asociada a la
     * vista, usa `ImageView.tag` para descartar resultados obsoletos y cancela
     * la petición si la vista se desprende del viewport (RecyclerView).
     */
    fun load(
        context: Context,
        imageView: ImageView,
        url: String?,
        referer: String? = null,
        scope: CoroutineScope,
    ) {
        val previous = imageView.tag as? CoverRequest
        previous?.let { cancelRequest(imageView, it) }

        val normalizedUrl = normalizeUrl(url.orEmpty())
        if (normalizedUrl.isEmpty()) {
            imageView.tag = null
            showPlaceholder(imageView)
            return
        }

        val appContext = context.applicationContext
        val saverActive = AppSettings.isDataSaverActive(appContext)
        val targetWidth = resolveTargetSize(
            imageView,
            imageView.layoutParams?.width,
            isHeight = false,
            saverActive = saverActive,
        )
        val targetHeight = resolveTargetSize(
            imageView,
            imageView.layoutParams?.height,
            isHeight = true,
            saverActive = saverActive,
        )
        val cacheKey = memoryKey(normalizedUrl, targetWidth, targetHeight, saverActive)

        val cached = memoryCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            imageView.tag = null
            displayBitmap(imageView, cached, animate = false)
            return
        }

        showPlaceholder(imageView)
        val request = CoverRequest(
            url = normalizedUrl,
            referer = referer,
            scope = scope,
            appContext = appContext,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            cacheKey = cacheKey,
            imageView = imageView,
        )
        imageView.tag = request

        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(v: View) {
                request.job?.cancel()
                request.job = null
            }

            override fun onViewAttachedToWindow(v: View) {
                if (v != null && v.tag === request && !request.finished && request.job == null) {
                    startRequest(request)
                }
            }
        }
        request.attachListener = listener
        imageView.addOnAttachStateChangeListener(listener)
        startRequest(request)
    }

    /** Cancela la carga pendiente de [imageView] y restaura el placeholder. */
    fun cancel(imageView: ImageView) {
        val request = imageView.tag as? CoverRequest
        if (request != null) cancelRequest(imageView, request) else {
            imageView.tag = null
            showPlaceholder(imageView)
        }
    }

    private fun startRequest(request: CoverRequest) {
        if (request.job?.isActive == true) return
        request.job = request.scope.launch {
            val bitmap = try {
                withContext(Dispatchers.IO) {
                    loadBitmap(
                        context = request.appContext,
                        url = request.url,
                        referer = request.referer,
                        targetWidth = request.targetWidth,
                        targetHeight = request.targetHeight,
                        cacheKey = request.cacheKey,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo cargar la portada (${e.message})")
                null
            }

            if (request.imageView.tag !== request) return@launch
            request.finished = true
            request.attachListener?.let { listener ->
                request.imageView.removeOnAttachStateChangeListener(listener)
            }
            request.attachListener = null
            request.job = null
            if (bitmap != null && !bitmap.isRecycled) {
                displayBitmap(request.imageView, bitmap, animate = true)
            } else {
                showPlaceholder(request.imageView)
            }
        }
    }

    private fun cancelRequest(imageView: ImageView, request: CoverRequest) {
        request.job?.cancel()
        request.job = null
        request.attachListener?.let { imageView.removeOnAttachStateChangeListener(it) }
        request.attachListener = null
        if (imageView.tag === request) imageView.tag = null
        showPlaceholder(imageView)
    }

    private fun resolveTargetSize(
        imageView: ImageView,
        layoutSize: Int?,
        isHeight: Boolean,
        saverActive: Boolean,
    ): Int {
        val raw = when {
            layoutSize != null && layoutSize > 0 -> layoutSize
            isHeight && imageView.measuredHeight > 0 -> imageView.measuredHeight
            !isHeight && imageView.measuredWidth > 0 -> imageView.measuredWidth
            isHeight && imageView.height > 0 -> imageView.height
            !isHeight && imageView.width > 0 -> imageView.width
            else -> FALLBACK_TARGET_PX
        }
        val cap = if (saverActive) MAX_TARGET_PX_SAVER else MAX_TARGET_PX_NORMAL
        val scaled = if (saverActive) (raw * SAVER_SCALE).toInt() else raw
        return scaled.coerceIn(64, cap)
    }

    private suspend fun loadBitmap(
        context: Context,
        url: String,
        referer: String?,
        targetWidth: Int,
        targetHeight: Int,
        cacheKey: String,
    ): Bitmap? {
        memoryCache.get(cacheKey)?.let { bitmap ->
            if (!bitmap.isRecycled) return bitmap
        }

        val saverActive = AppSettings.isDataSaverActive(context)
        val cacheDir = ensureCacheDir(context)
        maybeCleanupDiskCache(cacheDir, saverActive)
        val diskFile = File(cacheDir, urlToFileName(url))

        val diskBytes = readDiskSafely(diskFile)
        var bitmap = diskBytes?.let { decodeSampled(it, targetWidth, targetHeight) }
        if (bitmap == null && diskBytes != null) {
            Log.w(TAG, "Portada en caché ilegible, se descarta")
            runCatching { diskFile.delete() }
        }

        if (bitmap == null) {
            val downloaded = downloadAndDecode(
                url,
                referer,
                targetWidth,
                targetHeight,
                saverActive,
            )
            if (downloaded != null) {
                writeDiskSafely(diskFile, downloaded.first)
                bitmap = downloaded.second
            }
        }

        if (bitmap != null) {
            memoryCache.put(cacheKey, bitmap)
        }
        return bitmap
    }

    private suspend fun downloadAndDecode(
        url: String,
        referer: String?,
        reqWidth: Int,
        reqHeight: Int,
        saverActive: Boolean,
    ): Pair<ByteArray, Bitmap>? {
        val semaphore = if (saverActive) saverSemaphore else normalSemaphore
        val cleanReferer = referer?.trim().orEmpty()
        val attempts = if (cleanReferer.isNotEmpty()) {
            listOf(cleanReferer, null)
        } else {
            listOf(null)
        }

        for (attemptReferer in attempts) {
            val bytes = semaphore.withPermit {
                try {
                    HttpClient.fetchBytes(url, referer = attemptReferer)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Descarga de portada fallida: ${e.message}")
                    null
                }
            }
            if (bytes == null || bytes.isEmpty()) continue

            val bitmap = decodeSampled(bytes, reqWidth, reqHeight)
            if (bitmap != null) return bytes to bitmap
            Log.w(TAG, "Respuesta de portada no decodificable (${bytes.size} bytes)")
        }
        return null
    }

    private fun decodeSampled(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo leer cabecera de portada: ${e.message}")
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = calculateInSampleSize(
            bounds.outWidth,
            bounds.outHeight,
            reqWidth,
            reqHeight,
        )
        for (config in decodeConfigs) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = config
                inDither = false
            }
            val decoded = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: OutOfMemoryError) {
                Log.w(TAG, "Sin memoria al decodificar portada")
                null
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo decodificar portada: ${e.message}")
                null
            }
            if (decoded != null) return decoded
        }
        return null
    }

    private fun normalizeUrl(raw: String): String {
        var value = raw.trim()
        if (value.isEmpty()) return ""
        value = value
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace(" ", "%20")
        if (value.startsWith("//")) {
            value = "https:$value"
        }
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            return ""
        }
        return value
    }

    private fun calculateInSampleSize(
        width: Int,
        height: Int,
        reqWidth: Int,
        reqHeight: Int,
    ): Int {
        var sample = 1
        if (reqWidth > 0 && reqHeight > 0) {
            var halfWidth = width / 2
            var halfHeight = height / 2
            while (halfWidth / sample >= reqWidth && halfHeight / sample >= reqHeight) {
                sample *= 2
            }
        } else if (reqWidth > 0) {
            while (width / (sample * 2) >= reqWidth) sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    data class CacheStats(
        val memoryBytes: Int,
        val diskBytes: Long,
        val diskFiles: Int,
    )

    suspend fun cacheStats(context: Context): CacheStats = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        computeStats(context)
    }

    suspend fun clearCache(context: Context): CacheStats = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        memoryCache.evictAll()
        val dir = File(context.applicationContext.cacheDir, DISK_DIR)
        val files = runCatching { dir.listFiles() }.getOrNull()
        if (files != null) {
            for (file in files) {
                currentCoroutineContext().ensureActive()
                if (file.isFile) runCatching { file.delete() }
            }
        }
        lastCleanupMs = 0L
        currentCoroutineContext().ensureActive()
        computeStats(context)
    }

    private fun computeStats(context: Context): CacheStats {
        val dir = File(context.applicationContext.cacheDir, DISK_DIR)
        val files = runCatching { dir.listFiles()?.filter { it.isFile } }
            .getOrNull()
            .orEmpty()
        val diskBytes = files.sumOf { file ->
            runCatching { file.length() }.getOrDefault(0L)
        }
        return CacheStats(
            memoryBytes = memoryCache.size() * 1024,
            diskBytes = diskBytes,
            diskFiles = files.size,
        )
    }

    private fun displayBitmap(imageView: ImageView, bitmap: Bitmap, animate: Boolean) {
        imageView.animate().cancel()
        imageView.animate().setListener(null)
        imageView.setImageBitmap(bitmap)
        if (animate) {
            imageView.alpha = 0f
            imageView.animate()
                .alpha(1f)
                .setDuration(COVER_FADE_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            imageView.alpha = 1f
        }
    }

    private fun showPlaceholder(imageView: ImageView) {
        imageView.animate().cancel()
        imageView.animate().setListener(null)
        imageView.setImageDrawable(null)
        imageView.alpha = 1f
    }

    private fun ensureCacheDir(context: Context): File {
        val dir = File(context.cacheDir, DISK_DIR)
        runCatching { if (!dir.exists()) dir.mkdirs() }
        return dir
    }

    private fun urlToFileName(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private fun memoryKey(url: String, width: Int, height: Int, saver: Boolean): String =
        "$url#$width" + "x$height" + if (saver) "#s" else ""

    private fun readDiskSafely(file: File): ByteArray? {
        return try {
            if (!file.isFile) return null
            val length = file.length()
            if (length <= 0L) return null
            if (length > MAX_IMAGE_BYTES) {
                file.delete()
                return null
            }
            file.readBytes()
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo leer caché de portada: ${e.message}")
            null
        }
    }

    private fun writeDiskSafely(target: File, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return
        runCatching {
            val parent = target.parentFile ?: return
            if (!parent.exists() && !parent.mkdirs()) return
            val temp = File.createTempFile("cover_", ".tmp", parent)
            try {
                temp.writeBytes(bytes)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                }
            } finally {
                if (temp.exists()) temp.delete()
            }
        }.onFailure {
            Log.w(TAG, "No se pudo escribir caché de portada: ${it.message}")
        }
    }

    private suspend fun maybeCleanupDiskCache(cacheDir: File, saverActive: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastCleanupMs < CLEANUP_INTERVAL_MS) return
        synchronized(this) {
            if (now - lastCleanupMs < CLEANUP_INTERVAL_MS) return
            lastCleanupMs = now
        }
        val maxBytes = if (saverActive) DISK_MAX_BYTES_SAVER else DISK_MAX_BYTES_NORMAL
        try {
            if (!cacheDir.isDirectory) return
            val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
            var total = 0L
            val survivors = ArrayList<File>(files.size)
            for (file in files) {
                currentCoroutineContext().ensureActive()
                if (now - file.lastModified() > DISK_MAX_AGE_MS) {
                    file.delete()
                    continue
                }
                total += file.length()
                survivors.add(file)
            }
            if (total > maxBytes) {
                survivors.sortBy { it.lastModified() }
                for (file in survivors) {
                    currentCoroutineContext().ensureActive()
                    if (total <= maxBytes) break
                    val size = file.length()
                    if (file.delete()) total -= size
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Limpieza de caché de portadas fallida: ${e.message}")
        }
    }
}
