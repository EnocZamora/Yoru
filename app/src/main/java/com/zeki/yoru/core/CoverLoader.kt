package com.zeki.yoru.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Cargador de portadas ligero: descarga con [HttpClient], decodifica con
 * inSampleSize según el tamaño destino, cachea en memoria (LruCache) y en
 * disco (cacheDir, con limpieza segura). Si algo falla deja el placeholder.
 */
object CoverLoader {

    private const val TAG = "CoverLoader"
    private const val DISK_DIR = "covers"
    private const val DISK_MAX_BYTES = 24L * 1024 * 1024
    private const val DISK_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000
    private const val CLEANUP_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val FALLBACK_TARGET_PX = 360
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

    private class CoverRequest(val url: String) {
        var job: Job? = null
    }

    /**
     * Carga [url] en [imageView]. Cancela cualquier carga anterior asociada a la
     * vista y usa `ImageView.tag` para descartar resultados obsoletos al reciclar.
     */
    fun load(
        context: Context,
        imageView: ImageView,
        url: String?,
        referer: String? = null,
        scope: CoroutineScope,
    ) {
        val previous = imageView.tag as? CoverRequest
        previous?.job?.cancel()

        val normalizedUrl = normalizeUrl(url.orEmpty())
        val targetWidth = resolveTargetSize(imageView, imageView.layoutParams?.width)
        val targetHeight = resolveTargetSize(imageView, imageView.layoutParams?.height)

        if (normalizedUrl.isEmpty()) {
            imageView.tag = null
            showPlaceholder(imageView)
            return
        }

        val request = CoverRequest(normalizedUrl)
        imageView.tag = request
        val cacheKey = memoryKey(normalizedUrl, targetWidth, targetHeight)

        val cached = memoryCache.get(cacheKey)
        if (cached != null && !cached.isRecycled) {
            displayBitmap(imageView, cached, animate = false)
            return
        }

        showPlaceholder(imageView)
        val appContext = context.applicationContext

        request.job = scope.launch {
            val bitmap = try {
                withContext(Dispatchers.IO) {
                    loadBitmap(appContext, normalizedUrl, referer, targetWidth, targetHeight, cacheKey)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo cargar la portada (${e.message})")
                null
            }

            if (imageView.tag !== request) return@launch
            if (bitmap != null && !bitmap.isRecycled) {
                displayBitmap(imageView, bitmap, animate = true)
            } else {
                showPlaceholder(imageView)
            }
        }
    }

    /** Cancela la carga pendiente de [imageView] y restaura el placeholder. */
    fun cancel(imageView: ImageView) {
        (imageView.tag as? CoverRequest)?.job?.cancel()
        imageView.tag = null
        showPlaceholder(imageView)
    }

    private fun resolveTargetSize(imageView: ImageView, layoutSize: Int?): Int {
        if (layoutSize != null && layoutSize > 0) return layoutSize
        if (imageView.width > 0) return imageView.width
        return FALLBACK_TARGET_PX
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

        val cacheDir = ensureCacheDir(context)
        maybeCleanupDiskCache(cacheDir)
        val diskFile = File(cacheDir, urlToFileName(url))

        val diskBytes = readDiskSafely(diskFile)
        var bitmap = diskBytes?.let { decodeSampled(it, targetWidth, targetHeight) }
        if (bitmap == null && diskBytes != null) {
            Log.w(TAG, "Portada en caché ilegible, se descarta")
            runCatching { diskFile.delete() }
        }

        if (bitmap == null) {
            val saverActive = AppSettings.isDataSaverActive(context)
            val downloaded = downloadAndDecode(url, referer, targetWidth, targetHeight, saverActive)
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
            }
            val decoded = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (e: OutOfMemoryError) {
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
        }
        return sample.coerceAtLeast(1)
    }

    private fun displayBitmap(imageView: ImageView, bitmap: Bitmap, animate: Boolean) {
        imageView.animate().cancel()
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
        imageView.alpha = 1f
        imageView.setImageDrawable(null)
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

    private fun memoryKey(url: String, width: Int, height: Int): String =
        "$url#$width" + "x$height"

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

    private fun maybeCleanupDiskCache(cacheDir: File) {
        val now = System.currentTimeMillis()
        if (now - lastCleanupMs < CLEANUP_INTERVAL_MS) return
        synchronized(this) {
            if (now - lastCleanupMs < CLEANUP_INTERVAL_MS) return
            lastCleanupMs = now
            runCatching {
                if (!cacheDir.isDirectory) return
                val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
                var total = 0L
                val survivors = ArrayList<File>(files.size)
                for (file in files) {
                    if (now - file.lastModified() > DISK_MAX_AGE_MS) {
                        file.delete()
                        continue
                    }
                    total += file.length()
                    survivors.add(file)
                }
                if (total > DISK_MAX_BYTES) {
                    survivors.sortBy { it.lastModified() }
                    for (file in survivors) {
                        if (total <= DISK_MAX_BYTES) break
                        val size = file.length()
                        if (file.delete()) total -= size
                    }
                }
            }.onFailure {
                Log.w(TAG, "Limpieza de caché de portadas fallida: ${it.message}")
            }
        }
    }
}
