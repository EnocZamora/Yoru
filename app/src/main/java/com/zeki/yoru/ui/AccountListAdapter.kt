package com.zeki.yoru.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zeki.yoru.R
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

        fun bind(item: AccountItem, scope: CoroutineScope) {
            binding.accountTitle.text = item.title
            setOptionalText(binding.accountSubtitle, item.subtitle)
            setOptionalText(binding.accountMeta, item.meta)
            bindBadge(item)

            if (item.coverUrl.isNullOrBlank()) {
                CoverLoader.cancel(binding.accountCover)
                binding.accountCover.visibility = View.GONE
            } else {
                binding.accountCover.visibility = View.VISIBLE
                CoverLoader.load(
                    context = binding.root.context,
                    imageView = binding.accountCover,
                    url = item.coverUrl,
                    referer = item.referer,
                    scope = scope,
                )
            }

            binding.accountChevron.visibility = if (item.clickable) View.VISIBLE else View.GONE
            if (item.clickable && item.onClick != null) {
                binding.root.setOnClickListener { item.onClick.invoke() }
                binding.root.isClickable = true
                binding.root.isFocusable = true
            } else {
                binding.root.setOnClickListener(null)
                binding.root.isClickable = false
                binding.root.isFocusable = false
            }
        }

        private fun bindBadge(item: AccountItem) {
            val badge = item.badge
            if (badge.isNullOrBlank()) {
                binding.accountBadge.visibility = View.GONE
                return
            }
            val context = binding.root.context
            binding.accountBadge.text = badge
            binding.accountBadge.visibility = View.VISIBLE
            if (item.badgeEmphasized) {
                binding.accountBadge.setBackgroundResource(R.drawable.bg_badge_solid)
                binding.accountBadge.setTextColor(
                    ContextCompat.getColor(context, R.color.yoru_bg),
                )
            } else {
                binding.accountBadge.setBackgroundResource(R.drawable.bg_badge_outline)
                binding.accountBadge.setTextColor(
                    ContextCompat.getColor(context, R.color.yoru_text_secondary),
                )
            }
        }

        fun cancelCover() {
            CoverLoader.cancel(binding.accountCover)
        }

        private fun setOptionalText(view: TextView, text: String?) {
            if (text.isNullOrBlank()) {
                view.visibility = View.GONE
            } else {
                view.text = text
                view.visibility = View.VISIBLE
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
