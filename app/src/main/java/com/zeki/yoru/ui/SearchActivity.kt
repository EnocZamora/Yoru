package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.SearchHistoryStorage
import com.zeki.yoru.core.SearchResult
import com.zeki.yoru.core.Source
import com.zeki.yoru.databinding.ActivitySearchBinding
import com.zeki.yoru.databinding.ItemSearchResultBinding
import com.zeki.yoru.databinding.ItemSuggestionBinding
import com.zeki.yoru.extractors.JkAnimeExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySearchBinding
    private lateinit var source: Source
    private lateinit var extractor: JkAnimeExtractor
    private lateinit var adapter: SearchResultAdapter
    private lateinit var suggestionsAdapter: SuggestionAdapter
    private lateinit var library: LibraryStorage
    private lateinit var searchHistory: SearchHistoryStorage
    private var searchJob: Job? = null
    private var suggestionsJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selectedSource = sourceFromIntent(intent)
        if (selectedSource == null) {
            finish()
            return
        }
        source = selectedSource

        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        extractor = JkAnimeExtractor(source)
        library = LibraryStorage(this)
        searchHistory = SearchHistoryStorage(this)

        adapter = SearchResultAdapter(
            referer = source.baseUrl,
            scope = lifecycleScope,
            onClick = { result ->
                startActivity(
                    MediaDetailActivity.newIntent(
                        context = this,
                        source = source,
                        mediaUrl = result.url,
                        title = result.title,
                        coverUrl = result.coverUrl,
                    ),
                )
            },
        )
        binding.resultsRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.resultsRecyclerView.adapter = adapter

        suggestionsAdapter = SuggestionAdapter { suggestion ->
            onSuggestionSelected(suggestion)
        }
        binding.suggestionsRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.suggestionsRecyclerView.adapter = suggestionsAdapter

        binding.searchButton.setOnClickListener { performSearch() }
        binding.searchInput.setOnEditorActionListener { _, actionId, event ->
            val isSearchAction = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE
            val isEnter = event != null &&
                event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (isSearchAction || isEnter) {
                performSearch()
                true
            } else {
                false
            }
        }
        binding.searchInput.doAfterTextChanged { editable ->
            scheduleSuggestions(editable?.toString().orEmpty())
        }
    }

    override fun onDestroy() {
        suggestionsJob?.cancel()
        super.onDestroy()
    }

    private fun scheduleSuggestions(rawQuery: String) {
        suggestionsJob?.cancel()
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            hideSuggestions()
            return
        }

        suggestionsJob = lifecycleScope.launch {
            delay(SUGGESTION_DEBOUNCE_MS)
            val suggestions = withContext(Dispatchers.Default) { buildSuggestions(query) }
            if (suggestions.isEmpty()) {
                suggestionsAdapter.submitList(emptyList())
                binding.suggestionsRecyclerView.fadeOut(120L)
            } else {
                suggestionsAdapter.submitList(suggestions)
                binding.suggestionsRecyclerView.fadeIn(150L)
            }
        }
    }

    private fun buildSuggestions(query: String): List<SearchSuggestion> {
        val normalized = query.lowercase()
        val suggestions = ArrayList<SearchSuggestion>(MAX_SUGGESTIONS)
        val seen = HashSet<String>()

        val recentMatches = searchHistory.getQueries()
            .filter { it.contains(normalized, ignoreCase = true) }
        for (item in recentMatches) {
            if (suggestions.size >= MAX_HISTORY_SUGGESTIONS) break
            if (seen.add(item.lowercase())) {
                suggestions.add(SearchSuggestion(text = item, isRecent = true))
            }
        }

        val libraryMatches = library.getAll()
            .map { it.title }
            .filter { it.isNotBlank() && it.contains(normalized, ignoreCase = true) }
            .sortedWith(
                compareBy<String> { !it.startsWith(query, ignoreCase = true) }
                    .thenBy { it.lowercase() },
            )
        var addedLibrary = 0
        for (title in libraryMatches) {
            if (suggestions.size >= MAX_SUGGESTIONS || addedLibrary >= MAX_LIBRARY_SUGGESTIONS) {
                break
            }
            if (seen.add(title.lowercase())) {
                suggestions.add(SearchSuggestion(text = title, isRecent = false))
                addedLibrary++
            }
        }
        return suggestions
    }

    private fun hideSuggestions() {
        suggestionsJob?.cancel()
        suggestionsJob = null
        suggestionsAdapter.submitList(emptyList())
        binding.suggestionsRecyclerView.animate().cancel()
        binding.suggestionsRecyclerView.visibility = View.GONE
        binding.suggestionsRecyclerView.alpha = 1f
    }

    private fun onSuggestionSelected(suggestion: SearchSuggestion) {
        val text = suggestion.text
        binding.searchInput.setText(text)
        binding.searchInput.setSelection(text.length)
        performSearch()
    }

    private fun performSearch() {
        val query = binding.searchInput.text?.toString()?.trim().orEmpty()
        hideSuggestions()
        if (query.isEmpty()) {
            binding.searchInput.error = getString(R.string.error_empty_query)
            return
        }
        binding.searchInput.error = null
        searchHistory.addQuery(query)

        searchJob?.cancel()
        adapter.submitList(emptyList())
        binding.errorText.fadeOut()
        binding.emptyText.fadeOut()
        binding.progressBar.fadeToggle(true, keepSpace = true)

        searchJob = lifecycleScope.launch {
            try {
                val results = extractor.search(query)
                adapter.submitList(results)
                if (results.isEmpty()) {
                    binding.emptyText.fadeIn()
                } else {
                    binding.emptyText.fadeOut()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.emptyText.fadeOut()
                binding.errorText.text = getString(R.string.error_search, errorMessage(e))
                binding.errorText.fadeIn()
            } finally {
                if (isActive) {
                    binding.progressBar.fadeToggle(false, keepSpace = true)
                }
            }
        }
    }

    private fun errorMessage(error: Exception): String {
        val raw = error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.unknown_error)
        return if (raw.length > MAX_ERROR_LENGTH) {
            raw.take(MAX_ERROR_LENGTH - 1).trimEnd() + "…"
        } else {
            raw
        }
    }

    private fun sourceFromIntent(intent: Intent?): Source? {
        val extras = intent ?: return null
        val id = extras.getStringExtra(EXTRA_ID)?.takeIf { it.isNotBlank() } ?: return null
        val name = extras.getStringExtra(EXTRA_NAME)?.takeIf { it.isNotBlank() } ?: return null
        val baseUrl = extras.getStringExtra(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() } ?: return null
        val template = extras.getStringExtra(EXTRA_SEARCH_TEMPLATE)?.takeIf { it.isNotBlank() }
            ?: return null
        return Source(
            id = id,
            name = name,
            baseUrl = baseUrl,
            searchPathTemplate = template,
        )
    }

    companion object {
        private const val MAX_ERROR_LENGTH = 220
        private const val SUGGESTION_DEBOUNCE_MS = 300L
        private const val MAX_SUGGESTIONS = 8
        private const val MAX_HISTORY_SUGGESTIONS = 4
        private const val MAX_LIBRARY_SUGGESTIONS = 5
        private const val EXTRA_ID = "id"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_BASE_URL = "baseUrl"
        private const val EXTRA_SEARCH_TEMPLATE = "searchPathTemplate"

        fun newIntent(context: Context, source: Source): Intent =
            Intent(context, SearchActivity::class.java).apply {
                putExtra(EXTRA_ID, source.id)
                putExtra(EXTRA_NAME, source.name)
                putExtra(EXTRA_BASE_URL, source.baseUrl)
                putExtra(EXTRA_SEARCH_TEMPLATE, source.searchPathTemplate)
            }
    }
}

