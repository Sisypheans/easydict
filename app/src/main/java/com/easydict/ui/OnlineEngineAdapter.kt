package com.easydict.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.easydict.data.OnlineEngine
import com.easydict.databinding.ItemOnlineEngineBinding

class OnlineEngineAdapter(
    private val onToggle: (OnlineEngine, Boolean) -> Unit,
    private val onClick: (OnlineEngine) -> Unit,
    private val onLongClick: (OnlineEngine) -> Unit,
    private val onDragStart: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<OnlineEngineAdapter.Holder>() {

    private val items = ArrayList<OnlineEngine>()

    inner class Holder(val binding: ItemOnlineEngineBinding) : RecyclerView.ViewHolder(binding.root)

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<OnlineEngine>) {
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

    fun currentItems(): List<OnlineEngine> = items.toList()

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemOnlineEngineBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.binding.titleText.text = item.name
        holder.binding.metaText.text = item.model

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
