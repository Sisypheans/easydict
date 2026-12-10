package com.easydict.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.easydict.R
import com.easydict.data.DictItem
import com.easydict.databinding.ItemDictBinding

class DictAdapter(
    private val onToggle: (DictItem, Boolean) -> Unit,
    private val onClick: (DictItem) -> Unit,
    private val onLongClick: (DictItem) -> Unit,
    private val onDragStart: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<DictAdapter.Holder>() {

    private val items = ArrayList<DictItem>()

    inner class Holder(val binding: ItemDictBinding) : RecyclerView.ViewHolder(binding.root)

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<DictItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    /** 拖动时交换位置；返回 true 让 ItemTouchHelper 接管动画。 */
    fun move(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices || from == to) return false
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
        return true
    }

    fun currentItems(): List<DictItem> = items.toList()

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemDictBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.titleText.text = item.title
        holder.binding.metaText.text = buildString {
            append(Ui.formatSize(item.sizeBytes)).append(" · ").append(item.name)
            if (item.hasResources) {
                append(" · ").append(holder.itemView.context.getString(R.string.dict_has_resource))
            }
        }
        holder.binding.enableSwitch.setOnCheckedChangeListener(null)
        holder.binding.enableSwitch.isChecked = item.enabled
        holder.binding.enableSwitch.setOnCheckedChangeListener { _, checked ->
            onToggle(item, checked)
        }
        holder.binding.root.setOnClickListener { onClick(item) }
        holder.binding.root.setOnLongClickListener {
            onLongClick(item)
            true
        }
        holder.binding.dragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onDragStart(holder)
            }
            false
        }
    }
}
