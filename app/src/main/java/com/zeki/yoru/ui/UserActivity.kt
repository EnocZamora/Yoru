package com.zeki.yoru.ui

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.DataSaverMode
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.ThemeId
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityUserBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Pantalla de Cuenta. Deliberadamente no instancia adaptadores ni carga
 * portadas al abrir: cada apartado abre su propio módulo bajo demanda.
 */
class UserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserBinding
    private lateinit var sourceStorage: SourceStorage
    private var appliedThemeSignature: String = ""
    private var refreshJob: Job? = null
    private val themeListener = AppSettings.ThemeChangeListener {
        if (::binding.isInitialized && AppSettings.themeSignature(this) != appliedThemeSignature) {
            binding.root.post { if (!isFinishing && !isDestroyed) recreate() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        YoruTheme.prepare(this)
        appliedThemeSignature = AppSettings.themeSignature(this)
        super.onCreate(savedInstanceState)
        sourceStorage = SourceStorage(this)
        binding = ActivityUserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        YoruTheme.applySystemBars(this, YoruTheme.palette(this).background)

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

        binding.moduleFavorites.setOnClickListener {
            openSection(AccountSection.FAVORITES)
        }
        binding.moduleWatchLater.setOnClickListener {
            openSection(AccountSection.WATCH_LATER)
        }
        binding.moduleCompleted.setOnClickListener {
            openSection(AccountSection.COMPLETED)
        }
        binding.moduleViewingHistory.setOnClickListener {
            openSection(AccountSection.VIEWING_HISTORY)
        }
        binding.moduleWatched.setOnClickListener {
            openSection(AccountSection.WATCHED)
        }
        binding.moduleSearchHistory.setOnClickListener {
            openSection(AccountSection.SEARCH_HISTORY)
        }

        setupAppearance()
        setupDataSaverSelector()
        setupWebViewStrict()
        setupCacheSection()
        setupTemplatesSection()
        setupDiagnosticSection()
        updateNetworkStatus()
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
        refreshJob?.cancel()
        refreshJob = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateNetworkStatus()
        refreshHeavyInfo()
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
        refreshJob?.cancel()
        if (::binding.isInitialized) {
            binding.dataSaverGroup.setOnCheckedChangeListener(null)
            binding.webViewStrictSwitch.setOnCheckedChangeListener(null)
        }
        super.onDestroy()
    }

    private fun refreshHeavyInfo() {
        if (!::binding.isInitialized) return
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            try {
                updateCacheStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo leer la caché: ${e.message}")
            }
            try {
                updateTemplatesSummary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo leer las plantillas: ${e.message}")
            }
            updateDiagnostic()
            val version = try {
                withContext(Dispatchers.IO) { appVersionName() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo obtener la versión: ${e.message}")
                "1.0.0"
            }
            if (::binding.isInitialized && !isFinishing && !isDestroyed) {
                binding.aboutVersion.text = getString(R.string.about_version, version)
            }
        }
    }

    private fun setupAppearance() {
        val current = AppSettings.getThemeId(this)
        applyThemeSelection(current)
        binding.themeCardJade.setOnClickListener { selectTheme(ThemeId.JADE) }
        binding.themeCardEmber.setOnClickListener { selectTheme(ThemeId.EMBER) }
        binding.themeCardPapel.setOnClickListener { selectTheme(ThemeId.PAPEL) }
        binding.themeCardNeutral.setOnClickListener { selectTheme(ThemeId.NEUTRAL) }
    }

    private fun selectTheme(themeId: ThemeId) {
        applyThemeSelection(themeId)
        AppSettings.setThemeId(this, themeId)
    }

    private fun applyThemeSelection(themeId: ThemeId) {
        binding.themeCardJade.isSelected = themeId == ThemeId.JADE
        binding.themeCardEmber.isSelected = themeId == ThemeId.EMBER
        binding.themeCardPapel.isSelected = themeId == ThemeId.PAPEL
        binding.themeCardNeutral.isSelected = themeId == ThemeId.NEUTRAL
        binding.themeCheckJade.isVisible = themeId == ThemeId.JADE
        binding.themeCheckEmber.isVisible = themeId == ThemeId.EMBER
        binding.themeCheckPapel.isVisible = themeId == ThemeId.PAPEL
        binding.themeCheckNeutral.isVisible = themeId == ThemeId.NEUTRAL
    }

    private fun setupWebViewStrict() {
        binding.webViewStrictSwitch.isChecked = AppSettings.isWebViewStrict(this)
        binding.webViewStrictSwitch.setOnCheckedChangeListener { _, checked ->
            AppSettings.setWebViewStrict(this, checked)
        }
    }

    private fun setupCacheSection() {
        binding.clearCoverCacheButton.setOnClickListener {
            val button = binding.clearCoverCacheButton
            if (!button.isEnabled) return@setOnClickListener
            button.isEnabled = false
            lifecycleScope.launch {
                try {
                    CoverLoader.clearCache(this@UserActivity)
                    updateCacheStats()
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@UserActivity, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "No se pudo vaciar la caché: ${e.message}")
                } finally {
                    if (::binding.isInitialized) binding.clearCoverCacheButton.isEnabled = true
                }
            }
        }
    }

    private suspend fun updateCacheStats() {
        val stats = CoverLoader.cacheStats(this)
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        val memoryMb = String.format(Locale.US, "%.1f", stats.memoryBytes / (1024f * 1024f))
        val diskMb = String.format(Locale.US, "%.1f", stats.diskBytes / (1024f * 1024f))
        binding.coverCacheStats.text = getString(
            R.string.cache_stats_format,
            memoryMb,
            diskMb,
            stats.diskFiles,
        )
    }

    private fun setupTemplatesSection() {
        binding.resetTemplatesButton.setOnClickListener {
            val button = binding.resetTemplatesButton
            if (!button.isEnabled) return@setOnClickListener
            button.isEnabled = false
            lifecycleScope.launch {
                try {
                    val changed = withContext(Dispatchers.IO) {
                        sourceStorage.clearOptionalTemplates()
                    }
                    updateTemplatesSummary()
                    val message = if (changed > 0) {
                        getString(R.string.templates_reset_done, changed)
                    } else {
                        getString(R.string.templates_reset_none)
                    }
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@UserActivity, message, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "No se pudieron limpiar las plantillas: ${e.message}")
                } finally {
                    if (::binding.isInitialized) binding.resetTemplatesButton.isEnabled = true
                }
            }
        }
    }

    private suspend fun updateTemplatesSummary() {
        val (total, withDetail, withEpisode) = withContext(Dispatchers.IO) {
            val sources = sourceStorage.getSources()
            Triple(
                sources.size,
                sources.count { it.extractorConfig.detailTemplate.isNotBlank() },
                sources.count { it.extractorConfig.episodeTemplate.isNotBlank() },
            )
        }
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        binding.templatesSummary.text = getString(
            R.string.templates_summary_format,
            total,
            withDetail,
            withEpisode,
        )
    }

    private fun setupDiagnosticSection() {
        updateDiagnostic()
        binding.clearDiagnosticButton.setOnClickListener {
            AppSettings.clearLastDiagnostic(this)
            updateDiagnostic()
        }
    }

    private fun updateDiagnostic() {
        if (!::binding.isInitialized) return
        val reason = AppSettings.getLastDiagnostic(this)
        binding.lastDiagnosticText.text = reason.ifBlank { getString(R.string.diagnostic_none) }
    }

    private fun openSection(section: AccountSection) {
        startActivity(AccountSectionActivity.newIntent(this, section))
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
