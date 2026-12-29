package com.zeki.yoru.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
import com.zeki.yoru.core.SearchResult
import com.zeki.yoru.core.Source
import com.zeki.yoru.databinding.ActivitySearchBinding
import com.zeki.yoru.databinding.ItemSearchResultBinding
import com.zeki.yoru.extractors.JkAnimeExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SearchActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySearchBinding
    private lateinit var source: Source
    private lateinit var extractor: JkAnimeExtractor
    private lateinit var adapter: SearchResultAdapter
    private var searchJob: Job? = null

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

        adapter = SearchResultAdapter { result ->
            startActivity(
                MediaDetailActivity.newIntent(
                    context = this,
                    source = source,
                    mediaUrl = result.url,
                    title = result.title,
                ),
            )
        }
        binding.resultsRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.resultsRecyclerView.adapter = adapter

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
    }

    private fun performSearch() {
        val query = binding.searchInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) {
            binding.searchInput.error = getString(R.string.error_empty_query)
            return
        }
        binding.searchInput.error = null

        searchJob?.cancel()
        adapter.submitList(emptyList())
        binding.errorText.isVisible = false
        binding.emptyText.isVisible = false
        binding.progressBar.isVisible = true

        searchJob = lifecycleScope.launch {
            try {
                val results = extractor.search(query)
                adapter.submitList(results)
                binding.emptyText.isVisible = results.isEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.errorText.text = getString(R.string.error_search, errorMessage(e))
                binding.errorText.isVisible = true
            } finally {
                if (isActive) {
                    binding.progressBar.isVisible = false
                }
            }
        }
    }

    private fun errorMessage(error: Exception): String =
        error.message?.takeIf { it.isNotBlank() } ?: getString(R.string.unknown_error)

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

private class SearchResultAdapter(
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
        holder.bind(getItem(position), onClick)
    }

    class ViewHolder(
        private val binding: ItemSearchResultBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(result: SearchResult, onClick: (SearchResult) -> Unit) {
            binding.resultTitle.text = result.title
            binding.resultSource.text = result.sourceName
            binding.root.setOnClickListener { onClick(result) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<SearchResult>() {
        override fun areItemsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem.url == newItem.url

        override fun areContentsTheSame(oldItem: SearchResult, newItem: SearchResult): Boolean =
            oldItem == newItem
    }
}
