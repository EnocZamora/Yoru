package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import com.zeki.yoru.core.VideoSource
import com.zeki.yoru.databinding.ActivityPlayerBinding

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private lateinit var historyStorage: HistoryStorage

    private var videoUrl: String = ""
    private var isHls: Boolean = false
    private var referer: String? = null
    private var userAgent: String? = null

    private var playbackPosition: Long = 0L
    private var playWhenReady: Boolean = true
    private var currentMediaItemIndex: Int = 0

    private var historyMetadata: HistoryMetadata? = null
    private var lastSavedPosition: Long = -1L
    private var lastSavedDuration: Long = -1L
    private var completionRecorded: Boolean = false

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
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        historyStorage = HistoryStorage(this)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setUpImmersiveMode()

        videoUrl = intent.getStringExtra(EXTRA_VIDEO_URL)?.trim().orEmpty()
        isHls = intent.getBooleanExtra(EXTRA_IS_HLS, false)
        referer = intent.getStringExtra(EXTRA_REFERER)
        userAgent = intent.getStringExtra(EXTRA_USER_AGENT)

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
            currentMediaItemIndex = savedInstanceState.getInt(STATE_MEDIA_ITEM_INDEX, 0)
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
    }

    override fun onStart() {
        super.onStart()
        if (videoUrl.isNotEmpty() && player == null) {
            initializePlayer()
        }
    }

    override fun onPause() {
        // Sin timers: el progreso se guarda únicamente al salir del video.
        persistProgress()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savePlayerState()
        outState.putLong(STATE_POSITION, playbackPosition)
        outState.putBoolean(STATE_PLAY_WHEN_READY, playWhenReady)
        outState.putInt(STATE_MEDIA_ITEM_INDEX, currentMediaItemIndex)
    }

    private fun setUpImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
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
        exoPlayer.seekTo(currentMediaItemIndex, playbackPosition.coerceAtLeast(0L))
        exoPlayer.playWhenReady = playWhenReady
        exoPlayer.prepare()
        player = exoPlayer
    }

    private fun buildMediaSource(url: String): MediaSource {
        val effectiveUserAgent = userAgent?.takeIf { it.isNotBlank() } ?: HttpClient.DEFAULT_UA
        val requestHeaders = mutableMapOf<String, String>()
        referer?.takeIf { it.isNotBlank() }?.let { requestHeaders["Referer"] = it }
        requestHeaders["User-Agent"] = effectiveUserAgent

        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(effectiveUserAgent)
            .setDefaultRequestProperties(requestHeaders)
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
            currentMediaItemIndex = exoPlayer.currentMediaItemIndex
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
        private const val STATE_MEDIA_ITEM_INDEX = "state_media_item_index"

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

            val referer = videoSource.headers.entries
                .firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                ?.value
            if (!referer.isNullOrBlank()) {
                putExtra(EXTRA_REFERER, referer)
            }

            val userAgent = videoSource.headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
            if (!userAgent.isNullOrBlank()) {
                putExtra(EXTRA_USER_AGENT, userAgent)
            }
        }
    }
}
