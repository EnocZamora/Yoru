package com.zeki.yoru.ui

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.LibraryEntry
import com.zeki.yoru.core.LibraryStorage
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.databinding.ActivityMainBinding
import com.zeki.yoru.databinding.DialogSourceBinding
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: SourceStorage
    private lateinit var libraryStorage: LibraryStorage
    private lateinit var adapter: SourceAdapter
    private lateinit var libraryAdapter: LibraryAdapter
    private var libraryFilter: LibraryFilter = LibraryFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = SourceStorage(this)
        libraryStorage = LibraryStorage(this)

        adapter = SourceAdapter(
            onEdit = { source -> showSourceDialog(source) },
            onToggle = { source ->
                storage.toggleEnabled(source.id)
                refreshSources()
            },
            onDelete = { source -> confirmDelete(source) },
            onSearch = { source ->
                startActivity(SearchActivity.newIntent(this, source))
            },
        )

        libraryAdapter = LibraryAdapter(
            scope = lifecycleScope,
            onClick = { entry -> openLibraryEntry(entry) },
        )

        binding.libraryRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.libraryRecyclerView.adapter = libraryAdapter
        binding.sourcesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.sourcesRecyclerView.adapter = adapter
        binding.addSourceFab.setOnClickListener { showSourceDialog(null) }
        binding.userButton.setOnClickListener {
            startActivity(Intent(this, UserActivity::class.java))
        }
        binding.filterAll.setOnClickListener { setLibraryFilter(LibraryFilter.ALL) }
        binding.filterWatchLater.setOnClickListener {
            setLibraryFilter(LibraryFilter.WATCH_LATER)
        }
        binding.filterFavorites.setOnClickListener {
            setLibraryFilter(LibraryFilter.FAVORITES)
        }

        refreshSources()
        refreshLibrary()
    }

    override fun onResume() {
        super.onResume()
        refreshSources()
        refreshLibrary()
    }

    private fun refreshSources() {
        val sources = storage.getSources()
        adapter.submitList(sources)
        if (sources.isEmpty()) {
            binding.emptyState.fadeIn()
        } else {
            binding.emptyState.fadeOut()
        }
    }

    private fun setLibraryFilter(filter: LibraryFilter) {
        libraryFilter = filter
        refreshLibrary()
    }

    private fun refreshLibrary() {
        val entries = libraryStorage.getAll()
        val filtered = when (libraryFilter) {
            LibraryFilter.ALL -> entries
            LibraryFilter.WATCH_LATER -> entries.filter { it.watchLater }
            LibraryFilter.FAVORITES -> entries.filter { it.isFavorite }
        }
        libraryAdapter.submitList(filtered)

        binding.filterAll.isSelected = libraryFilter == LibraryFilter.ALL
        binding.filterWatchLater.isSelected = libraryFilter == LibraryFilter.WATCH_LATER
        binding.filterFavorites.isSelected = libraryFilter == LibraryFilter.FAVORITES

        if (filtered.isEmpty()) {
            binding.libraryEmpty.text = getString(
                when (libraryFilter) {
                    LibraryFilter.ALL -> R.string.library_empty_all
                    LibraryFilter.WATCH_LATER -> R.string.library_empty_watch_later
                    LibraryFilter.FAVORITES -> R.string.library_empty_favorites
                },
            )
            binding.libraryEmpty.fadeIn()
        } else {
            binding.libraryEmpty.fadeOut()
        }
    }

    private fun openLibraryEntry(entry: LibraryEntry) {
        startActivity(
            MediaDetailActivity.newIntent(
                context = this,
                source = entry.toSource(),
                mediaUrl = entry.mediaUrl,
                title = entry.title,
                coverUrl = entry.coverUrl,
            ),
        )
    }

    private fun showSourceDialog(existing: Source?) {
        val dialogBinding = DialogSourceBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(
                if (existing == null) R.string.add_source else R.string.edit_source,
            )
            .setView(dialogBinding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()

        dialogBinding.nameInput.setText(existing?.name.orEmpty())
        dialogBinding.baseUrlInput.setText(existing?.baseUrl.orEmpty())
        dialogBinding.searchTemplateInput.setText(existing?.searchPathTemplate.orEmpty())

        dialog.setOnShowListener {
            dialog.animateIn()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (validate(dialogBinding)) {
                    val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
                    val baseUrl = dialogBinding.baseUrlInput.text?.toString()?.trim().orEmpty()
                    val searchTemplate = dialogBinding.searchTemplateInput.text
                        ?.toString()
                        ?.trim()
                        .orEmpty()

                    val source = existing?.copy(
                        name = name,
                        baseUrl = baseUrl,
                        searchPathTemplate = searchTemplate,
                    ) ?: Source(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        baseUrl = baseUrl,
                        searchPathTemplate = searchTemplate,
                    )

                    storage.addOrUpdate(source)
                    refreshSources()
                    dialog.dismiss()
                }
            }
        }

        dialog.show()
    }

    private fun validate(dialogBinding: DialogSourceBinding): Boolean {
        val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
        val baseUrl = dialogBinding.baseUrlInput.text?.toString()?.trim().orEmpty()
        val searchTemplate = dialogBinding.searchTemplateInput.text
            ?.toString()
            ?.trim()
            .orEmpty()

        dialogBinding.nameInputLayout.error = null
        dialogBinding.baseUrlInputLayout.error = null
        dialogBinding.searchTemplateInputLayout.error = null

        var valid = true

        if (name.isEmpty()) {
            dialogBinding.nameInputLayout.error = getString(R.string.error_name_required)
            valid = false
        }

        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            dialogBinding.baseUrlInputLayout.error = getString(R.string.error_base_url_invalid)
            valid = false
        }

        if (searchTemplate.isEmpty()) {
            dialogBinding.searchTemplateInputLayout.error =
                getString(R.string.error_search_template_required)
            valid = false
        }

        return valid
    }

    private fun confirmDelete(source: Source) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.delete_source_title)
            .setMessage(getString(R.string.delete_source_message, source.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                storage.delete(source.id)
                refreshSources()
            }
            .create()
        dialog.show()
        dialog.animateIn()
    }

    private enum class LibraryFilter {
        ALL,
        WATCH_LATER,
        FAVORITES,
    }
}
