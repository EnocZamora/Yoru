package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.HistoryStorage
import com.zeki.yoru.core.LibraryEntry
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.SearchHistoryStorage
import com.zeki.yoru.core.ViewingOrigin
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityAccountSectionBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class AccountSection(
    val key: String,
    val titleRes: Int,
    val emptyRes: Int,
) {
    FAVORITES("favorites", R.string.filter_favorites, R.string.library_empty_favorites),
    WATCH_LATER("watch_later", R.string.filter_watch_later, R.string.library_empty_watch_later),
    COMPLETED("completed", R.string.module_completed_title, R.string.section_completed_empty),
    VIEWING_HISTORY("viewing_history", R.string.history_viewing_title, R.string.history_viewing_empty),
    WATCHED("watched", R.string.history_watched_title, R.string.history_watched_empty),
    SEARCH_HISTORY("search_history", R.string.history_search_title, R.string.history_search_empty);

    companion object {
        fun fromKey(key: String?): AccountSection =
            entries.firstOrNull { it.key == key } ?: FAVORITES
    }
}

/**
 * Módulo de Cuenta cargado bajo demanda: instancia un solo adaptador y solo
 * pide portadas para las filas visibles de este apartado.
 */
class AccountSectionActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAccountSectionBinding
    private val libraryStorage by lazy { LibraryStorage(this) }
    private val historyStorage by lazy { HistoryStorage(this) }
    private val searchHistoryStorage by lazy { SearchHistoryStorage(this) }
    private lateinit var adapter: AccountListAdapter
    private var section: AccountSection = AccountSection.FAVORITES
    private var refreshJob: Job? = null
    private var reloadCoversOnResume = false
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
        section = AccountSection.fromKey(intent.getStringExtra(EXTRA_SECTION))
        binding = ActivityAccountSectionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        YoruTheme.applySystemBars(this, YoruTheme.palette(this).background)

        adapter = AccountListAdapter(lifecycleScope)

        binding.sectionTitle.text = getString(section.titleRes)
        binding.sectionEmpty.text = getString(section.emptyRes)
        binding.sectionRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.sectionRecyclerView.adapter = adapter
        binding.backButton.setOnClickListener { finish() }

        when (section) {
            AccountSection.VIEWING_HISTORY -> {
                binding.sectionClearButton.setText(R.string.clear_viewing_history)
                binding.sectionClearButton.visibility = View.VISIBLE
                binding.sectionClearButton.setOnClickListener {
                    confirmClear(
                        R.string.clear_viewing_history_title,
                        R.string.clear_viewing_history_message,
                    ) {
                        clearInBackground { historyStorage.clearPlaybackHistory() }
                    }
                }
            }
            AccountSection.SEARCH_HISTORY -> {
                binding.sectionClearButton.setText(R.string.clear_search_history)
                binding.sectionClearButton.visibility = View.VISIBLE
                binding.sectionClearButton.setOnClickListener {
                    confirmClear(
                        R.string.clear_search_history_title,
                        R.string.clear_search_history_message,
                    ) {
                        clearInBackground { searchHistoryStorage.clear() }
                    }
                }
            }
            else -> binding.sectionClearButton.visibility = View.GONE
        }
    }

    override fun onStart() {
        super.onStart()
        AppSettings.addThemeListener(themeListener)
        if (AppSettings.themeSignature(this) != appliedThemeSignature) {
            binding.root.post { if (!isFinishing && !isDestroyed) recreate() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSection()
        if (reloadCoversOnResume && adapter.itemCount > 0) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
        reloadCoversOnResume = false
    }

    override fun onStop() {
        AppSettings.removeThemeListener(themeListener)
        refreshJob?.cancel()
        refreshJob = null
        if (::adapter.isInitialized) adapter.cancelAllCovers()
        reloadCoversOnResume = true
        super.onStop()
    }

    override fun onDestroy() {
        refreshJob?.cancel()
        if (::adapter.isInitialized) adapter.release()
        super.onDestroy()
    }

    private fun refreshSection() {
        if (!::binding.isInitialized) return
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                loadSectionItems()
            }
            if (isFinishing || isDestroyed || !::binding.isInitialized) return@launch
            adapter.submitList(items)
            val empty = items.isEmpty()
            binding.sectionEmpty.alpha = 1f
            binding.sectionEmpty.isVisible = empty
            binding.sectionRecyclerView.isVisible = !empty
        }
    }

    private fun loadSectionItems(): List<AccountItem> = when (section) {
        AccountSection.FAVORITES -> libraryItems(
            libraryStorage.getFavorites(),
            metaRes = R.string.library_badge_favorite,
        )
        AccountSection.WATCH_LATER -> libraryItems(
            libraryStorage.getWatchLater(),
            metaRes = R.string.library_badge_watch_later,
        )
        AccountSection.COMPLETED -> libraryItems(
            libraryStorage.getCompleted(),
            metaRes = R.string.library_completed_meta,
            emphasizedBadge = true,
        )
        AccountSection.VIEWING_HISTORY -> viewingHistoryItems()
        AccountSection.WATCHED -> watchedItems()
        AccountSection.SEARCH_HISTORY -> searchHistoryItems()
    }

    private fun clearInBackground(action: () -> Unit) {
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    action()
                }
            } catch (e: CancellationException) {
                throw e
            }
            refreshJob = null
            if (isFinishing || isDestroyed || !::binding.isInitialized) return@launch
            refreshSection()
        }
    }

    private fun libraryItems(
        entries: List<LibraryEntry>,
        metaRes: Int,
        emphasizedBadge: Boolean = false,
    ): List<AccountItem> = entries.map { entry ->
        val badge = getString(R.string.library_badge_completed)
        AccountItem(
            id = "${section.key}:${entry.mediaUrl}",
            title = entry.title,
            subtitle = entry.sourceName,
            meta = getString(metaRes),
            badge = if (entry.isCompleted) badge else null,
            badgeEmphasized = emphasizedBadge,
            coverUrl = entry.coverUrl,
            referer = entry.baseUrl,
            onClick = {
                openEntry(entry.mediaUrl, entry.title, entry.coverUrl, entry.toSource())
            },
        )
    }

    private fun viewingHistoryItems(): List<AccountItem> =
        historyStorage.getViewingHistory().map { entry ->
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
        }

    private fun watchedItems(): List<AccountItem> =
        historyStorage.getWatched().map { entry ->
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
        }

    private fun searchHistoryItems(): List<AccountItem> =
        searchHistoryStorage.getQueries().mapIndexed { index, query ->
            AccountItem(
                id = "query:$index:$query",
                title = query,
                meta = getString(R.string.history_search_meta),
                clickable = false,
            )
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

    companion object {
        private const val EXTRA_SECTION = "section"

        fun newIntent(context: Context, section: AccountSection): Intent =
            Intent(context, AccountSectionActivity::class.java)
                .putExtra(EXTRA_SECTION, section.key)
    }
}
