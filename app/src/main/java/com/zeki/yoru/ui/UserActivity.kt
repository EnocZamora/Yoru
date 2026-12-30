package com.zeki.yoru.ui

import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.DataSaverMode
import com.zeki.yoru.core.SourceStorage
import com.zeki.yoru.core.ThemeAccent
import com.zeki.yoru.core.ThemeMode
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ActivityUserBinding
import java.util.Locale

/**
 * Pantalla de Cuenta. Deliberadamente no instancia adaptadores ni carga
 * portadas al abrir: cada apartado abre su propio módulo bajo demanda.
 */
class UserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserBinding
    private lateinit var sourceStorage: SourceStorage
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
        sourceStorage = SourceStorage(this)
        binding = ActivityUserBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
        binding.aboutVersion.text = getString(R.string.about_version, appVersionName())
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
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateNetworkStatus()
        updateCacheStats()
        updateTemplatesSummary()
        updateDiagnostic()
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
            binding.themeModeGroup.setOnCheckedChangeListener(null)
            binding.accentGroup.setOnCheckedChangeListener(null)
            binding.webViewStrictSwitch.setOnCheckedChangeListener(null)
        }
        super.onDestroy()
    }

    private fun setupAppearance() {
        val modeId = when (AppSettings.getThemeMode(this)) {
            ThemeMode.DARK -> R.id.themeDark
            ThemeMode.LIGHT -> R.id.themeLight
        }
        binding.themeModeGroup.check(modeId)
        binding.themeModeGroup.setOnCheckedChangeListener { _, id ->
            AppSettings.setThemeMode(
                this,
                if (id == R.id.themeLight) ThemeMode.LIGHT else ThemeMode.DARK,
            )
        }

        val accentId = when (AppSettings.getThemeAccent(this)) {
            ThemeAccent.YORU -> R.id.accentYoru
            ThemeAccent.AMBER -> R.id.accentAmber
            ThemeAccent.JADE -> R.id.accentJade
        }
        binding.accentGroup.check(accentId)
        binding.accentGroup.setOnCheckedChangeListener { _, id ->
            AppSettings.setThemeAccent(
                this,
                when (id) {
                    R.id.accentAmber -> ThemeAccent.AMBER
                    R.id.accentJade -> ThemeAccent.JADE
                    else -> ThemeAccent.YORU
                },
            )
        }
    }

    private fun setupWebViewStrict() {
        binding.webViewStrictSwitch.isChecked = AppSettings.isWebViewStrict(this)
        binding.webViewStrictSwitch.setOnCheckedChangeListener { _, checked ->
            AppSettings.setWebViewStrict(this, checked)
        }
    }

    private fun setupCacheSection() {
        updateCacheStats()
        binding.clearCoverCacheButton.setOnClickListener {
            CoverLoader.clearCache(this)
            updateCacheStats()
            Toast.makeText(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateCacheStats() {
        val stats = CoverLoader.cacheStats(this)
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
        updateTemplatesSummary()
        binding.resetTemplatesButton.setOnClickListener {
            val changed = sourceStorage.clearOptionalTemplates()
            updateTemplatesSummary()
            val message = if (changed > 0) {
                getString(R.string.templates_reset_done, changed)
            } else {
                getString(R.string.templates_reset_none)
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateTemplatesSummary() {
        val sources = sourceStorage.getSources()
        val withDetail = sources.count { it.extractorConfig.detailTemplate.isNotBlank() }
        val withEpisode = sources.count { it.extractorConfig.episodeTemplate.isNotBlank() }
        binding.templatesSummary.text = getString(
            R.string.templates_summary_format,
            sources.size,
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
