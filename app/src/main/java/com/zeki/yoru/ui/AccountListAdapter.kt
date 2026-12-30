package com.zeki.yoru.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.core.CoverLoader
import com.zeki.yoru.databinding.ItemAccountEntryBinding
import kotlinx.coroutines.CoroutineScope

data class AccountItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val meta: String? = null,
    val badge: String? = null,
    val badgeEmphasized: Boolean = false,
    val coverUrl: String? = null,
    val referer: String? = null,
    val clickable: Boolean = true,
    val onClick: (() -> Unit)? = null,
)

class AccountListAdapter(
    private val scope: CoroutineScope,
) : ListAdapter<AccountItem, AccountListAdapter.ViewHolder>(DiffCallback) {

    private val activeHolders = mutableSetOf<ViewHolder>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemAccountEntryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        activeHolders.add(holder)
        holder.bind(getItem(position), scope)
    }

    override fun onViewDetachedFromWindow(holder: ViewHolder) {
        super.onViewDetachedFromWindow(holder)
        activeHolders.remove(holder)
        holder.cancelCover()
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        activeHolders.remove(holder)
        holder.cancelCover()
    }

    /** Cancela todas las cargas de portada pendientes al salir del módulo. */
    fun cancelAllCovers() {
        activeHolders.toList().forEach { it.cancelCover() }
    }

    fun release() {
        cancelAllCovers()
        activeHolders.clear()
    }

    class ViewHolder(
        private val binding: ItemAccountEntryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundItem: AccountItem? = null

        init {
            binding.root.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                if (item.clickable) item.onClick?.invoke()
            }
        }

        fun bind(item: AccountItem, scope: CoroutineScope) {
            boundItem = item
            if (binding.accountTitle.text.toString() != item.title) {
                binding.accountTitle.text = item.title
            }
            setOptionalText(binding.accountSubtitle, item.subtitle)
            setOptionalText(binding.accountMeta, item.meta)
            bindBadge(item)

            if (item.coverUrl.isNullOrBlank()) {
                CoverLoader.cancel(binding.accountCover)
            } else {
                CoverLoader.load(
                    context = binding.root.context,
                    imageView = binding.accountCover,
                    url = item.coverUrl,
                    referer = item.referer,
                    scope = scope,
                )
            }

            binding.accountChevron.alpha = if (item.clickable) 1f else 0f
            val clickable = item.clickable && item.onClick != null
            if (binding.root.isClickable != clickable) binding.root.isClickable = clickable
            if (binding.root.isFocusable != clickable) binding.root.isFocusable = clickable
        }

        private fun bindBadge(item: AccountItem) {
            val badge = item.badge?.takeIf { it.isNotBlank() }
            if (badge == null) {
                if (binding.accountBadge.visibility != View.GONE) {
                    binding.accountBadge.visibility = View.GONE
                }
                return
            }
            if (binding.accountBadge.text.toString() != badge) {
                binding.accountBadge.text = badge
            }
            if (binding.accountBadge.isSelected != item.badgeEmphasized) {
                binding.accountBadge.isSelected = item.badgeEmphasized
            }
            if (binding.accountBadge.visibility != View.VISIBLE) {
                binding.accountBadge.visibility = View.VISIBLE
            }
        }

        fun cancelCover() {
            CoverLoader.cancel(binding.accountCover)
        }

        private fun setOptionalText(view: TextView, text: String?) {
            val normalized = text?.takeIf { it.isNotBlank() }
            if (normalized == null) {
                if (view.visibility != View.GONE) view.visibility = View.GONE
            } else {
                if (view.text.toString() != normalized) view.text = normalized
                if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<AccountItem>() {
        override fun areItemsTheSame(oldItem: AccountItem, newItem: AccountItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: AccountItem, newItem: AccountItem): Boolean =
            oldItem == newItem
    }
}
