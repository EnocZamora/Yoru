package com.zeki.yoru.ui

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.ExtractorConfig
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceResolver
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.TaxonomyStorage
import com.zeki.yoru.databinding.ActivityMainBinding
import com.zeki.yoru.databinding.DialogSourceBinding
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: SourceStorage
    private lateinit var taxonomyStorage: TaxonomyStorage
    private lateinit var adapter: SourceAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = SourceStorage(this)
        taxonomyStorage = TaxonomyStorage(this)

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

        binding.sourcesRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.sourcesRecyclerView.adapter = adapter
        binding.addSourceFab.setOnClickListener { showSourceDialog(null) }
        binding.userButton.setOnClickListener {
            startActivity(Intent(this, UserActivity::class.java))
        }

        refreshSources()
    }

    override fun onResume() {
        super.onResume()
        refreshSources()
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
        val config = existing?.extractorConfig ?: ExtractorConfig()
        dialogBinding.resultSelectorInput.setText(config.resultSelector)
        dialogBinding.episodeSelectorInput.setText(config.episodeSelector)
        dialogBinding.serverSelectorInput.setText(config.serverSelector)
        dialogBinding.paginationSelectorInput.setText(config.paginationSelector)
        dialogBinding.customCategoriesInput.setText(config.customCategories)

        val hasAdvanced = listOf(
            config.resultSelector,
            config.episodeSelector,
            config.serverSelector,
            config.paginationSelector,
            config.customCategories,
        ).any { it.isNotBlank() }
        dialogBinding.advancedContainer.visibility = if (hasAdvanced) View.VISIBLE else View.GONE
        dialogBinding.advancedToggle.setOnClickListener {
            dialogBinding.advancedContainer.visibility =
                if (dialogBinding.advancedContainer.visibility == View.VISIBLE) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
        }

        fun candidateSource(): Source {
            val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
            val baseUrl = SourceResolver.normalizedBaseUrl(
                dialogBinding.baseUrlInput.text?.toString().orEmpty(),
            )
            val template = dialogBinding.searchTemplateInput.text?.toString()?.trim().orEmpty()
            return Source(
                id = existing?.id ?: "preview",
                name = name.ifBlank { "Fuente" },
                baseUrl = baseUrl,
                searchPathTemplate = template,
                adapterId = existing?.adapterId ?: com.zeki.yoru.core.AdapterIds.AUTO,
            )
        }

        fun updatePreview() {
            val candidate = candidateSource()
            val adapterLabel = SourceResolver.adapterLabel(candidate)
            dialogBinding.adapterInfo.text =
                getString(R.string.source_adapter_label, adapterLabel)
            val resolved = if (candidate.baseUrl.isBlank()) {
                "—"
            } else {
                SourceResolver.previewSearchUrl(
                    candidate,
                    dialogBinding.searchTemplateInput.text?.toString(),
                )
            }
            dialogBinding.resolvedUrlPreview.text =
                getString(R.string.source_resolved_url_preview, resolved)
        }

        val previewWatcher = { _: android.text.Editable? ->
            updatePreview()
            dialogBinding.testResult.visibility = View.GONE
        }
        dialogBinding.nameInput.doAfterTextChanged(previewWatcher)
        dialogBinding.baseUrlInput.doAfterTextChanged(previewWatcher)
        dialogBinding.searchTemplateInput.doAfterTextChanged(previewWatcher)
        updatePreview()

        dialogBinding.testButton.setOnClickListener {
            val candidate = candidateSource()
            if (!SourceResolver.isValidBaseUrl(candidate.baseUrl)) {
                dialogBinding.baseUrlInputLayout.error =
                    getString(R.string.error_base_url_invalid)
                return@setOnClickListener
            }
            dialogBinding.baseUrlInputLayout.error = null
            dialogBinding.testButton.isEnabled = false
            dialogBinding.testButton.text = getString(R.string.source_testing)
            dialogBinding.testResult.visibility = View.VISIBLE
            dialogBinding.testResult.text = getString(R.string.source_testing)
            lifecycleScope.launch {
                val result = SourceResolver.testConnection(candidate)
                if (!dialog.isShowing) return@launch
                dialogBinding.testButton.isEnabled = true
                dialogBinding.testButton.text = getString(R.string.source_test_connection)
                dialogBinding.testResult.visibility = View.VISIBLE
                dialogBinding.testResult.text = getString(
                    R.string.source_test_result_format,
                    result.message,
                    result.requestedUrl,
                    result.finalUrl ?: "—",
                )
            }
        }

        dialog.setOnShowListener {
            dialog.animateIn()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (validate(dialogBinding)) {
                    val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
                    val baseUrl = SourceResolver.normalizedBaseUrl(
                        dialogBinding.baseUrlInput.text?.toString().orEmpty(),
                    )
                    val templateInput = dialogBinding.searchTemplateInput.text
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                    val newConfig = ExtractorConfig(
                        resultSelector = dialogBinding.resultSelectorInput.text?.toString()
                            ?.trim().orEmpty(),
                        episodeSelector = dialogBinding.episodeSelectorInput.text?.toString()
                            ?.trim().orEmpty(),
                        serverSelector = dialogBinding.serverSelectorInput.text?.toString()
                            ?.trim().orEmpty(),
                        paginationSelector = dialogBinding.paginationSelectorInput.text
                            ?.toString()?.trim().orEmpty(),
                        customCategories = dialogBinding.customCategoriesInput.text?.toString()
                            ?.trim().orEmpty(),
                    )
                    val draft = existing?.let {
                        it.copy(
                            name = name,
                            baseUrl = baseUrl,
                            adapterId = it.adapterId,
                            extractorConfig = newConfig,
                        )
                    } ?: Source(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        baseUrl = baseUrl,
                        searchPathTemplate = templateInput,
                        extractorConfig = newConfig,
                    )
                    val resolvedTemplate = templateInput.ifBlank {
                        SourceResolver.defaultSearchTemplate(draft)
                    }
                    val source = draft.copy(searchPathTemplate = resolvedTemplate)

                    val baseChanged = existing == null ||
                        SourceResolver.normalizedBaseUrl(existing.baseUrl) !=
                        SourceResolver.normalizedBaseUrl(source.baseUrl)
                    if (baseChanged) {
                        taxonomyStorage.clearSource(source.id)
                    }
                    storage.addOrUpdate(source)
                    if (baseChanged || existing?.extractorConfig?.customCategories !=
                        source.extractorConfig.customCategories
                    ) {
                        taxonomyStorage.saveUserCategories(
                            source,
                            taxonomyStorage.parseUserCategories(
                                source,
                                source.extractorConfig.customCategories,
                            ),
                        )
                    }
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

        dialogBinding.nameInputLayout.error = null
        dialogBinding.baseUrlInputLayout.error = null
        dialogBinding.searchTemplateInputLayout.error = null

        var valid = true

        if (name.isEmpty()) {
            dialogBinding.nameInputLayout.error = getString(R.string.error_name_required)
            valid = false
        }

        if (!SourceResolver.isValidBaseUrl(baseUrl)) {
            dialogBinding.baseUrlInputLayout.error = getString(R.string.error_base_url_invalid)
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
                taxonomyStorage.clearSource(source.id)
                refreshSources()
            }
            .create()
        dialog.show()
        dialog.animateIn()
    }
}
