package com.clearpdf.app.ui.home

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.clearpdf.app.R
import com.clearpdf.app.databinding.ItemRecentDocumentBinding
import com.clearpdf.app.domain.RecentDocument
import java.util.Locale

class RecentDocumentsAdapter(
    private val onOpenClick: (RecentDocument) -> Unit,
    private val onRemoveClick: (RecentDocument) -> Unit
) : ListAdapter<RecentDocument, RecentDocumentsAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecentDocumentBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemRecentDocumentBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(doc: RecentDocument) {
            val ctx = binding.root.context
            binding.tvFileName.text = doc.displayName

            val parts = ArrayList<String>(3)
            if (doc.pageCount > 0) {
                val pageDisplay = (doc.lastPage + 1).coerceIn(1, doc.pageCount)
                parts.add(ctx.getString(R.string.page_of, pageDisplay, doc.pageCount))
            }
            if (doc.fileSizeBytes > 0L) {
                parts.add(formatFileSize(doc.fileSizeBytes))
            }
            if (doc.lastOpenedAt > 0L) {
                val now = System.currentTimeMillis()
                val diff = (now - doc.lastOpenedAt).coerceAtLeast(0L)
                val rel = if (diff < DateUtils.MINUTE_IN_MILLIS) {
                    ctx.getString(R.string.just_now)
                } else {
                    DateUtils.getRelativeTimeSpanString(
                        doc.lastOpenedAt,
                        now,
                        DateUtils.MINUTE_IN_MILLIS,
                        DateUtils.FORMAT_ABBREV_RELATIVE
                    ).toString()
                }
                parts.add(rel)
            }

            binding.tvMeta.text = parts.joinToString(" · ")
            binding.root.setOnClickListener { onOpenClick(doc) }
            binding.btnRemove.setOnClickListener { onRemoveClick(doc) }
        }
    }

    private fun formatFileSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<RecentDocument>() {
        override fun areItemsTheSame(oldItem: RecentDocument, newItem: RecentDocument): Boolean {
            return oldItem.uriString == newItem.uriString
        }

        override fun areContentsTheSame(oldItem: RecentDocument, newItem: RecentDocument): Boolean {
            return oldItem == newItem
        }
    }
}
