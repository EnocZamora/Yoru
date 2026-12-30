package com.zeki.yoru.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
import com.zeki.yoru.core.Source
import com.zeki.yoru.core.SourceHealthStatus
import com.zeki.yoru.core.YoruTheme
import com.zeki.yoru.databinding.ItemSourceBinding

class SourceAdapter(
    private val onEdit: (Source) -> Unit,
    private val onToggle: (Source) -> Unit,
    private val onDelete: (Source) -> Unit,
    private val onSearch: (Source) -> Unit,
) : ListAdapter<Source, SourceAdapter.SourceViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceViewHolder {
        val binding = ItemSourceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return SourceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SourceViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SourceViewHolder(
        private val binding: ItemSourceBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundSource: Source? = null
        private var bindingEnabled = false

        init {
            binding.root.setOnClickListener { boundSource?.let(onEdit) }
            binding.sourceEnabledSwitch.setOnCheckedChangeListener { _, _ ->
                if (!bindingEnabled) boundSource?.let(onToggle)
            }
            binding.searchSourceButton.setOnClickListener { boundSource?.let(onSearch) }
            binding.deleteSourceButton.setOnClickListener { boundSource?.let(onDelete) }
        }

        fun bind(source: Source) {
            boundSource = source
            binding.sourceName.text = source.name
            binding.sourceBaseUrl.text = source.baseUrl

            bindingEnabled = true
            binding.sourceEnabledSwitch.isChecked = source.enabled
            bindingEnabled = false

            val context = binding.root.context
            val palette = YoruTheme.palette(context)
            val status = source.healthStatus
            val label = context.getString(
                when (status) {
                    SourceHealthStatus.UNTESTED -> R.string.source_health_untested
                    SourceHealthStatus.GREEN -> R.string.source_health_green
                    SourceHealthStatus.AMBER -> R.string.source_health_amber
                    SourceHealthStatus.RED -> R.string.source_health_red
                },
            )
            val detail = source.healthReason.ifBlank {
                if (status == SourceHealthStatus.UNTESTED) {
                    context.getString(R.string.source_health_never_checked)
                } else {
                    context.getString(R.string.source_health_unknown)
                }
            }
            binding.sourceHealth.text = context.getString(
                R.string.source_health_line_format,
                label,
                detail,
            )
            val healthColor = YoruTheme.healthColor(palette, status)
            binding.sourceHealthDot.backgroundTintList = ColorStateList.valueOf(healthColor)
            binding.sourceHealth.setTextColor(healthColor)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Source>() {
        override fun areItemsTheSame(oldItem: Source, newItem: Source): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Source, newItem: Source): Boolean =
            oldItem == newItem
    }
}
