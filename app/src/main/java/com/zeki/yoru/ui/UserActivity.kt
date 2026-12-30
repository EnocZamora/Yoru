package com.zeki.yoru.ui

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.zeki.yoru.R
import com.zeki.yoru.core.AppSettings
import com.zeki.yoru.core.DataSaverMode
import com.zeki.yoru.databinding.ActivityUserBinding

/**
 * Pantalla de Cuenta. Deliberadamente no instancia adaptadores ni carga
 * portadas al abrir: cada apartado abre su propio módulo bajo demanda.
 */
class UserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        setupDataSaverSelector()
        binding.aboutVersion.text = getString(R.string.about_version, appVersionName())
        updateNetworkStatus()
    }

    override fun onResume() {
        super.onResume()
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
