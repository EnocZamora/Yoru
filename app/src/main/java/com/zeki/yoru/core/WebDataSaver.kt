package com.zeki.yoru.core

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Ahorro de datos para el respaldo WebView: bloquea trackers/anuncios
 * conocidos y, cuando el ahorro está activo, recursos secundarios de terceros
 * (imágenes/fuentes). Nunca intercepta documentos principales, iframes del
 * reproductor ni medios (video/audio/HLS) para no romper la reproducción.
 */
object WebDataSaver {

    private val BLOCKED_HOSTS = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "adservice.google.com",
        "connect.facebook.net",
        "scorecardresearch.com",
        "quantserve.com",
        "quantcount.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "popads.net",
        "propellerads.com",
        "adsterra.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.com",
        "hilltopads.net",
        "clickadu.com",
        "mgid.com",
        "revcontent.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "moatads.com",
        "adsafeprotected.com",
        "amazon-adsystem.com",
        "adnxs.com",
        "adsrvr.org",
        "casalemedia.com",
        "contextweb.com",
        "smartadserver.com",
        "teads.tv",
        "tremorhub.com",
        "spotxchange.com",
        "2mdn.net",
        "adform.net",
        "adroll.com",
        "bidswitch.net",
        "demdex.net",
        "everesttech.net",
        "omtrdc.net",
        "hotjar.com",
        "clarity.ms",
        "mixpanel.com",
        "amplitude.com",
        "yieldmo.com",
        "zedo.com",
        "crwdcntrl.net",
        "sharethrough.com",
        "springserve.com",
        "app-measurement.com",
        "firebase-settings.crashlytics.com",
        "graph.facebook.com",
        "analytics.tiktok.com",
        "static.doubleclick.net",
        "pagead2.googlesyndication.com",
    )

    private val BLOCKED_PATH_REGEX = Regex(
        """(?i)(^|/)(ads?|adserver|adservice|banners?|popunder|tracking|tracker|analytics|pixel|beacon)(/|\.|$|\?)""",
    )

    private val SECONDARY_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp",
        "woff", "woff2", "ttf", "otf", "eot",
    )

    private val MEDIA_EXTENSIONS = setOf(
        "m3u8", "mp4", "m4v", "webm", "mkv", "mov", "ts", "m4s",
        "mp3", "aac", "ogg", "oga", "opus", "flac", "wav", "vtt", "srt",
    )

    fun hostKey(host: String?): String? =
        host?.trim()
            ?.lowercase(Locale.US)
            ?.removePrefix("www.")
            ?.takeIf { it.isNotEmpty() }

    fun isBlockedHost(host: String): Boolean =
        BLOCKED_HOSTS.any { blocked -> host == blocked || host.endsWith(".$blocked") }

    fun shouldBlock(
        request: WebResourceRequest,
        dataSaverActive: Boolean,
        pageHost: String?,
        documentHosts: Set<String>,
    ): Boolean {
        if (request.isForMainFrame) return false

        val url = request.url ?: return false
        val scheme = url.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = hostKey(url.host) ?: return false
        val dest = headerValue(request, "Sec-Fetch-Dest")
        val path = url.path?.lowercase(Locale.US).orEmpty()
        val extension = path.substringAfterLast('.', "")

        // Medios y manifiestos nunca se bloquean para no romper la reproducción.
        if (dest == "video" || dest == "audio" || dest == "track" || dest == "empty") {
            if (extension in MEDIA_EXTENSIONS) return false
        }
        if (extension in MEDIA_EXTENSIONS) return false

        val trackerOrAd = isBlockedHost(host) || BLOCKED_PATH_REGEX.containsMatchIn(path)
        if (trackerOrAd) return true

        if (!dataSaverActive) return false

        val isDocument = dest == "document" || dest == "iframe"
        if (isDocument) return false

        val isThirdParty = host != pageHost && host !in documentHosts
        if (!isThirdParty) return false

        if (dest == "font" || dest == "image") return true
        if (dest.isNullOrEmpty() && extension in SECONDARY_EXTENSIONS) return true
        return false
    }

    fun emptyResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        204,
        "Blocked by data saver",
        mutableMapOf<String, String>(),
        ByteArrayInputStream(ByteArray(0)),
    )

    fun headerValue(request: WebResourceRequest, name: String): String? =
        request.requestHeaders.orEmpty().entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.trim()
            ?.lowercase(Locale.US)
}
