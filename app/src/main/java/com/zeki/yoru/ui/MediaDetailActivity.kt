package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.Episode
import com.zeki.yoru.core.HistoryStorage
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.MediaInfo
import com.zeki.yoru.core.ServerResolver
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceExtractor
import com.zeki.yoru.core.SourceResolver
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.VideoServer
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityMediaDetailBinding
import com.zeki.yoru.databinding.ItemEpisodeBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class MediaDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaDetailBinding
    private lateinit var source: Source
    private lateinit var extractor: SourceExtractor
    private lateinit var episodeAdapter: EpisodeAdapter
    private lateinit var libraryStorage: LibraryStorage
    private lateinit var historyStorage: HistoryStorage
    private var initJob: Job? = null
    private var loadJob: Job? = null
    private var serversJob: Job? = null
    private var loadingDialog: AlertDialog? = null
    private var libraryReady: Boolean = false
    private var mediaUrl: String = ""
    private var currentTitle: String = ""
    private var currentCoverUrl: String? = null
    private var isFavorite: Boolean = false
    private var isWatchLater: Boolean = false
    private var isCompleted: Boolean = false
    private var appliedThemeSignature: String = ""
    private val themeListener = AppSettings.ThemeChangeListener {
        if (::binding.isInitialized) {
            binding.root.post { if (!isFinishing && !isDestroyed) recreate() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        YoruTheme.prepare(this)
        appliedThemeSignature = AppSettings.themeSignature(this)
        super.onCreate(savedInstanceState)
        val args = parseArgs(intent)
        if (args == null) {
            finish()
            return
        }
        source = args.source
        mediaUrl = args.mediaUrl

        binding = ActivityMediaDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        YoruTheme.applySystemBars(this, YoruTheme.palette(this).background)

        libraryStorage = LibraryStorage(this)
        historyStorage = HistoryStorage(this)
        extractor = SourceResolver.createExtractor(source)

        binding.backButton.setOnClickListener { finish() }
        binding.detailWebFallback.setOnClickListener { openWebPlayer(null) }
        val initialTitle = cleanSeoTitle(args.title).ifBlank { source.name }
        currentTitle = initialTitle
        currentCoverUrl = args.coverUrl
        binding.detailHeader.text = initialTitle
        binding.mediaTitle.text = initialTitle

        binding.favoriteButton.setOnClickListener { toggleFavorite() }
        binding.watchLaterButton.setOnClickListener { toggleWatchLater() }
        binding.completedButton.setOnClickListener { toggleCompleted() }
        updateLibraryButtons()

        episodeAdapter = EpisodeAdapter { episode -> onEpisodeClick(episode) }
        binding.episodesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.episodesRecyclerView.adapter = episodeAdapter

        initJob = lifecycleScope.launch {
            val stored = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val storedSource = SourceStorage(this@MediaDetailActivity)
                    .getSources()
                    .firstOrNull { it.id == args.source.id }
                currentCoroutineContext().ensureActive()
                val storedEntry = libraryStorage.getAll().firstOrNull { it.mediaUrl == mediaUrl }
                storedSource to storedEntry
            }
            if (isFinishing || isDestroyed) return@launch
            val storedSource = stored.first
            val storedEntry = stored.second
            if (storedSource != null) {
                source = storedSource
                extractor = SourceResolver.createExtractor(source)
            }
            if (currentCoverUrl.isNullOrBlank()) {
                currentCoverUrl = storedEntry?.coverUrl
            }
            isFavorite = storedEntry?.isFavorite == true
            isWatchLater = storedEntry?.watchLater == true
            isCompleted = storedEntry?.isCompleted == true
            libraryReady = true
            updateLibraryButtons()
            loadMediaInfo(args.mediaUrl)
        }
    }

    override fun onStart() {
        super.onStart()
        AppSettings.addThemeListener(themeListener)
        if (AppSettings.themeSignature(this) != appliedThemeSignature) {
            binding.root.post { if (!isFinishing && !isDestroyed) recreate() }
        }
    }

    override fun onStop() {
        AppSettings.removeThemeListener(themeListener)
        super.onStop()
    }

    override fun onDestroy() {
        initJob?.cancel()
        loadJob?.cancel()
        serversJob?.cancel()
        loadingDialog?.let { dialog -> runCatching { if (dialog.isShowing) dialog.dismiss() } }
        loadingDialog = null
        if (::binding.isInitialized) {
            CoverLoader.cancel(binding.mediaCover)
        }
        super.onDestroy()
    }

    private fun loadMediaInfo(url: String) {
        if (!::binding.isInitialized) return
        loadJob?.cancel()
        binding.detailProgress.visibility = View.VISIBLE
        binding.detailError.isVisible = false
        binding.detailScrollView.isVisible = false

        loadJob = lifecycleScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { extractor.getMediaInfo(url) }
                if (isFinishing || isDestroyed) return@launch
                bindMediaInfo(info)
                binding.detailScrollView.isVisible = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing || isDestroyed) return@launch
                binding.detailScrollView.isVisible = false
                binding.detailError.text = getString(R.string.error_media, errorMessage(e))
                binding.detailError.isVisible = true
                binding.detailWebFallback.isVisible = true
                AppSettings.setLastDiagnostic(
                    this@MediaDetailActivity,
                    getString(R.string.diag_media_load_failed),
                )
            } finally {
                if (isActive && !isFinishing && !isDestroyed) {
                    binding.detailProgress.visibility = View.INVISIBLE
                }
            }
        }
    }

    private fun bindMediaInfo(info: MediaInfo) {
        val title = cleanSeoTitle(info.title).ifBlank {
            cleanSeoTitle(binding.detailHeader.text?.toString().orEmpty()).ifBlank { source.name }
        }
        currentTitle = title
        currentCoverUrl = info.coverUrl?.takeIf { it.isNotBlank() } ?: currentCoverUrl
        binding.mediaTitle.text = title
        binding.detailHeader.text = title
        binding.mediaSynopsis.text = info.synopsis?.trim()?.takeIf { it.isNotEmpty() }
            ?: getString(R.string.no_synopsis)

        if (isFavorite || isWatchLater || isCompleted) {
            val favorite = isFavorite
            val watchLater = isWatchLater
            val completed = isCompleted
            val titleSnapshot = currentTitle
            val coverSnapshot = currentCoverUrl
            val sourceSnapshot = source
            lifecycleScope.launch(Dispatchers.IO) {
                if (favorite) {
                    libraryStorage.setFavorite(mediaUrl, titleSnapshot, coverSnapshot, sourceSnapshot, true)
                }
                if (watchLater) {
                    libraryStorage.setWatchLater(mediaUrl, titleSnapshot, coverSnapshot, sourceSnapshot, true)
                }
                if (completed) {
                    libraryStorage.setCompleted(mediaUrl, titleSnapshot, coverSnapshot, sourceSnapshot, true)
                }
            }
        }

        CoverLoader.load(
            context = this,
            imageView = binding.mediaCover,
            url = currentCoverUrl,
            referer = source.baseUrl,
            scope = lifecycleScope,
        )

        episodeAdapter.submitList(info.episodes)
        val noEpisodes = info.episodes.isEmpty()
        binding.episodesEmpty.isVisible = noEpisodes
        binding.detailWebFallback.isVisible = noEpisodes
    }

    private fun toggleFavorite() {
        if (!libraryReady) return
        isFavorite = !isFavorite
        updateLibraryButtons()
        val favorite = isFavorite
        val title = currentTitle
        val cover = currentCoverUrl
        val currentSource = source
        lifecycleScope.launch(Dispatchers.IO) {
            libraryStorage.setFavorite(mediaUrl, title, cover, currentSource, favorite)
        }
    }

    private fun toggleWatchLater() {
        if (!libraryReady) return
        isWatchLater = !isWatchLater
        updateLibraryButtons()
        val watchLater = isWatchLater
        val title = currentTitle
        val cover = currentCoverUrl
        val currentSource = source
        lifecycleScope.launch(Dispatchers.IO) {
            libraryStorage.setWatchLater(mediaUrl, title, cover, currentSource, watchLater)
        }
    }

    private fun toggleCompleted() {
        if (!libraryReady) return
        isCompleted = !isCompleted
        if (isCompleted) {
            // Completado es estado de serie: deja de estar pendiente y no
            // duplica progreso pendiente en Historial de visualización.
            isWatchLater = false
        }
        updateLibraryButtons()
        val completed = isCompleted
        val title = currentTitle
        val cover = currentCoverUrl
        val currentSource = source
        lifecycleScope.launch(Dispatchers.IO) {
            libraryStorage.setCompleted(mediaUrl, title, cover, currentSource, completed)
            if (completed) {
                historyStorage.removeViewingForMedia(mediaUrl)
            }
        }
    }

    private fun updateLibraryButtons() {
        binding.favoriteButton.isSelected = isFavorite
        binding.watchLaterButton.isSelected = isWatchLater
        binding.completedButton.isSelected = isCompleted
    }

    private fun onEpisodeClick(episode: Episode) {
        if (isFinishing || isDestroyed) return
        serversJob?.cancel()
        loadingDialog?.let { dialog -> dismissLoading(dialog) }
        loadingDialog = null

        val loading = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.searching_servers)
            .setView(createLoadingView())
            .setCancelable(false)
            .create()
        loadingDialog = loading
        loading.show()

        serversJob = lifecycleScope.launch {
            try {
                val rawServers = extractor.getVideoServers(episode.url)
                if (isFinishing || isDestroyed) return@launch
                val servers = sanitizeServers(rawServers)
                dismissLoading(loading)
                showServersDialog(episode, servers)
            } catch (e: CancellationException) {
                dismissLoading(loading)
                throw e
            } catch (e: Exception) {
                dismissLoading(loading)
                if (isFinishing || isDestroyed) return@launch
                AppSettings.setLastDiagnostic(
                    this@MediaDetailActivity,
                    getString(R.string.diag_servers_failed),
                )
                val dialog = MaterialAlertDialogBuilder(this@MediaDetailActivity)
                    .setTitle(R.string.error_servers_title)
                    .setMessage(getString(R.string.error_servers, errorMessage(e)))
                    .setPositiveButton(R.string.close, null)
                    .create()
                dialog.show()
                dialog.animateIn()
            }
        }
    }

    private fun dismissLoading(dialog: AlertDialog) {
        runCatching { if (dialog.isShowing) dialog.dismiss() }
        if (loadingDialog === dialog) loadingDialog = null
    }

    private fun sanitizeServers(rawServers: List<VideoServer>): List<VideoServer> {
        rawServers.forEachIndexed { index, server ->
            val host = hostOf(server.embedUrl) ?: "(desconocido)"
            Log.d(
                TAG,
                "Servidor[$index] url=${ServerResolver.safeUrlForLog(server.embedUrl)} " +
                    "host=$host headers=${ServerResolver.redactHeaders(server.headers)}",
            )
        }

        val cleaned = LinkedHashMap<String, VideoServer>()
        for (server in rawServers) {
            val url = server.embedUrl.trim()
            if (url.isEmpty()) {
                Log.w(TAG, "Servidor descartado por URL vacía: name=${server.name}")
                continue
            }
            if (cleaned.containsKey(url)) {
                Log.d(TAG, "Servidor duplicado descartado: url=${ServerResolver.safeUrlForLog(url)}")
                continue
            }
            val host = hostOf(url) ?: "Servidor"
            val resolvedName = server.name.trim().ifBlank { ServerResolver.resolveName(url) }
            val name = if (resolvedName == host && ServerResolver.resolveName(url) == ServerResolver.GENERIC_NAME) {
                ServerResolver.GENERIC_NAME
            } else {
                resolvedName
            }
            val sanitized = server.copy(name = name, embedUrl = url)
            cleaned[url] = sanitized
            Log.d(
                TAG,
                "Servidor limpio: name=$name url=${ServerResolver.safeUrlForLog(url)} " +
                    "host=$host headers=${ServerResolver.redactHeaders(sanitized.headers)}",
            )
        }

        val removed = rawServers.size - cleaned.size
        if (removed > 0) {
            Log.d(TAG, "Servidores vacíos/duplicados descartados: $removed")
        }
        return cleaned.values.toList()
    }

    private fun createLoadingView(): FrameLayout {
        val density = resources.displayMetrics.density
        val progress = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(YoruTheme.palette(this@MediaDetailActivity).accent)
        }
        return FrameLayout(this).apply {
            setPadding(
                (48 * density).toInt(),
                (32 * density).toInt(),
                (48 * density).toInt(),
                (32 * density).toInt(),
            )
            addView(progress)
        }
    }

    private fun showServersDialog(episode: Episode, servers: List<VideoServer>) {
        if (isFinishing || isDestroyed) return
        if (servers.isEmpty()) {
            AppSettings.setLastDiagnostic(this, getString(R.string.diag_no_servers))
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.no_servers_title)
                .setMessage(R.string.no_servers_message)
                .setPositiveButton(R.string.open_web_player) { _, _ -> openWebPlayer(episode) }
                .setNegativeButton(R.string.close, null)
                .create()
            dialog.show()
            dialog.animateIn()
            return
        }

        val names = servers.map { it.name }.toTypedArray()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.episode_servers, episode.title))
            .setItems(names) { _, which -> onServerSelected(episode, servers[which]) }
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.show()
        dialog.animateIn()
    }

    private fun onServerSelected(episode: Episode, server: VideoServer) {
        if (isFinishing || isDestroyed) return
        lifecycleScope.launch {
            val video = try {
                extractor.resolveVideo(server)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (isFinishing || isDestroyed) return@launch

            if (video == null) {
                val host = hostOf(server.embedUrl) ?: "(desconocido)"
                AppSettings.setLastDiagnostic(
                    this@MediaDetailActivity,
                    getString(R.string.diag_server_needs_extraction),
                )
                Log.w(
                    TAG,
                    "resolveVideo null para url=${ServerResolver.safeUrlForLog(server.embedUrl)} " +
                        "host=$host headers=${ServerResolver.redactHeaders(server.headers)}",
                )
                val dialog = MaterialAlertDialogBuilder(this@MediaDetailActivity)
                    .setTitle(R.string.needs_extraction_title)
                    .setMessage(R.string.needs_extraction_message)
                    .setPositiveButton(R.string.open_web_player) { _, _ ->
                        requestWebPlayer(
                            url = server.embedUrl,
                            headers = server.headers,
                            title = server.name,
                            episodeUrl = episode.url,
                            episodeTitle = cleanSeoTitle(episode.title).ifBlank { episode.title },
                        )
                    }
                    .setNegativeButton(R.string.close, null)
                    .create()
                dialog.show()
                dialog.animateIn()
            } else {
                val host = hostOf(server.embedUrl) ?: "(desconocido)"
                Log.d(
                    TAG,
                    "resolveVideo OK url=${ServerResolver.safeUrlForLog(server.embedUrl)} " +
                        "host=$host isHls=${video.isHls} " +
                        "headers=${ServerResolver.redactHeaders(video.headers)}",
                )
                val title = cleanSeoTitle(episode.title).ifBlank {
                    binding.mediaTitle.text?.toString().orEmpty()
                }
                val resumePositionMs = withContext(Dispatchers.IO) {
                    historyStorage.getResumePositionMs(mediaUrl, episode.url)
                }
                if (isFinishing || isDestroyed) return@launch
                startActivity(
                    PlayerActivity.newIntent(
                        context = this@MediaDetailActivity,
                        title = title,
                        videoSource = video,
                        mediaUrl = mediaUrl,
                        mediaTitle = currentTitle,
                        episodeUrl = episode.url,
                        episodeTitle = title,
                        coverUrl = currentCoverUrl,
                        sourceId = source.id,
                        sourceName = source.name,
                        baseUrl = source.baseUrl,
                        searchPathTemplate = source.searchPathTemplate,
                        startPositionMs = resumePositionMs,
                    ),
                )
            }
        }
    }

    private fun openWebPlayer(episode: Episode?) {
        if (isFinishing || isDestroyed) return
        val targetUrl = if (episode != null) {
            SourceResolver.resolveEpisodeUrl(source, episode.url)
        } else {
            SourceResolver.resolveDetailUrl(source, mediaUrl)
        }
        val episodeTitle = episode?.let { cleanSeoTitle(it.title).ifBlank { it.title } }
            ?: currentTitle
        requestWebPlayer(
            url = targetUrl,
            headers = mapOf("Referer" to source.baseUrl),
            title = episodeTitle,
            episodeUrl = targetUrl,
            episodeTitle = episodeTitle,
        )
    }

    /**
     * El respaldo WebView nunca se abre solo: si el extractor devolvió
     * emptyList() o el modo estricto/ahorro está activo, exige confirmación.
     */
    private fun requestWebPlayer(
        url: String,
        headers: Map<String, String>,
        title: String,
        episodeUrl: String,
        episodeTitle: String,
    ) {
        if (isFinishing || isDestroyed) return
        val strict = AppSettings.isWebViewStrict(this)
        val saver = AppSettings.isDataSaverActive(this)
        if (!strict && !saver) {
            launchWebPlayer(url, headers, title, episodeUrl, episodeTitle)
            return
        }
        val reason = when {
            strict && saver -> getString(R.string.web_confirm_reason_both)
            strict -> getString(R.string.web_confirm_reason_strict)
            else -> getString(R.string.web_confirm_reason_saver)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.web_confirm_title)
            .setMessage(reason)
            .setPositiveButton(R.string.open_web_player) { _, _ ->
                launchWebPlayer(url, headers, title, episodeUrl, episodeTitle)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.animateIn()
    }

    private fun launchWebPlayer(
        url: String,
        headers: Map<String, String>,
        title: String,
        episodeUrl: String,
        episodeTitle: String,
    ) {
        if (isFinishing || isDestroyed) return
        startActivity(
            WebViewActivity.newIntent(
                context = this,
                url = url,
                headers = headers,
                title = title,
                mediaUrl = mediaUrl,
                mediaTitle = currentTitle,
                coverUrl = currentCoverUrl,
                episodeUrl = episodeUrl,
                episodeTitle = episodeTitle,
                sourceId = source.id,
                sourceName = source.name,
                baseUrl = source.baseUrl,
                searchPathTemplate = source.searchPathTemplate,
            ),
        )
    }

    private fun cleanSeoTitle(rawTitle: String): String {
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return ""
        val cleaned = SEO_SUFFIX_REGEX.find(trimmed)?.let {
            trimmed.substring(0, it.range.first).trim()
        }.orEmpty()
        return cleaned.ifBlank { trimmed }
    }

    private fun hostOf(url: String): String? = url.trim().toHttpUrlOrNull()?.host

    private fun errorMessage(error: Exception): String {
        val raw = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.unknown_error)
        return if (raw.length > MAX_ERROR_LENGTH) {
            raw.take(MAX_ERROR_LENGTH - 1).trimEnd() + "…"
        } else {
            raw
        }
    }

    private fun parseArgs(intent: Intent?): DetailArgs? {
        val extras = intent ?: return null
        val id = extras.getStringExtra(EXTRA_ID)?.takeIf { it.isNotBlank() } ?: return null
        val name = extras.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: return null
        val baseUrl = extras.getStringExtra(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() } ?: return null
        val template = extras.getStringExtra(EXTRA_SEARCH_TEMPLATE)?.takeIf { it.isNotBlank() }
            ?: return null
        val mediaUrl = extras.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() } ?: return null
        val title = extras.getStringExtra(EXTRA_TITLE).orEmpty()
        val coverUrl = extras.getStringExtra(EXTRA_COVER_URL)?.takeIf { it.isNotBlank() }

        return DetailArgs(
            source = Source(
                id = id,
                name = name,
                baseUrl = baseUrl,
                searchPathTemplate = template,
            ),
            mediaUrl = mediaUrl,
            title = title,
            coverUrl = coverUrl,
        )
    }

    private data class DetailArgs(
        val source: Source,
        val mediaUrl: String,
        val title: String,
        val coverUrl: String?,
    )

    companion object {
        private const val TAG = "MediaDetailActivity"
        private const val MAX_ERROR_LENGTH = 220
        private const val EXTRA_ID = "id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_BASE_URL = "baseUrl"
        private const val EXTRA_SEARCH_TEMPLATE = "searchPathTemplate"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_COVER_URL = "coverUrl"

        private val SEO_SUFFIX_REGEX = Regex(
            """(?i)\s*[-–—|]\s*(?:anime\w*|ver\b|online\b|descargar\b|jkanime\b).*$""",
        )

        fun newIntent(
            context: Context,
            source: Source,
            mediaUrl: String,
            title: String,
            coverUrl: String? = null,
        ): Intent = Intent(context, MediaDetailActivity::class.java).apply {
            putExtra(EXTRA_ID, source.id)
            putExtra(EXTRA_NAME, source.name)
            putExtra(EXTRA_BASE_URL, source.baseUrl)
            putExtra(EXTRA_SEARCH_TEMPLATE, source.searchPathTemplate)
            putExtra(EXTRA_URL, mediaUrl)
            putExtra(EXTRA_TITLE, title)
            if (!coverUrl.isNullOrBlank()) putExtra(EXTRA_COVER_URL, coverUrl)
        }
    }
}

private class EpisodeAdapter(
    private val onClick: (Episode) -> Unit,
) : ListAdapter<Episode, EpisodeAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemEpisodeBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), onClick)
    }

    class ViewHolder(
        private val binding: ItemEpisodeBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(episode: Episode, onClick: (Episode) -> Unit) {
            binding.episodeTitle.text = episode.title
            binding.root.setOnClickListener { onClick(episode) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Episode>() {
        override fun areItemsTheSame(oldItem: Episode, newItem: Episode): Boolean =
            oldItem.url == newItem.url

        override fun areContentsTheSame(oldItem: Episode, newItem: Episode): Boolean =
            oldItem == newItem
    }
}
