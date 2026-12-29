package com.zeki.yoru.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.core.LibraryEntry
import com.zeki.yoru.databinding.ItemLibraryBinding
import kotlinx.coroutines.CoroutineScope

class LibraryAdapter(
    private val scope: CoroutineScope,
    private val onClick: (LibraryEntry) -> Unit,
) : ListAdapter<LibraryEntry, LibraryAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemLibraryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), scope, onClick)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelCover()
    }

    class ViewHolder(
        private val binding: ItemLibraryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            entry: LibraryEntry,
            scope: CoroutineScope,
            onClick: (LibraryEntry) -> Unit,
        ) {
            binding.libraryTitle.text = entry.title
            binding.librarySource.text = entry.sourceName
            val badges = buildList {
                if (entry.isFavorite) add(binding.root.context.getString(R.string.library_badge_favorite))
                if (entry.watchLater) {
                    add(binding.root.context.getString(R.string.library_badge_watch_later))
                }
            }.joinToString(" · ")
            if (badges.isBlank()) {
                binding.libraryBadges.visibility = View.GONE
            } else {
                binding.libraryBadges.text = badges
                binding.libraryBadges.visibility = View.VISIBLE
            }

            CoverLoader.load(
                context = binding.root.context,
                imageView = binding.libraryCover,
                url = entry.coverUrl,
                referer = entry.baseUrl,
                scope = scope,
            )
            binding.root.setOnClickListener { onClick(entry) }
        }

        fun cancelCover() {
            CoverLoader.cancel(binding.libraryCover)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<LibraryEntry>() {
        override fun areItemsTheSame(oldItem: LibraryEntry, newItem: LibraryEntry): Boolean =
            oldItem.mediaUrl == newItem.mediaUrl

        override fun areContentsTheSame(oldItem: LibraryEntry, newItem: LibraryEntry): Boolean =
            oldItem == newItem
    }
}
