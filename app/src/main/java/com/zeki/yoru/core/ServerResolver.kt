package com.zeki.yoru.core

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Resolvedor de nombres de servidor basado en el host/URL real del reproductor
 * o embed detectado. Nunca inventa una lista fija: si no reconoce el host usa
 * explícitamente "Servidor web / Genérico".
 */
object ServerResolver {

    const val GENERIC_NAME = "Servidor web / Genérico"

    private data class Rule(
        val label: String,
        val hostContains: List<String> = emptyList(),
        val urlContains: List<String> = emptyList(),
    )

    private val RULES = listOf(
        Rule("JKPlayer", hostContains = listOf("jkplayer"), urlContains = listOf("/jkplayer/", "jkplayer")),
        Rule(
            "Filemoon",
            hostContains = listOf("filemoon", "fmoon"),
            urlContains = listOf("filemoon"),
        ),
        Rule("Streamtape", hostContains = listOf("streamtape", "streamta"), urlContains = listOf("streamtape")),
        Rule("MP4Upload", hostContains = listOf("mp4upload"), urlContains = listOf("mp4upload")),
        Rule("MixDrop", hostContains = listOf("mixdrop"), urlContains = listOf("mixdrop")),
        Rule("Fembed", hostContains = listOf("fembed"), urlContains = listOf("fembed")),
        Rule("Doodstream", hostContains = listOf("dood", "ds2play"), urlContains = listOf("doodstream", "dood.")),
        Rule("Vidhide", hostContains = listOf("vidhide"), urlContains = listOf("vidhide")),
        Rule("Voe", hostContains = listOf("voe.sx", "voe."), urlContains = listOf("voe.sx")),
        Rule("Netu", hostContains = listOf("netu", "waaw", "hqq"), urlContains = listOf("netu.")),
        Rule("YourUpload", hostContains = listOf("yourupload"), urlContains = listOf("yourupload")),
        Rule("Vidmoly", hostContains = listOf("vidmoly"), urlContains = listOf("vidmoly")),
        Rule("LuluStream", hostContains = listOf("luluvdo", "lulustream"), urlContains = listOf("luluvdo", "lulustream")),
        Rule("StreamWish", hostContains = listOf("streamwish", "awish"), urlContains = listOf("streamwish")),
        Rule("Vimeo", hostContains = listOf("vimeo"), urlContains = listOf("vimeo.com")),
        Rule("YouTube", hostContains = listOf("youtube", "youtu.be"), urlContains = listOf("youtube.com", "youtu.be")),
        Rule("Dailymotion", hostContains = listOf("dailymotion", "dai.ly"), urlContains = listOf("dailymotion")),
    )

    fun resolveName(rawUrl: String): String {
        val url = rawUrl.trim()
        if (url.isEmpty()) return GENERIC_NAME
        val parsed = url.toHttpUrlOrNull()
        val host = parsed?.host?.lowercase(Locale.ROOT)
            ?.removePrefix("www.")
            .orEmpty()
        val lowerUrl = url.lowercase(Locale.ROOT)

        for (rule in RULES) {
            if (rule.hostContains.any { pattern ->
                    host == pattern || host.contains(pattern)
                }
            ) {
                return rule.label
            }
            if (rule.urlContains.any { pattern -> lowerUrl.contains(pattern) }) {
                return rule.label
            }
        }

        if (isDirectMediaUrl(url)) {
            return if (lowerUrl.substringBefore('?').contains(".m3u8")) {
                "HLS directo"
            } else {
                "Video directo"
            }
        }
        return GENERIC_NAME
    }

    fun isDirectMediaUrl(url: String): Boolean {
        val path = url.trim().lowercase(Locale.ROOT)
            .substringBefore('?')
            .substringBefore('#')
        return path.endsWith(".m3u8") || path.endsWith(".mp4")
    }

    fun isHlsUrl(url: String): Boolean =
        url.trim().lowercase(Locale.ROOT).substringBefore('?').contains(".m3u8")
}
