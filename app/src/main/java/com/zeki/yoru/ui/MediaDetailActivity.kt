package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.Episode
import com.zeki.yoru.core.MediaInfo
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.VideoServer
import com.zeki.yoru.databinding.ActivityMediaDetailBinding
import com.zeki.yoru.databinding.ItemEpisodeBinding
import com.zeki.yoru.extractors.JkAnimeExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MediaDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaDetailBinding
    private lateinit var source: Source
    private lateinit var extractor: JkAnimeExtractor
    private lateinit var episodeAdapter: EpisodeAdapter
    private var serversJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val args = parseArgs(intent)
        if (args == null) {
            finish()
            return
        }
        source = args.source

        binding = ActivityMediaDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        extractor = JkAnimeExtractor(source)

        binding.backButton.setOnClickListener { finish() }
        binding.detailHeader.text = args.title.ifBlank { source.name }
        binding.mediaTitle.text = args.title

        episodeAdapter = EpisodeAdapter { episode -> onEpisodeClick(episode) }
        binding.episodesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.episodesRecyclerView.adapter = episodeAdapter

        loadMediaInfo(args.mediaUrl)
    }

    private fun loadMediaInfo(url: String) {
        binding.detailProgress.isVisible = true
        binding.detailError.isVisible = false
        binding.detailScrollView.isVisible = false

        lifecycleScope.launch {
            try {
                val info = extractor.getMediaInfo(url)
                bindMediaInfo(info)
                binding.detailScrollView.isVisible = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.detailError.text = getString(R.string.error_media, errorMessage(e))
                binding.detailError.isVisible = true
            } finally {
                binding.detailProgress.isVisible = false
            }
        }
    }

    private fun bindMediaInfo(info: MediaInfo) {
        val title = info.title.ifBlank {
            binding.detailHeader.text?.toString().orEmpty()
        }
        binding.mediaTitle.text = title
        binding.detailHeader.text = title
        binding.mediaSynopsis.text = info.synopsis?.takeIf { it.isNotBlank() }
            ?: getString(R.string.no_synopsis)

        episodeAdapter.submitList(info.episodes)
        binding.episodesEmpty.isVisible = info.episodes.isEmpty()
    }

    private fun onEpisodeClick(episode: Episode) {
        serversJob?.cancel()

        val loading = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.searching_servers)
            .setView(createLoadingView())
            .setCancelable(false)
            .create()
        loading.show()

        serversJob = lifecycleScope.launch {
            try {
                val servers = extractor.getVideoServers(episode.url)
                loading.dismiss()
                showServersDialog(episode, servers)
            } catch (e: CancellationException) {
                loading.dismiss()
                throw e
            } catch (e: Exception) {
                loading.dismiss()
                MaterialAlertDialogBuilder(this@MediaDetailActivity)
                    .setTitle(R.string.error_servers_title)
                    .setMessage(getString(R.string.error_servers, errorMessage(e)))
                    .setPositiveButton(R.string.close, null)
                    .show()
            }
        }
    }

    private fun createLoadingView(): FrameLayout {
        val density = resources.displayMetrics.density
        val progress = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this@MediaDetailActivity, R.color.yoru_text_primary),
            )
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
        if (servers.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.no_servers_title)
                .setMessage(R.string.no_servers_message)
                .setPositiveButton(R.string.close, null)
                .show()
            return
        }

        val names = servers.map { it.name }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.episode_servers, episode.title))
            .setItems(names) { _, which -> onServerSelected(servers[which]) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun onServerSelected(server: VideoServer) {
        lifecycleScope.launch {
            val video = try {
                extractor.resolveVideo(server)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            if (video == null) {
                MaterialAlertDialogBuilder(this@MediaDetailActivity)
                    .setTitle(R.string.needs_extraction_title)
                    .setMessage(R.string.needs_extraction_message)
                    .setPositiveButton(R.string.close, null)
                    .show()
            } else {
                val type = if (video.isHls) {
                    getString(R.string.direct_video_hls)
                } else {
                    getString(R.string.direct_video_file)
                }
                MaterialAlertDialogBuilder(this@MediaDetailActivity)
                    .setTitle(R.string.direct_video_title)
                    .setMessage("$type\n\n${video.url}")
                    .setPositiveButton(R.string.close, null)
                    .show()
            }
        }
    }

    private fun errorMessage(error: Exception): String =
        error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.unknown_error)

    private fun parseArgs(intent: Intent?): DetailArgs? {
        val extras = intent ?: return null
        val id = extras.getStringExtra(EXTRA_ID)?.takeIf { it.isNotBlank() } ?: return null
        val name = extras.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: return null
        val baseUrl = extras.getStringExtra(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() } ?: return null
        val template = extras.getStringExtra(EXTRA_SEARCH_TEMPLATE)?.takeIf { it.isNotBlank() }
            ?: return null
        val mediaUrl = extras.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() } ?: return null
        val title = extras.getStringExtra(EXTRA_TITLE).orEmpty()

        return DetailArgs(
            source = Source(
                id = id,
                name = name,
                baseUrl = baseUrl,
                searchPathTemplate = template,
            ),
            mediaUrl = mediaUrl,
            title = title,
        )
    }

    private data class DetailArgs(
        val source: Source,
        val mediaUrl: String,
        val title: String,
    )

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_BASE_URL = "baseUrl"
        private const val EXTRA_SEARCH_TEMPLATE = "searchPathTemplate"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"

        fun newIntent(
            context: Context,
            source: Source,
            mediaUrl: String,
            title: String,
        ): Intent = Intent(context, MediaDetailActivity::class.java).apply {
            putExtra(EXTRA_ID, source.id)
            putExtra(EXTRA_NAME, source.name)
            putExtra(EXTRA_BASE_URL, source.baseUrl)
            putExtra(EXTRA_SEARCH_TEMPLATE, source.searchPathTemplate)
            putExtra(EXTRA_URL, mediaUrl)
            putExtra(EXTRA_TITLE, title)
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
