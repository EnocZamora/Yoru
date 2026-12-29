package com.zeki.yoru.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.core.Source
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

        fun bind(source: Source) {
            binding.sourceName.text = source.name
            binding.sourceBaseUrl.text = source.baseUrl

            binding.sourceEnabledSwitch.setOnCheckedChangeListener(null)
            binding.sourceEnabledSwitch.isChecked = source.enabled
            binding.sourceEnabledSwitch.setOnCheckedChangeListener { _, _ ->
                onToggle(source)
            }

            binding.root.setOnClickListener { onEdit(source) }
            binding.searchSourceButton.setOnClickListener { onSearch(source) }
            binding.deleteSourceButton.setOnClickListener { onDelete(source) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Source>() {
        override fun areItemsTheSame(oldItem: Source, newItem: Source): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: Source, newItem: Source): Boolean =
            oldItem == newItem
    }
}
