package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.CatalogCategory
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.SearchHistoryStorage
import com.zeki.yoru.core.SearchResult
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceExtractor
import com.zeki.yoru.core.SourceResolver
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.TaxonomyStorage
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivitySearchBinding
import com.zeki.yoru.databinding.ItemCatalogSectionBinding
import com.zeki.yoru.databinding.ItemSearchResultBinding
import com.zeki.yoru.databinding.ItemSuggestionBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySearchBinding
    private lateinit var source: Source
    private lateinit var extractor: SourceExtractor
    private lateinit var adapter: SearchResultAdapter
    private lateinit var suggestionsAdapter: SuggestionAdapter
    private lateinit var library: LibraryStorage
    private lateinit var searchHistory: SearchHistoryStorage
    private lateinit var taxonomyStorage: TaxonomyStorage
    private var initJob: Job? = null
    private var searchJob: Job? = null
    private var suggestionsJob: Job? = null
    private var catalogJob: Job? = null
    private var categoriesJob: Job? = null
    private var activeLoads = 0
    private var selectedCategory: CatalogCategory? = null
    private val categoryChips = mutableListOf<Pair<TextView, CatalogCategory>>()
    private val catalogCache = mutableMapOf<String, List<SearchResult>>()
    private var renderedCatalogSignature: List<String>? = null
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
        val selectedSource = sourceFromIntent(intent)
        if (selectedSource == null) {
            finish()
            return
        }
        source = selectedSource

        binding = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        YoruTheme.applySystemBars(this, YoruTheme.palette(this).background)

        extractor = SourceResolver.createExtractor(source)
        library = LibraryStorage(this)
        searchHistory = SearchHistoryStorage(this)
        taxonomyStorage = TaxonomyStorage(this)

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

        initJob = lifecycleScope.launch {
            val storedSource = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                SourceStorage(this@SearchActivity)
                    .getSources()
                    .firstOrNull { it.id == selectedSource.id }
            }
            if (isFinishing || isDestroyed) return@launch
            if (storedSource != null) {
                source = storedSource
                extractor = SourceResolver.createExtractor(source)
                adapter.updateReferer(source.baseUrl)
            }
            loadCatalogCategories()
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
        categoriesJob?.cancel()
        catalogJob?.cancel()
        searchJob?.cancel()
        suggestionsJob?.cancel()
        super.onDestroy()
    }

    private fun loadCatalogCategories() {
        categoriesJob?.cancel()
        beginLoad()
        categoriesJob = lifecycleScope.launch {
            try {
                val freshTaxonomy = withContext(Dispatchers.IO) {
                    taxonomyStorage.getFresh(source)
                }
                val configuredUser = withContext(Dispatchers.IO) {
                    val parsed = taxonomyStorage.parseUserCategories(
                        source,
                        source.extractorConfig.customCategories,
                    )
                    if (parsed.isNotEmpty()) {
                        taxonomyStorage.saveUserCategories(source, parsed)
                    }
                    parsed
                }
                val freshDetected = freshTaxonomy?.detected.orEmpty()
                if (freshDetected.isNotEmpty()) {
                    val user = configuredUser.ifEmpty {
                        freshTaxonomy?.userDefined.orEmpty()
                    }
                    applyTaxonomyCategories(mergeCategories(freshDetected, user))
                    return@launch
                }

                val detected = try {
                    withContext(Dispatchers.IO) { extractor.getCatalogCategories() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (!isActive) return@launch
                val validDetected = detected.filter { category ->
                    category.id.isNotBlank() && category.name.isNotBlank() &&
                        SourceResolver.resolveAgainst(source.baseUrl, category.url) != null
                }
                if (validDetected.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        taxonomyStorage.saveDetected(source, validDetected)
                    }
                    val user = configuredUser.ifEmpty {
                        freshTaxonomy?.userDefined.orEmpty()
                    }
                    applyTaxonomyCategories(mergeCategories(validDetected, user))
                } else {
                    val stale = withContext(Dispatchers.IO) { taxonomyStorage.getAny(source) }
                    val staleDetected = stale?.detected.orEmpty()
                    if (staleDetected.isNotEmpty()) {
                        val user = configuredUser.ifEmpty { stale?.userDefined.orEmpty() }
                        applyTaxonomyCategories(mergeCategories(staleDetected, user))
                    } else {
                        val user = configuredUser.ifEmpty { stale?.userDefined.orEmpty() }
                        val todo = CatalogCategory(
                            id = CATALOG_ALL_ID,
                            name = getString(R.string.catalog_all),
                            url = extractor.defaultCatalogUrl(),
                            isGenre = false,
                            section = "all",
                        )
                        applyTaxonomyCategories(mergeCategories(listOf(todo), user))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val todo = CatalogCategory(
                    id = CATALOG_ALL_ID,
                    name = getString(R.string.catalog_all),
                    url = extractor.defaultCatalogUrl(),
                    isGenre = false,
                    section = "all",
                )
                applyTaxonomyCategories(listOf(todo))
            } finally {
                endLoad()
            }
        }
    }

    private fun mergeCategories(
        detected: List<CatalogCategory>,
        user: List<CatalogCategory>,
    ): List<CatalogCategory> {
        val merged = LinkedHashMap<String, CatalogCategory>()
        detected.forEach { merged[it.id] = it }
        user.forEach { merged[it.id] = it }
        return merged.values.toList()
    }

    private fun applyTaxonomyCategories(categories: List<CatalogCategory>) {
        if (categories.isEmpty()) {
            showCatalogUnavailable()
            return
        }
        renderCatalogSections(categories)
        if (searchJob?.isActive == true) return
        val singleTodo = categories.size == 1 && categories.first().id == CATALOG_ALL_ID
        if (singleTodo) {
            selectedCategory = categories.first()
            updateChipSelection()
            binding.errorText.isVisible = false
            loadCatalog(categories.first())
        } else {
            selectedCategory = null
            updateChipSelection()
            binding.resultsHeader.isVisible = false
            adapter.submitList(emptyList())
            binding.errorText.isVisible = false
            binding.emptyText.text = getString(R.string.catalog_prompt)
            binding.emptyText.alpha = 1f
            binding.emptyText.isVisible = true
        }
    }

    private fun renderCatalogSections(categories: List<CatalogCategory>) {
        val signature = categories.map {
            "${it.id}|${it.name}|${it.url}|${it.section}|${it.isGenre}"
        }
        if (signature == renderedCatalogSignature) {
            binding.catalogSection.isVisible = true
            binding.catalogSection.alpha = 1f
            return
        }
        renderedCatalogSignature = signature
        binding.catalogSections.removeAllViews()
        categoryChips.clear()

        val order = listOf("all", "genero", "tipo", "categoria", "custom")
        val grouped = LinkedHashMap<String, MutableList<CatalogCategory>>()
        for (category in categories) {
            val key = category.section.ifBlank { "other" }
            grouped.getOrPut(key) { mutableListOf() }.add(category)
        }
        val orderedSections = grouped.entries.sortedBy { entry ->
            val index = order.indexOf(entry.key)
            if (index >= 0) index else order.size
        }

        for ((sectionKey, items) in orderedSections) {
            val sectionBinding = ItemCatalogSectionBinding.inflate(
                layoutInflater,
                binding.catalogSections,
                false,
            )
            sectionBinding.sectionTitle.text = sectionTitle(sectionKey)
            for (category in items) {
                val chip = layoutInflater.inflate(
                    R.layout.item_catalog_chip,
                    sectionBinding.sectionChips,
                    false,
                ) as TextView
                chip.text = category.name
                chip.isSelected = false
                chip.setOnClickListener { onCategorySelected(category) }
                sectionBinding.sectionChips.addView(chip)
                categoryChips.add(chip to category)
            }
            binding.catalogSections.addView(sectionBinding.root)
        }
        binding.catalogSection.isVisible = true
        binding.catalogSection.alpha = 1f
    }

    private fun sectionTitle(section: String): String = when (section) {
        "all" -> getString(R.string.catalog_section_explore)
        "genero" -> getString(R.string.catalog_section_genres)
        "tipo" -> getString(R.string.catalog_section_type)
        "categoria" -> getString(R.string.catalog_section_category)
        "custom" -> getString(R.string.catalog_section_custom)
        else -> getString(R.string.catalog_section_other)
    }

    private fun showCatalogUnavailable() {
        binding.catalogSection.isVisible = false
        renderedCatalogSignature = null
        binding.catalogSections.removeAllViews()
        categoryChips.clear()
        selectedCategory = null
        catalogCache.clear()
        if (searchJob?.isActive == true) return
        binding.resultsHeader.isVisible = false
        adapter.submitList(emptyList())
        binding.errorText.isVisible = false
        binding.emptyText.text = getString(R.string.catalog_unavailable)
        binding.emptyText.alpha = 1f
        binding.emptyText.isVisible = true
    }

    private fun onCategorySelected(category: CatalogCategory) {
        selectedCategory = category
        updateChipSelection()
        hideSuggestions()
        hideKeyboard()
        binding.searchInput.error = null
        loadCatalog(category)
    }

    private fun loadCatalog(category: CatalogCategory) {
        searchJob?.cancel()
        searchJob = null
        catalogJob?.cancel()
        binding.errorText.isVisible = false
        binding.resultsHeader.text = getString(R.string.catalog_results_header, category.name)
        binding.resultsHeader.alpha = 1f
        binding.resultsHeader.isVisible = true

        val cached = catalogCache[category.id]
        if (cached != null) {
            adapter.submitList(cached)
            if (cached.isEmpty()) {
                binding.emptyText.text = getString(R.string.catalog_empty)
                binding.emptyText.alpha = 1f
                binding.emptyText.isVisible = true
            } else {
                binding.emptyText.isVisible = false
            }
            return
        }

        adapter.submitList(emptyList())
        binding.emptyText.isVisible = false
        beginLoad()
        catalogJob = lifecycleScope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    extractor.getCatalog(category)
                }
                if (!isActive) return@launch
                catalogCache[category.id] = results
                applyResults(results, getString(R.string.catalog_empty))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                applyResults(emptyList(), getString(R.string.catalog_empty))
            } finally {
                endLoad()
            }
        }
    }

    private fun updateChipSelection() {
        val selected = selectedCategory
        for ((chip, category) in categoryChips) {
            chip.isSelected = selected?.id == category.id
        }
    }

    private fun applyResults(results: List<SearchResult>, emptyMessage: String) {
        adapter.submitList(results)
        if (results.isEmpty()) {
            binding.emptyText.text = emptyMessage
            binding.emptyText.alpha = 1f
            binding.emptyText.isVisible = true
        } else {
            binding.emptyText.isVisible = false
        }
    }

    private fun beginLoad() {
        activeLoads++
        binding.progressBar.alpha = 1f
        binding.progressBar.isVisible = true
    }

    private fun endLoad() {
        activeLoads = (activeLoads - 1).coerceAtLeast(0)
        if (activeLoads == 0) binding.progressBar.isVisible = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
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
            val suggestions = withContext(Dispatchers.IO) { buildSuggestions(query) }
            if (suggestions.isEmpty()) {
                suggestionsAdapter.submitList(emptyList())
                binding.suggestionsRecyclerView.isVisible = false
            } else {
                suggestionsAdapter.submitList(suggestions)
                binding.suggestionsRecyclerView.alpha = 1f
                binding.suggestionsRecyclerView.isVisible = true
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
        binding.suggestionsRecyclerView.isVisible = false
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
        hideKeyboard()
        lifecycleScope.launch(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            searchHistory.addQuery(query)
        }

        catalogJob?.cancel()
        catalogJob = null
        selectedCategory = null
        updateChipSelection()
        searchJob?.cancel()
        adapter.submitList(emptyList())
        binding.errorText.isVisible = false
        binding.emptyText.isVisible = false
        binding.resultsHeader.text = getString(R.string.search_results_header)
        binding.resultsHeader.alpha = 1f
        binding.resultsHeader.isVisible = true
        beginLoad()

        searchJob = lifecycleScope.launch {
            try {
                val results = extractor.search(query)
                if (!isActive) return@launch
                applyResults(results, getString(R.string.no_results))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.emptyText.isVisible = false
                binding.errorText.text = getString(R.string.error_search, errorMessage(e))
                binding.errorText.alpha = 1f
                binding.errorText.isVisible = true
            } finally {
                endLoad()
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
        private const val CATALOG_ALL_ID = "all"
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

private const val MAX_VISIBLE_RESULT_GENRES = 4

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
    private var referer: String,
    private val scope: CoroutineScope,
    private val onClick: (SearchResult) -> Unit,
) : ListAdapter<SearchResult, SearchResultAdapter.ViewHolder>(DiffCallback) {

    fun updateReferer(value: String) {
        if (referer != value) referer = value
    }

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
            if (result.genres.isEmpty()) {
                binding.resultGenres.visibility = View.GONE
            } else {
                val visibleGenres = result.genres.take(MAX_VISIBLE_RESULT_GENRES)
                val extraCount = result.genres.size - visibleGenres.size
                val extraText = if (extraCount > 0) {
                    " " + binding.root.context.getString(R.string.genre_more, extraCount)
                } else {
                    ""
                }
                binding.resultGenres.text = visibleGenres.joinToString(" · ") + extraText
                binding.resultGenres.visibility = View.VISIBLE
            }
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
