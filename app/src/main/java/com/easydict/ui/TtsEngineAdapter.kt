package com.easydict.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.easydict.R
import com.easydict.databinding.ItemTtsEngineBinding

/** 发音设置页的引擎行：标题、说明、启用开关与拖动把手。 */
data class TtsEngineItem(
    val id: String,
    val title: String,
    val meta: String,
    val enabled: Boolean,
    val selected: Boolean
)

class TtsEngineAdapter(
    private val onToggle: (TtsEngineItem, Boolean) -> Unit,
    private val onSelect: (TtsEngineItem) -> Unit,
    private val onDragStart: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<TtsEngineAdapter.Holder>() {

    private val items = ArrayList<TtsEngineItem>()

    inner class Holder(val binding: ItemTtsEngineBinding) : RecyclerView.ViewHolder(binding.root)

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<TtsEngineItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun move(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices || from == to) return false
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
        return true
    }

    fun currentItems(): List<TtsEngineItem> = items.toList()

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemTtsEngineBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.titleText.text = item.title
        holder.binding.metaText.text = item.meta
        holder.binding.enableSwitch.setOnCheckedChangeListener(null)
        holder.binding.enableSwitch.isChecked = item.enabled
        holder.binding.enableSwitch.setOnCheckedChangeListener { _, checked ->
            onToggle(item, checked)
        }
        holder.binding.root.setOnClickListener { onSelect(item) }
        holder.binding.dragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onDragStart(holder)
            }
            false
        }
        // 选中的引擎用浅色背景标出，替代单选按钮
        holder.itemView.setBackgroundColor(
            if (item.selected) {
                ContextCompat.getColor(holder.itemView.context, R.color.accent_soft)
            } else {
                Color.TRANSPARENT
            }
        )
    }
}
