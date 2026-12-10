package com.easydict.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.easydict.R
import com.easydict.data.WordRecord
import com.easydict.databinding.ItemWordBinding

class WordAdapter(
    private val onClick: (WordRecord) -> Unit,
    private val onAction: (WordRecord) -> Unit
) : ListAdapter<WordRecord, WordAdapter.Holder>(Diff) {

    enum class Mode { HISTORY, FAVORITE }

    var mode: Mode = Mode.HISTORY
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    object Diff : DiffUtil.ItemCallback<WordRecord>() {
        override fun areItemsTheSame(oldItem: WordRecord, newItem: WordRecord) =
            oldItem.word.equals(newItem.word, ignoreCase = true)

        override fun areContentsTheSame(oldItem: WordRecord, newItem: WordRecord) =
            oldItem == newItem
    }

    inner class Holder(val binding: ItemWordBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemWordBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    @SuppressLint("SetTextI18n")
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        holder.binding.wordText.text = item.word
        val count = context.getString(R.string.queried_times, item.count)
        holder.binding.metaText.text = "$count · ${Ui.relativeTime(context, item.time)}"
        holder.binding.root.setOnClickListener { onClick(item) }

        if (mode == Mode.FAVORITE) {
            holder.binding.actionButton.setImageResource(R.drawable.ic_star_filled)
            holder.binding.actionButton.imageTintList =
                ContextCompat.getColorStateList(context, R.color.accent)
            holder.binding.actionButton.contentDescription = context.getString(R.string.unfavorite)
        } else {
            holder.binding.actionButton.setImageResource(R.drawable.ic_close)
            holder.binding.actionButton.imageTintList =
                ContextCompat.getColorStateList(context, R.color.hint)
            holder.binding.actionButton.contentDescription = null
        }
        holder.binding.actionButton.setOnClickListener { onAction(item) }
    }
}
