package com.zeki.yoru.ui

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.DataSaverMode
import com.zeki.yoru.core.HistoryStorage
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.SearchHistoryStorage
import com.zeki.yoru.core.ViewingOrigin
import com.zeki.yoru.databinding.ActivityUserBinding
import java.util.Locale

class UserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserBinding
    private lateinit var libraryStorage: LibraryStorage
    private lateinit var historyStorage: HistoryStorage
    private lateinit var searchHistoryStorage: SearchHistoryStorage
    private lateinit var favoritesAdapter: AccountListAdapter
    private lateinit var watchLaterAdapter: AccountListAdapter
    private lateinit var viewingAdapter: AccountListAdapter
    private lateinit var watchedAdapter: AccountListAdapter
    private lateinit var searchHistoryAdapter: AccountListAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUserBinding.inflate(layoutInflater)
        setContentView(binding.root)

        libraryStorage = LibraryStorage(this)
        historyStorage = HistoryStorage(this)
        searchHistoryStorage = SearchHistoryStorage(this)

        binding.backButton.setOnClickListener { finish() }

        val savedLabel = AppSettings.getUserLabel(this)
        binding.userLabelInput.setText(savedLabel)
        binding.userLabelInput.setSelection(savedLabel.length)
        updateDisplayName(savedLabel)
        binding.userLabelInput.doAfterTextChanged { text ->
            val label = text?.toString()?.trim().orEmpty()
            updateDisplayName(label)
            AppSettings.setUserLabel(this, label)
        }

        setupLists()
        setupDataSaverSelector()
        binding.clearViewingHistoryButton.setOnClickListener {
            confirmClear(
                R.string.clear_viewing_history_title,
                R.string.clear_viewing_history_message,
            ) {
                historyStorage.clearPlaybackHistory()
                refreshAccountLists()
            }
        }
        binding.clearSearchHistoryButton.setOnClickListener {
            confirmClear(
                R.string.clear_search_history_title,
                R.string.clear_search_history_message,
            ) {
                searchHistoryStorage.clear()
                refreshAccountLists()
            }
        }

        binding.aboutVersion.text = getString(R.string.about_version, appVersionName())
        refreshAccountLists()
        updateNetworkStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshAccountLists()
        updateNetworkStatus()
    }

    override fun onPause() {
        if (::binding.isInitialized) {
            AppSettings.setUserLabel(
                this,
                binding.userLabelInput.text?.toString()?.trim().orEmpty(),
            )
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::binding.isInitialized) {
            binding.dataSaverGroup.setOnCheckedChangeListener(null)
        }
        super.onDestroy()
    }

    private fun setupLists() {
        favoritesAdapter = AccountListAdapter(lifecycleScope)
        watchLaterAdapter = AccountListAdapter(lifecycleScope)
        viewingAdapter = AccountListAdapter(lifecycleScope)
        watchedAdapter = AccountListAdapter(lifecycleScope)
        searchHistoryAdapter = AccountListAdapter(lifecycleScope)

        for (recycler in listOf(
            binding.favoritesRecyclerView,
            binding.watchLaterRecyclerView,
            binding.viewingHistoryRecyclerView,
            binding.watchedRecyclerView,
            binding.searchHistoryRecyclerView,
        )) {
            recycler.layoutManager = LinearLayoutManager(this)
            recycler.isNestedScrollingEnabled = false
        }
        binding.favoritesRecyclerView.adapter = favoritesAdapter
        binding.watchLaterRecyclerView.adapter = watchLaterAdapter
        binding.viewingHistoryRecyclerView.adapter = viewingAdapter
        binding.watchedRecyclerView.adapter = watchedAdapter
        binding.searchHistoryRecyclerView.adapter = searchHistoryAdapter
    }

    private fun refreshAccountLists() {
        val favorites = libraryStorage.getFavorites()
        val watchLater = libraryStorage.getWatchLater()

        favoritesAdapter.submitList(
            favorites.map { entry ->
                AccountItem(
                    id = "fav:${entry.mediaUrl}",
                    title = entry.title,
                    subtitle = entry.sourceName,
                    meta = getString(R.string.library_badge_favorite),
                    coverUrl = entry.coverUrl,
                    referer = entry.baseUrl,
                    onClick = { openEntry(entry.mediaUrl, entry.title, entry.coverUrl, entry.toSource()) },
                )
            },
        )
        watchLaterAdapter.submitList(
            watchLater.map { entry ->
                AccountItem(
                    id = "later:${entry.mediaUrl}",
                    title = entry.title,
                    subtitle = entry.sourceName,
                    meta = getString(R.string.library_badge_watch_later),
                    coverUrl = entry.coverUrl,
                    referer = entry.baseUrl,
                    onClick = { openEntry(entry.mediaUrl, entry.title, entry.coverUrl, entry.toSource()) },
                )
            },
        )
        setEmptyState(binding.favoritesEmpty, favorites.isEmpty())
        setEmptyState(binding.watchLaterEmpty, watchLater.isEmpty())

        val viewing = historyStorage.getViewingHistory()
        viewingAdapter.submitList(
            viewing.map { entry ->
                val isWebView = entry.origin == ViewingOrigin.WEBVIEW
                val badge = getString(
                    if (isWebView) R.string.history_badge_webview else R.string.history_badge_progress,
                )
                val meta = when {
                    isWebView -> getString(R.string.history_web_view)
                    entry.durationMs > 0L -> getString(
                        R.string.history_progress_format,
                        entry.progressPercent,
                        "${formatMs(entry.positionMs)} / ${formatMs(entry.durationMs)}",
                    )
                    else -> getString(
                        R.string.history_progress_unknown_duration,
                        formatMs(entry.positionMs),
                    )
                }
                AccountItem(
                    id = "view:${entry.mediaUrl}:${entry.episodeUrl}",
                    title = entry.title,
                    subtitle = getString(R.string.history_episode_format, entry.episodeTitle),
                    meta = meta,
                    badge = badge,
                    badgeEmphasized = !isWebView,
                    coverUrl = entry.coverUrl,
                    referer = entry.baseUrl,
                    onClick = {
                        openEntry(entry.mediaUrl, entry.title, entry.coverUrl, entry.toSource())
                    },
                )
            },
        )
        setEmptyState(binding.viewingHistoryEmpty, viewing.isEmpty())

        val watched = historyStorage.getWatched()
        watchedAdapter.submitList(
            watched.map { entry ->
                AccountItem(
                    id = "watched:${entry.mediaUrl}:${entry.episodeUrl}",
                    title = entry.title,
                    subtitle = getString(R.string.history_episode_format, entry.episodeTitle),
                    meta = getString(R.string.history_watched_meta),
                    coverUrl = entry.coverUrl,
                    referer = entry.baseUrl,
                    onClick = {
                        openEntry(entry.mediaUrl, entry.title, entry.coverUrl, entry.toSource())
                    },
                )
            },
        )
        setEmptyState(binding.watchedEmpty, watched.isEmpty())

        val queries = searchHistoryStorage.getQueries()
        searchHistoryAdapter.submitList(
            queries.mapIndexed { index, query ->
                AccountItem(
                    id = "query:$index:$query",
                    title = query,
                    meta = getString(R.string.history_search_meta),
                    clickable = false,
                )
            },
        )
        setEmptyState(binding.searchHistoryEmpty, queries.isEmpty())
    }

    private fun openEntry(
        mediaUrl: String,
        title: String,
        coverUrl: String?,
        source: com.zeki.yoru.core.Source,
    ) {
        startActivity(
            MediaDetailActivity.newIntent(
                context = this,
                source = source,
                mediaUrl = mediaUrl,
                title = title,
                coverUrl = coverUrl,
            ),
        )
    }

    private fun setEmptyState(view: android.widget.TextView, empty: Boolean) {
        if (empty) view.fadeIn() else view.fadeOut()
    }

    private fun confirmClear(titleRes: Int, messageRes: Int, action: () -> Unit) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setMessage(messageRes)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clear_action) { _, _ -> action() }
            .create()
        dialog.show()
        dialog.animateIn()
    }

    private fun formatMs(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    private fun updateDisplayName(label: String) {
        binding.userDisplayName.text = label.ifBlank { getString(R.string.user_guest) }
    }

    private fun setupDataSaverSelector() {
        val checkedId = when (AppSettings.getDataSaverMode(this)) {
            DataSaverMode.OFF -> R.id.saverOff
            DataSaverMode.CELLULAR -> R.id.saverCellular
            DataSaverMode.ALWAYS -> R.id.saverAlways
        }
        binding.dataSaverGroup.check(checkedId)
        binding.dataSaverGroup.setOnCheckedChangeListener { _, id ->
            val selected = when (id) {
                R.id.saverCellular -> DataSaverMode.CELLULAR
                R.id.saverAlways -> DataSaverMode.ALWAYS
                else -> DataSaverMode.OFF
            }
            AppSettings.setDataSaverMode(this, selected)
            updateNetworkStatus()
        }
    }

    private fun updateNetworkStatus() {
        val status = AppSettings.getNetworkStatus(this)
        val netLabel = when {
            !status.connected -> getString(R.string.network_none)
            status.cellular -> getString(R.string.network_cellular)
            status.metered -> getString(R.string.network_other)
            else -> getString(R.string.network_wifi)
        } + if (status.metered && status.connected) {
            " · " + getString(R.string.network_metered)
        } else {
            ""
        }
        val active = AppSettings.isDataSaverActive(this)
        binding.networkStatus.text = getString(
            R.string.network_status_format,
            netLabel,
            getString(if (active) R.string.saver_state_active else R.string.saver_state_inactive),
        )
    }

    @Suppress("DEPRECATION")
    private fun appVersionName(): String {
        return try {
            val info = packageManager.getPackageInfo(packageName, 0)
            info.versionName?.takeIf { it.isNotBlank() } ?: "1.0.0"
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo obtener la versión: ${e.message}")
            "1.0.0"
        }
    }

    private companion object {
        const val TAG = "UserActivity"
    }
}
