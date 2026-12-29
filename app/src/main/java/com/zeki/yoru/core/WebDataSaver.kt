package com.zeki.yoru.core

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Ahorro de datos para el respaldo WebView: bloquea anuncios, trackers y
 * recursos secundarios (imágenes/fuentes de terceros) sin tocar documentos
 * principales, iframes del reproductor ni medios (video/audio/HLS).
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
    )

    private val BLOCKED_PATH_REGEX = Regex(
        """(?i)(^|/)(ads?|adserver|adservice|banners?|popunder|tracking|tracker|analytics|pixel|beacon)(/|\.|$|\?)""",
    )

    private val SECONDARY_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "ico", "bmp",
        "woff", "woff2", "ttf", "otf", "eot",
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
        if (!dataSaverActive) return false
        if (request.isForMainFrame) return false

        val url = request.url ?: return false
        val scheme = url.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = hostKey(url.host) ?: return false
        val dest = headerValue(request, "Sec-Fetch-Dest")
        val isDocument = dest == "document" || dest == "iframe"

        if (isBlockedHost(host)) return true
        if (isDocument) return false

        val path = url.path?.lowercase(Locale.US).orEmpty()
        if (BLOCKED_PATH_REGEX.containsMatchIn(path)) return true

        val isThirdParty = host != pageHost && host !in documentHosts
        if (!isThirdParty) return false

        if (dest == "font" || dest == "image") return true
        if (dest.isNullOrEmpty()) {
            val extension = path.substringAfterLast('.', "")
            if (extension in SECONDARY_EXTENSIONS) return true
        }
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
