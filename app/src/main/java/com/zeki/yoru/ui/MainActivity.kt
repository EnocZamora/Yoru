package com.zeki.yoru.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.CrashLog
import com.zeki.yoru.core.ExtractorConfig
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceResolver
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.TaxonomyStorage
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityMainBinding
import com.zeki.yoru.databinding.DialogSourceBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: SourceStorage
    private lateinit var taxonomyStorage: TaxonomyStorage
    private lateinit var adapter: SourceAdapter
    private var sourceDialog: AlertDialog? = null
    private var deleteDialog: AlertDialog? = null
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
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = SourceStorage(this)
        taxonomyStorage = TaxonomyStorage(this)

        adapter = SourceAdapter(
            onEdit = { source -> showSourceDialogSafe(source) },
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
        binding.addSourceFab.setOnClickListener { showSourceDialogSafe(null) }
        binding.userButton.setOnClickListener {
            startActivity(Intent(this, UserActivity::class.java))
        }
        // Acceso discreto al diagnóstico local: pulsación larga en el título.
        binding.titleText.setOnLongClickListener {
            showCrashLogDialog()
            true
        }

        refreshSources()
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

    override fun onResume() {
        super.onResume()
        refreshSources()
    }

    override fun onDestroy() {
        sourceDialog?.let { dialog -> runCatching { if (dialog.isShowing) dialog.dismiss() } }
        sourceDialog = null
        deleteDialog?.let { dialog -> runCatching { if (dialog.isShowing) dialog.dismiss() } }
        deleteDialog = null
        super.onDestroy()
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

    /**
     * Nunca deja escapar una excepción al pulsar "Añadir fuente": si el
     * formulario avanzado falla al inflarse o configurarse, se registra el
     * stacktrace saneado y se abre un formulario simple programático.
     */
    private fun showSourceDialogSafe(existing: Source?) {
        if (isFinishing || isDestroyed) return
        try {
            showSourceDialog(existing)
        } catch (e: Exception) {
            Log.e(TAG, "Fallo al abrir el diálogo avanzado de fuente", e)
            CrashLog.recordCaught(this, e)
            sourceDialog?.let { dialog -> runCatching { if (dialog.isShowing) dialog.dismiss() } }
            sourceDialog = null
            if (isFinishing || isDestroyed) return
            try {
                showFallbackSourceDialog(existing)
            } catch (fallbackError: Exception) {
                Log.e(TAG, "Fallo al abrir el diálogo de respaldo", fallbackError)
                CrashLog.recordCaught(this, fallbackError)
                Toast.makeText(this, R.string.source_dialog_error, Toast.LENGTH_LONG).show()
            }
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
        dialogBinding.detailTemplateInput.setText(config.detailTemplate)
        dialogBinding.episodeTemplateInput.setText(config.episodeTemplate)

        val hasAdvanced = listOf(
            config.resultSelector,
            config.episodeSelector,
            config.serverSelector,
            config.paginationSelector,
            config.customCategories,
            config.detailTemplate,
            config.episodeTemplate,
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

        val presetChips: List<Pair<TextView, String?>> = listOf(
            dialogBinding.presetCustom to null,
            dialogBinding.presetSearchQuery to "/buscar?q={query}",
            dialogBinding.presetSearchS to "/?s={query}",
            dialogBinding.presetSearchPath to "/buscar/{query}/",
            dialogBinding.presetSlug to "/media/{slug}",
        )

        fun updatePresetSelection(rawTemplate: String) {
            val normalized = SourceResolver.normalizeTemplate(rawTemplate)
            val matched = presetChips.firstOrNull { (_, template) ->
                template != null && SourceResolver.normalizeTemplate(template) == normalized
            }
            val selectedView = matched?.first ?: dialogBinding.presetCustom
            presetChips.forEach { (view, _) -> view.isSelected = view === selectedView }
        }

        for ((view, template) in presetChips) {
            view.setOnClickListener {
                if (template == null) {
                    // Personalizada nunca pisa el texto que el usuario ya escribió.
                    updatePresetSelection(
                        dialogBinding.searchTemplateInput.text?.toString().orEmpty(),
                    )
                } else {
                    dialogBinding.searchTemplateInput.setText(template)
                    dialogBinding.searchTemplateInput.setSelection(template.length)
                }
            }
        }

        fun candidateSource(): Source {
            val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
            val baseUrl = SourceResolver.normalizedBaseUrl(
                dialogBinding.baseUrlInput.text?.toString().orEmpty(),
            )
            val template = SourceResolver.normalizeTemplate(
                dialogBinding.searchTemplateInput.text?.toString().orEmpty(),
            )
            return Source(
                id = existing?.id ?: "preview",
                name = name.ifBlank { "Fuente" },
                baseUrl = baseUrl,
                searchPathTemplate = template,
                adapterId = existing?.adapterId ?: com.zeki.yoru.core.AdapterIds.AUTO,
            )
        }

        fun updatePreview() {
            val rawTemplate = dialogBinding.searchTemplateInput.text?.toString().orEmpty()
            updatePresetSelection(rawTemplate)
            val candidate = candidateSource()
            dialogBinding.adapterInfo.text =
                getString(R.string.source_adapter_label, SourceResolver.adapterLabel(candidate))
            if (!SourceResolver.isTemplateValid(rawTemplate)) {
                val warning = getString(R.string.source_template_missing_placeholder)
                dialogBinding.searchTemplateInputLayout.error = warning
                dialogBinding.resolvedUrlPreview.text =
                    getString(R.string.source_resolved_url_warning, warning)
                return
            }
            dialogBinding.searchTemplateInputLayout.error = null
            val resolved = if (candidate.baseUrl.isBlank()) {
                "—"
            } else {
                SourceResolver.previewSearchUrl(candidate).ifBlank { "—" }
            }
            dialogBinding.resolvedUrlPreview.text =
                getString(R.string.source_resolved_url_preview, resolved)
        }

        val previewWatcher = { _: Editable? ->
            updatePreview()
            dialogBinding.testResult.visibility = View.GONE
        }
        dialogBinding.nameInput.doAfterTextChanged(previewWatcher)
        dialogBinding.baseUrlInput.doAfterTextChanged(previewWatcher)
        dialogBinding.searchTemplateInput.doAfterTextChanged(previewWatcher)
        updatePreview()

        dialogBinding.testButton.setOnClickListener {
            val candidate = candidateSource()
            val rawTemplate = dialogBinding.searchTemplateInput.text?.toString().orEmpty()
            var valid = true
            if (!SourceResolver.isValidBaseUrl(candidate.baseUrl)) {
                dialogBinding.baseUrlInputLayout.error =
                    getString(R.string.error_base_url_invalid)
                valid = false
            } else {
                dialogBinding.baseUrlInputLayout.error = null
            }
            if (!SourceResolver.isTemplateValid(rawTemplate)) {
                dialogBinding.searchTemplateInputLayout.error =
                    getString(R.string.source_template_missing_placeholder)
                valid = false
            }
            if (!valid) return@setOnClickListener

            dialogBinding.testButton.isEnabled = false
            dialogBinding.testButton.text = getString(R.string.source_testing)
            dialogBinding.testResult.visibility = View.VISIBLE
            dialogBinding.testResult.text = getString(R.string.source_testing)
            lifecycleScope.launch {
                try {
                    val result = SourceResolver.testConnection(candidate)
                    if (!dialog.isShowing || isFinishing || isDestroyed) return@launch
                    dialogBinding.testButton.isEnabled = true
                    dialogBinding.testButton.text = getString(R.string.source_test_connection)
                    dialogBinding.testResult.visibility = View.VISIBLE
                    val codeText = result.httpCode?.toString() ?: getString(R.string.source_http_none)
                    val redirectedText = getString(
                        if (result.redirected) R.string.source_yes else R.string.source_no,
                    )
                    val blockText = getString(
                        if (result.possibleBlock) {
                            R.string.source_block_hint_possible
                        } else {
                            R.string.source_block_hint_none
                        },
                    )
                    dialogBinding.testResult.text = getString(
                        R.string.source_test_result_format,
                        result.message,
                        result.requestedUrl.ifBlank { "—" },
                        result.finalUrl ?: "—",
                        codeText,
                        redirectedText,
                        blockText,
                        result.adapterLabel,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Prueba de conexión falló inesperadamente", e)
                    CrashLog.recordCaught(this@MainActivity, e)
                    if (!dialog.isShowing || isFinishing || isDestroyed) return@launch
                    dialogBinding.testButton.isEnabled = true
                    dialogBinding.testButton.text = getString(R.string.source_test_connection)
                    dialogBinding.testResult.visibility = View.VISIBLE
                    dialogBinding.testResult.text =
                        getString(R.string.source_dialog_error)
                }
            }
        }

        dialog.setOnShowListener {
            runCatching { dialog.animateIn() }
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val valid = try {
                    validate(dialogBinding)
                } catch (e: Exception) {
                    Log.e(TAG, "Validación de fuente falló", e)
                    CrashLog.recordCaught(this, e)
                    false
                }
                if (!valid) return@setOnClickListener
                val saved = saveSource(
                    existing = existing,
                    name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty(),
                    rawBaseUrl = dialogBinding.baseUrlInput.text?.toString().orEmpty(),
                    rawTemplate = dialogBinding.searchTemplateInput.text?.toString().orEmpty(),
                    config = ExtractorConfig(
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
                        detailTemplate = SourceResolver.normalizeTemplate(
                            dialogBinding.detailTemplateInput.text?.toString().orEmpty(),
                        ),
                        episodeTemplate = SourceResolver.normalizeTemplate(
                            dialogBinding.episodeTemplateInput.text?.toString().orEmpty(),
                        ),
                    ),
                )
                if (saved) dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (sourceDialog === dialog) sourceDialog = null
        }
        sourceDialog = dialog
        dialog.show()
    }

    /**
     * Formulario de respaldo sin TextInputLayout ni binding XML: solo vistas
     * básicas para que el alta/edición siga siendo posible ante fallos del
     * layout avanzado.
     */
    private fun showFallbackSourceDialog(existing: Source?) {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val context = this
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        val notice = TextView(context).apply {
            text = getString(R.string.source_dialog_fallback_notice)
            setTextColor(ContextCompat.getColor(context, R.color.yoru_text_secondary))
            textSize = 12f
        }
        container.addView(
            notice,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        fun addInput(hintRes: Int, initial: String, inputType: Int): EditText {
            val input = EditText(context).apply {
                hint = getString(hintRes)
                setText(initial)
                setSingleLine(true)
                this.inputType = inputType
                setTextColor(ContextCompat.getColor(context, R.color.yoru_text_primary))
                setHintTextColor(ContextCompat.getColor(context, R.color.yoru_text_secondary))
                setBackgroundResource(R.drawable.bg_search_input)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            container.addView(
                input,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) },
            )
            return input
        }

        val nameInput = addInput(
            R.string.source_name_hint,
            existing?.name.orEmpty(),
            InputType.TYPE_CLASS_TEXT,
        )
        val baseUrlInput = addInput(
            R.string.source_base_url_hint,
            existing?.baseUrl.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val templateInput = addInput(
            R.string.source_search_template_optional_hint,
            existing?.searchPathTemplate.orEmpty(),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.add_source else R.string.edit_source)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        dialog.setOnShowListener {
            runCatching { dialog.animateIn() }
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text?.toString()?.trim().orEmpty()
                val baseUrl = baseUrlInput.text?.toString()?.trim().orEmpty()
                val template = templateInput.text?.toString().orEmpty()
                var valid = true
                nameInput.error = null
                baseUrlInput.error = null
                templateInput.error = null
                if (name.isEmpty()) {
                    nameInput.error = getString(R.string.error_name_required)
                    valid = false
                }
                if (!SourceResolver.isValidBaseUrl(baseUrl)) {
                    baseUrlInput.error = getString(R.string.error_base_url_invalid)
                    valid = false
                }
                if (!SourceResolver.isTemplateValid(template)) {
                    templateInput.error = getString(R.string.source_template_missing_placeholder)
                    valid = false
                }
                if (!valid) return@setOnClickListener
                val saved = saveSource(
                    existing = existing,
                    name = name,
                    rawBaseUrl = baseUrl,
                    rawTemplate = template,
                    config = existing?.extractorConfig ?: ExtractorConfig(),
                )
                if (saved) dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            if (sourceDialog === dialog) sourceDialog = null
        }
        sourceDialog = dialog
        dialog.show()
    }

    private fun saveSource(
        existing: Source?,
        name: String,
        rawBaseUrl: String,
        rawTemplate: String,
        config: ExtractorConfig,
    ): Boolean {
        return try {
            val baseUrl = SourceResolver.normalizedBaseUrl(rawBaseUrl)
            val templateInput = SourceResolver.normalizeTemplate(rawTemplate)
            val draft = existing?.let {
                it.copy(
                    name = name,
                    baseUrl = baseUrl,
                    adapterId = it.adapterId,
                    extractorConfig = config,
                )
            } ?: Source(
                id = UUID.randomUUID().toString(),
                name = name,
                baseUrl = baseUrl,
                searchPathTemplate = templateInput,
                extractorConfig = config,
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
            true
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo guardar la fuente", e)
            CrashLog.recordCaught(this, e)
            Toast.makeText(this, R.string.source_save_error, Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun validate(dialogBinding: DialogSourceBinding): Boolean {
        val name = dialogBinding.nameInput.text?.toString()?.trim().orEmpty()
        val baseUrl = dialogBinding.baseUrlInput.text?.toString()?.trim().orEmpty()
        val rawTemplate = dialogBinding.searchTemplateInput.text?.toString().orEmpty()

        val detailTemplate = dialogBinding.detailTemplateInput.text?.toString().orEmpty()
        val episodeTemplate = dialogBinding.episodeTemplateInput.text?.toString().orEmpty()

        dialogBinding.nameInputLayout.error = null
        dialogBinding.baseUrlInputLayout.error = null
        dialogBinding.searchTemplateInputLayout.error = null
        dialogBinding.detailTemplateInputLayout.error = null
        dialogBinding.episodeTemplateInputLayout.error = null

        var valid = true

        if (name.isEmpty()) {
            dialogBinding.nameInputLayout.error = getString(R.string.error_name_required)
            valid = false
        }

        if (!SourceResolver.isValidBaseUrl(baseUrl)) {
            dialogBinding.baseUrlInputLayout.error = getString(R.string.error_base_url_invalid)
            valid = false
        }

        if (!SourceResolver.isTemplateValid(rawTemplate)) {
            dialogBinding.searchTemplateInputLayout.error =
                getString(R.string.source_template_missing_placeholder)
            valid = false
        }

        if (!SourceResolver.isOptionalTemplateValid(detailTemplate)) {
            dialogBinding.detailTemplateInputLayout.error =
                getString(R.string.source_optional_template_missing_placeholder)
            valid = false
        }
        if (!SourceResolver.isOptionalTemplateValid(episodeTemplate)) {
            dialogBinding.episodeTemplateInputLayout.error =
                getString(R.string.source_optional_template_missing_placeholder)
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
                try {
                    storage.delete(source.id)
                    taxonomyStorage.clearSource(source.id)
                    refreshSources()
                } catch (e: Exception) {
                    Log.e(TAG, "No se pudo eliminar la fuente", e)
                    CrashLog.recordCaught(this, e)
                    Toast.makeText(this, R.string.source_save_error, Toast.LENGTH_LONG).show()
                }
            }
            .create()
        dialog.setOnDismissListener {
            if (deleteDialog === dialog) deleteDialog = null
        }
        deleteDialog = dialog
        dialog.show()
        runCatching { dialog.animateIn() }
    }

    private fun showCrashLogDialog() {
        val trace = CrashLog.getLast(this)
        if (trace.isNullOrBlank()) {
            Toast.makeText(this, R.string.crash_none, Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.crash_title)
            .setMessage(trace)
            .setPositiveButton(R.string.crash_close, null)
            .setNeutralButton(R.string.crash_copy) { _, _ -> copyCrashLog(trace) }
            .setNegativeButton(R.string.crash_clear) { _, _ ->
                CrashLog.clear(this)
                Toast.makeText(this, R.string.crash_clear_done, Toast.LENGTH_SHORT).show()
            }
            .create()
        dialog.show()
        runCatching { dialog.animateIn() }
    }

    private fun copyCrashLog(trace: String) {
        runCatching {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(
                ClipData.newPlainText(getString(R.string.crash_title), trace),
            )
            Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            Log.w(TAG, "No se pudo copiar el stacktrace: ${error.message}")
        }
    }

    private companion object {
        const val TAG = "MainActivity"
    }
}
