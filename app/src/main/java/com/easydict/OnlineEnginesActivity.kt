package com.easydict

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.easydict.data.OnlineEngine
import com.easydict.data.OnlineEngines
import com.easydict.databinding.ActivityOnlineEnginesBinding
import com.easydict.ui.OnlineEngineAdapter

/**
 * 在线翻译引擎列表：启用开关、拖动排序、长按删除，点击进入该引擎的设置页。
 */
class OnlineEnginesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnlineEnginesBinding
    private lateinit var adapter: OnlineEngineAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnlineEnginesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = OnlineEngineAdapter(
            onToggle = { engine, enabled ->
                OnlineEngines.setEnabled(this, engine.id, enabled)
                loadEngines()
            },
            onClick = { engine ->
                startActivity(
                    Intent(this, OnlineEngineSettingsActivity::class.java)
                        .putExtra(OnlineEngineSettingsActivity.EXTRA_ID, engine.id)
                )
            },
            onLongClick = { engine -> confirmDelete(engine) },
            onDragStart = { holder -> itemTouchHelper.startDrag(holder) }
        )
        binding.engineList.layoutManager = LinearLayoutManager(this)
        binding.engineList.adapter = adapter

        itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun isLongPressDragEnabled() = false

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                return adapter.move(from, to)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                // 保存后的顺序同时决定在线翻译的调用顺序
                OnlineEngines.save(this@OnlineEnginesActivity, adapter.currentItems())
            }
        })
        itemTouchHelper.attachToRecyclerView(binding.engineList)

        binding.backButton.setOnClickListener { finish() }
        binding.addAction.setOnClickListener { showAddEngineDialog() }
        loadEngines()
    }

    override fun onResume() {
        super.onResume()
        loadEngines()
    }

    private fun loadEngines() {
        val engines = OnlineEngines.list(this)
        adapter.submit(engines)
        binding.emptyContainer.visibility = if (engines.isEmpty()) View.VISIBLE else View.GONE
        binding.engineList.visibility = if (engines.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showAddEngineDialog() {
        val existing = OnlineEngines.list(this).map { it.id }.toSet()
        val addable = listOf(
            OnlineEngines.ID_INDEX to "Index-Translate",
            OnlineEngines.ID_DEEPSEEK to "DeepSeek"
        ).filterNot { it.first in existing }
        if (addable.isEmpty()) return
        if (addable.size == 1) {
            OnlineEngines.addDefault(this, addable.first().first)
            loadEngines()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.online_engine_add)
            .setItems(addable.map { it.second }.toTypedArray()) { _, which ->
                OnlineEngines.addDefault(this, addable[which].first)
                loadEngines()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(engine: OnlineEngine) {
        AlertDialog.Builder(this)
            .setTitle(R.string.online_engine_delete_title)
            .setMessage(getString(R.string.online_engine_delete_message, engine.name))
            .setPositiveButton(R.string.confirm) { _, _ ->
                OnlineEngines.remove(this, engine.id)
                loadEngines()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
