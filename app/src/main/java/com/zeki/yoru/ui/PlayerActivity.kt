package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.HistoryMetadata
import com.zeki.yoru.core.HistoryStorage
import com.zeki.yoru.core.HttpClient
import com.zeki.yoru.core.ImmersiveMode
import com.zeki.yoru.core.ServerResolver
import com.zeki.yoru.core.ThemeId
import com.zeki.yoru.core.VideoSource
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityPlayerBinding

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private lateinit var historyStorage: HistoryStorage

    private var videoUrl: String = ""
    private var isHls: Boolean = false
    private var requestHeaders: Map<String, String> = emptyMap()

    private var playbackPosition: Long = 0L
    private var playWhenReady: Boolean = true

    private var historyMetadata: HistoryMetadata? = null
    private var lastSavedPosition: Long = -1L
    private var lastSavedDuration: Long = -1L
    private var completionRecorded: Boolean = false
    private var appliedPaletteId: ThemeId? = null

    private val themeListener = AppSettings.ThemeChangeListener { applyThemeColors() }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (isFinishing || isDestroyed || !::binding.isInitialized) return
            binding.playerError.text = getString(R.string.player_error, error.errorCodeName)
            binding.playerError.isVisible = true
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (isFinishing || isDestroyed || !::binding.isInitialized) return
            if (playbackState == Player.STATE_READY) {
                binding.playerError.isVisible = false
            }
            if (playbackState == Player.STATE_ENDED) {
                recordCompletion()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        YoruTheme.prepare(this)
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        historyStorage = HistoryStorage(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setUpImmersiveMode()

        videoUrl = intent.getStringExtra(EXTRA_VIDEO_URL)?.trim().orEmpty()
        isHls = intent.getBooleanExtra(EXTRA_IS_HLS, false)
        requestHeaders = loadHeaders(intent)

        val mediaUrl = intent.getStringExtra(EXTRA_MEDIA_URL).orEmpty()
        val mediaTitle = intent.getStringExtra(EXTRA_MEDIA_TITLE).orEmpty()
        val episodeUrl = intent.getStringExtra(EXTRA_EPISODE_URL).orEmpty()
        val episodeTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE).orEmpty()
        if (mediaUrl.isNotBlank() && episodeUrl.isNotBlank()) {
            historyMetadata = HistoryMetadata(
                mediaUrl = mediaUrl,
                mediaTitle = mediaTitle.trim(),
                coverUrl = intent.getStringExtra(EXTRA_COVER_URL)?.takeIf { it.isNotBlank() },
                sourceId = intent.getStringExtra(EXTRA_SOURCE_ID).orEmpty(),
                sourceName = intent.getStringExtra(EXTRA_SOURCE_NAME).orEmpty(),
                baseUrl = intent.getStringExtra(EXTRA_BASE_URL).orEmpty(),
                searchPathTemplate = intent.getStringExtra(EXTRA_SEARCH_TEMPLATE).orEmpty(),
                episodeUrl = episodeUrl,
                episodeTitle = episodeTitle.trim(),
            )
        }

        val startPositionMs = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L)
        if (savedInstanceState != null) {
            playbackPosition = savedInstanceState.getLong(STATE_POSITION, 0L)
            playWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
        } else {
            playbackPosition = startPositionMs.coerceAtLeast(0L)
        }

        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().trim()
        binding.playerTitle.text = title
        binding.playerTitle.isVisible = title.isNotEmpty()

        if (videoUrl.isEmpty()) {
            binding.playerError.text = getString(R.string.player_error, "URL vacía")
            binding.playerError.isVisible = true
        }
        applyThemeColors()
    }

    override fun onStart() {
        super.onStart()
        AppSettings.addThemeListener(themeListener)
        applyThemeColors()
        ImmersiveMode.enter(this)
        if (videoUrl.isNotEmpty() && player == null) {
            initializePlayer()
        }
    }

    override fun onResume() {
        super.onResume()
        ImmersiveMode.enter(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ImmersiveMode.enter(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ImmersiveMode.enter(this)
    }

    override fun onPause() {
        // Sin timers: el progreso se guarda únicamente al salir del video.
        persistProgress()
        super.onPause()
    }

    override fun onStop() {
        AppSettings.removeThemeListener(themeListener)
        ImmersiveMode.exit(this)
        super.onStop()
        releasePlayer()
    }

    override fun onDestroy() {
        ImmersiveMode.exit(this)
        releasePlayer()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savePlayerState()
        outState.putLong(STATE_POSITION, playbackPosition)
        outState.putBoolean(STATE_PLAY_WHEN_READY, playWhenReady)
    }

    private fun setUpImmersiveMode() {
        ImmersiveMode.enter(this)
        val extraTopPadding = (8 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.playerTitle) { view, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            view.updatePadding(top = extraTopPadding + top)
            insets
        }
    }

    private fun initializePlayer() {
        val trackSelector = DefaultTrackSelector(this)
        if (AppSettings.isDataSaverActive(this)) {
            trackSelector.setParameters(
                trackSelector.buildUponParameters()
                    .setMaxVideoSize(SAVER_MAX_WIDTH, SAVER_MAX_HEIGHT)
                    .setMaxVideoBitrate(SAVER_MAX_VIDEO_BITRATE)
                    .build(),
            )
            Log.d(
                TAG,
                "Ahorro de datos activo: límite ${SAVER_MAX_WIDTH}x$SAVER_MAX_HEIGHT " +
                    "y ${SAVER_MAX_VIDEO_BITRATE} bps",
            )
        }

        val exoPlayer = ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .build()
        binding.playerView.player = exoPlayer
        exoPlayer.addListener(playerListener)

        val mediaSource = buildMediaSource(videoUrl)
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.seekTo(playbackPosition.coerceAtLeast(0L))
        exoPlayer.playWhenReady = playWhenReady
        exoPlayer.prepare()
        player = exoPlayer
    }

    private fun applyThemeColors() {
        if (!::binding.isInitialized) return
        val palette = YoruTheme.palette(this)
        if (appliedPaletteId == palette.themeId) return
        appliedPaletteId = palette.themeId
        binding.root.setBackgroundColor(palette.background)
        binding.playerView.setShutterBackgroundColor(palette.background)
        binding.playerTitle.setBackgroundColor(palette.playerScrim)
        binding.playerTitle.setTextColor(
            ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(palette.disabledText, palette.onAccent, palette.textPrimary),
            ),
        )
        binding.playerError.setTextColor(
            ColorStateList(
                arrayOf(
                    intArrayOf(-android.R.attr.state_enabled),
                    intArrayOf(),
                ),
                intArrayOf(palette.disabledText, palette.error),
            ),
        )
        YoruTheme.applySystemBars(this, palette.background)
    }

    private fun buildMediaSource(url: String): MediaSource {
        val headers = LinkedHashMap<String, String>()
        requestHeaders.forEach { (key, value) -> headers[key] = value }
        val userAgentKey = headers.keys.firstOrNull { it.equals("User-Agent", ignoreCase = true) }
        val effectiveUserAgent = userAgentKey?.let { headers[it] }
            ?.takeIf { it.isNotBlank() }
            ?: HttpClient.DEFAULT_UA
        if (userAgentKey != null) headers.remove(userAgentKey)
        headers["User-Agent"] = effectiveUserAgent

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(effectiveUserAgent)
            .setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(TIMEOUT_MS)
            .setReadTimeoutMs(TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)

        val mediaItem = MediaItem.fromUri(url)
        return if (isHls) {
            HlsMediaSource.Factory(httpDataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(httpDataSourceFactory)
                .createMediaSource(mediaItem)
        }
    }

    private fun savePlayerState() {
        player?.let { exoPlayer ->
            playbackPosition = exoPlayer.currentPosition
            playWhenReady = exoPlayer.playWhenReady
        }
    }

    private fun persistProgress() {
        val metadata = historyMetadata ?: return
        if (completionRecorded) return
        val exoPlayer = player
        val position = exoPlayer?.currentPosition ?: playbackPosition
        val duration = exoPlayer?.duration?.takeIf { it > 0L } ?: 0L
        if (position == lastSavedPosition && duration == lastSavedDuration) return
        lastSavedPosition = position
        lastSavedDuration = duration
        historyStorage.recordPlayback(metadata, position, duration)
    }

    private fun recordCompletion() {
        val metadata = historyMetadata ?: return
        if (completionRecorded) return
        completionRecorded = true
        val exoPlayer = player
        val position = exoPlayer?.currentPosition ?: playbackPosition
        val duration = exoPlayer?.duration?.takeIf { it > 0L } ?: 0L
        historyStorage.markCompleted(metadata)
        lastSavedPosition = position
        lastSavedDuration = duration
    }

    private fun releasePlayer() {
        if (player == null) return
        savePlayerState()
        persistProgress()
        player?.let { exoPlayer ->
            exoPlayer.removeListener(playerListener)
            exoPlayer.release()
        }
        player = null
        if (::binding.isInitialized) {
            binding.playerView.player = null
        }
    }

    companion object {
        private const val TAG = "PlayerActivity"
        private const val SAVER_MAX_WIDTH = 854
        private const val SAVER_MAX_HEIGHT = 480
        private const val SAVER_MAX_VIDEO_BITRATE = 1_200_000

        private const val EXTRA_TITLE = "title"
        private const val EXTRA_VIDEO_URL = "videoUrl"
        private const val EXTRA_IS_HLS = "isHls"
        private const val EXTRA_REFERER = "referer"
        private const val EXTRA_USER_AGENT = "userAgent"
        private const val EXTRA_MEDIA_URL = "mediaUrl"
        private const val EXTRA_MEDIA_TITLE = "mediaTitle"
        private const val EXTRA_EPISODE_URL = "episodeUrl"
        private const val EXTRA_EPISODE_TITLE = "episodeTitle"
        private const val EXTRA_COVER_URL = "coverUrl"
        private const val EXTRA_SOURCE_ID = "sourceId"
        private const val EXTRA_SOURCE_NAME = "sourceName"
        private const val EXTRA_BASE_URL = "baseUrl"
        private const val EXTRA_SEARCH_TEMPLATE = "searchPathTemplate"
        private const val EXTRA_START_POSITION_MS = "startPositionMs"

        private const val STATE_POSITION = "state_position"
        private const val STATE_PLAY_WHEN_READY = "state_play_when_ready"
        private const val EXTRA_HEADERS = "headers"

        private const val TIMEOUT_MS = 12_000

        fun newIntent(
            context: Context,
            title: String,
            videoSource: VideoSource,
            mediaUrl: String = "",
            mediaTitle: String = title,
            episodeUrl: String = "",
            episodeTitle: String = title,
            coverUrl: String? = null,
            sourceId: String = "",
            sourceName: String = "",
            baseUrl: String = "",
            searchPathTemplate: String = "",
            startPositionMs: Long = 0L,
        ): Intent = Intent(context, PlayerActivity::class.java).apply {
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_VIDEO_URL, videoSource.url)
            putExtra(EXTRA_IS_HLS, videoSource.isHls)
            putExtra(EXTRA_MEDIA_URL, mediaUrl)
            putExtra(EXTRA_MEDIA_TITLE, mediaTitle)
            putExtra(EXTRA_EPISODE_URL, episodeUrl)
            putExtra(EXTRA_EPISODE_TITLE, episodeTitle)
            if (!coverUrl.isNullOrBlank()) putExtra(EXTRA_COVER_URL, coverUrl)
            putExtra(EXTRA_SOURCE_ID, sourceId)
            putExtra(EXTRA_SOURCE_NAME, sourceName)
            putExtra(EXTRA_BASE_URL, baseUrl)
            putExtra(EXTRA_SEARCH_TEMPLATE, searchPathTemplate)
            putExtra(EXTRA_START_POSITION_MS, startPositionMs)

            putStringArrayListExtra(
                EXTRA_HEADERS,
                ServerResolver.encodeHeaders(videoSource.headers),
            )
            val referer = videoSource.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                ?.value
            if (!referer.isNullOrBlank()) putExtra(EXTRA_REFERER, referer)
            val userAgent = videoSource.headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
            if (!userAgent.isNullOrBlank()) putExtra(EXTRA_USER_AGENT, userAgent)
        }

        private fun loadHeaders(intent: Intent): Map<String, String> {
            val encoded = ServerResolver.decodeHeaders(
                intent.getStringArrayListExtra(EXTRA_HEADERS),
            )
            if (encoded.isNotEmpty()) return encoded
            val legacy = LinkedHashMap<String, String>()
            intent.getStringExtra(EXTRA_REFERER)?.takeIf { it.isNotBlank() }
                ?.let { legacy["Referer"] = it }
            intent.getStringExtra(EXTRA_USER_AGENT)?.takeIf { it.isNotBlank() }
                ?.let { legacy["User-Agent"] = it }
            return legacy
        }
    }
}