private data class SearchSuggestion(
    val text: String,
    val isRecent: Boolean,
)

private class SuggestionAdapter(
    private val onClick: (SearchSuggestion) -> Unit,
) : ListAdapter<SearchSuggestion, SuggestionAdapter.ViewHolder>(SuggestionDiff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSuggestionBinding.inflate(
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
        private val binding: ItemSuggestionBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(suggestion: SearchSuggestion, onClick: (SearchSuggestion) -> Unit) {
            binding.suggestionText.text = suggestion.text
            binding.suggestionTag.text = binding.root.context.getString(
                if (suggestion.isRecent) R.string.suggestion_recent
                else R.string.suggestion_library,
            )
            binding.root.setOnClickListener { onClick(suggestion) }
        }
    }

    private object SuggestionDiff : DiffUtil.ItemCallback<SearchSuggestion>() {
        override fun areItemsTheSame(
            oldItem: SearchSuggestion,
            newItem: SearchSuggestion,
        ): Boolean = oldItem.text.equals(newItem.text, ignoreCase = true)

        override fun areContentsTheSame(
            oldItem: SearchSuggestion,
            newItem: SearchSuggestion,
        ): Boolean = oldItem == newItem
    }
}

private class SearchResultAdapter(
    private val referer: String,
    private val scope: CoroutineScope,
    private val onClick: (SearchResult) -> Unit,
) : ListAdapter<SearchResult, SearchResultAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemSearchResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), referer, scope, onClick)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelCover()
    }

    class ViewHolder(
        private val binding: ItemSearchResultBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            result: SearchResult,
            referer: String,
            scope: CoroutineScope,
            onClick: (SearchResult) -> Unit,
        ) {
            binding.resultTitle.text = result.title
            binding.resultSource.text = result.sourceName
            CoverLoader.load(
                context = binding.root.context,
                imageView = binding.resultCover,
                url = result.coverUrl,
                referer = referer,
                scope = scope,
            )
            binding.root.setOnClickListener { onClick(result) }
        }

        fun cancelCover() {
            CoverLoader.cancel(binding.resultCover)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<SearchResult>() {
        override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem.url == newItem.url

        override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem == newItem
    }
}
