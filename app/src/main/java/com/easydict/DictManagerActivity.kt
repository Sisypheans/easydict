package com.easydict

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.easydict.data.DictItem
import com.easydict.data.DictionaryManager
import com.easydict.databinding.ActivityDictManagerBinding
import com.easydict.databinding.DialogOnlineImportBinding
import com.easydict.net.DictUploadServer
import com.easydict.ui.DictAdapter
import com.easydict.ui.Ui
import java.io.File
import java.util.concurrent.Executors

class DictManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDictManagerBinding
    private lateinit var manager: DictionaryManager
    private lateinit var adapter: DictAdapter
    private lateinit var itemTouchHelper: ItemTouchHelper

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var items: List<DictItem> = emptyList()
    private var uploadServer: DictUploadServer? = null
    private var onlineDialog: AlertDialog? = null
    private var onlineBinding: DialogOnlineImportBinding? = null
    private data class ImportSummary(val success: Int, val errors: List<String>)

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val uris = LinkedHashSet<Uri>()
            data.clipData?.let { clip ->
                for (index in 0 until clip.itemCount) uris.add(clip.getItemAt(index).uri)
            }
            data.data?.let { uris.add(it) }
            if (uris.isNotEmpty()) importFiles(uris.toList())
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDictManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        manager = DictionaryManager.get(this)
        adapter = DictAdapter(
            onToggle = { item, enabled ->
                manager.setEnabled(item.id, enabled)
                items = items.map { if (it.id == item.id) it.copy(enabled = enabled) else it }
                adapter.submit(items)
            },
            onClick = { item -> showDetails(item) },
            onLongClick = { item -> confirmDelete(item) },
            onDragStart = { holder -> itemTouchHelper.startDrag(holder) }
        )
        binding.dictList.layoutManager = LinearLayoutManager(this)
        binding.dictList.adapter = adapter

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
                items = adapter.currentItems()
                manager.saveOrder(items.map { it.id })
            }
        })
        itemTouchHelper.attachToRecyclerView(binding.dictList)

        binding.backButton.setOnClickListener { finish() }
        binding.importAction.setOnClickListener { showImportChoice() }

        loadDictionaries()
    }

    override fun onDestroy() {
        onlineDialog?.dismiss()
        stopOnlineImport()
        io.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun loadDictionaries() {
        io.execute {
            val list = manager.list()
            main.post {
                items = list
                adapter.submit(list)
                binding.emptyContainer.visibility =
                    if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                binding.dictList.visibility =
                    if (list.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
    }

    private fun showImportChoice() {
        val options = arrayOf(getString(R.string.import_local), getString(R.string.import_online))
        AlertDialog.Builder(this)
            .setTitle(R.string.import_dict)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickLocalFiles()
                    else -> startOnlineImport()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun pickLocalFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            // 持久化读权限：应用重启后仍能直接读取原文件
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        runCatching { importLauncher.launch(intent) }
    }

    // ---------- 在线导入 ----------

    private fun startOnlineImport() {
        stopOnlineImport()
        val server = DictUploadServer(this) { file ->
            main.post { if (!isFinishing && !isDestroyed) onUploaded(file) }
        }
        if (!server.start()) {
            Toast.makeText(this, R.string.online_import_start_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val urls = server.urls()
        if (urls.isEmpty()) {
            server.stop()
            Toast.makeText(this, R.string.online_import_no_network, Toast.LENGTH_LONG).show()
            return
        }
        uploadServer = server
        val view = DialogOnlineImportBinding.inflate(layoutInflater)
        view.urlText.text = urls.joinToString("\n")
        view.statusText.text = getString(R.string.online_import_waiting_upload)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.online_import_title)
            .setView(view.root)
            .setPositiveButton(R.string.close) { _, _ -> }
            .setOnDismissListener { stopOnlineImport() }
            .create()
        onlineDialog = dialog
        onlineBinding = view
        dialog.show()
    }

    private fun stopOnlineImport() {
        uploadServer?.stop()
        uploadServer = null
        onlineDialog = null
        onlineBinding = null
    }

    /** 浏览器上传完成：保存的文件已落到私有目录，逐个走原导入逻辑。 */
    private fun onUploaded(file: File) {
        val dialog = onlineDialog ?: return
        val view = onlineBinding ?: return
        io.execute {
            val summary = importBatch(listOf(Uri.fromFile(file))) { message ->
                main.post { if (onlineDialog === dialog) view.statusText.text = message }
            }
            main.post {
                loadDictionaries()
                if (onlineDialog !== dialog) return@post
                view.statusText.text = if (summary.errors.isEmpty()) {
                    getString(R.string.online_import_imported, file.name)
                } else {
                    getString(R.string.online_import_import_failed, summary.errors.first())
                }
            }
        }
    }

    // ---------- 本地导入 ----------

    private fun importFiles(uris: List<Uri>) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.import_dict)
            .setMessage(R.string.dict_importing_short)
            .setCancelable(false)
            .create()
        dialog.show()

        io.execute {
            val summary = importBatch(uris) { message ->
                main.post { dialog.setMessage(message) }
            }
            main.post {
                dialog.dismiss()
                loadDictionaries()
                val message = when {
                    summary.errors.isEmpty() -> getString(R.string.dict_import_done, summary.success)
                    summary.success == 0 ->
                        getString(R.string.dict_import_all_failed, summary.errors.first())
                    else ->
                        getString(R.string.dict_import_partial, summary.success, summary.errors.first())
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 在后台线程按 mdx → mdd → css/js 顺序导入；onMessage 在调用线程回调当前进度。 */
    private fun importBatch(uris: List<Uri>, onMessage: (String) -> Unit): ImportSummary {
        var success = 0
        val errors = ArrayList<String>()
        val named = uris.map { it to (displayName(it) ?: it.lastPathSegment) }
        // 先导入 mdx，再导入 mdd / css / js，保证资源与样式能和刚导入的词库配对
        val styles = named.filter { (_, name) -> isCss(name) }
        val scripts = named.filter { (_, name) -> isJs(name) }
        val resources = named.filter { (_, name) -> isMdd(name) }
        val dictionaries = named.filterNot { (_, name) ->
            isMdd(name) || isCss(name) || isJs(name)
        }
        for ((uri, name) in dictionaries + resources + styles + scripts) {
            val resource = isMdd(name)
            val style = isCss(name)
            val script = isJs(name)
            onMessage(
                getString(
                    R.string.dict_importing,
                    name ?: when {
                        resource -> "MDD"
                        style -> "CSS"
                        script -> "JS"
                        else -> "MDX"
                    }
                )
            )
            try {
                val id = manager.importDocument(uri)
                success++
                onMessage(
                    getString(
                        when {
                            resource -> R.string.dict_resource_imported
                            style -> R.string.dict_css_imported
                            script -> R.string.dict_js_imported
                            else -> R.string.dict_imported_item
                        },
                        id
                    )
                )
            } catch (e: Exception) {
                errors.add(
                    (name ?: uri.lastPathSegment ?: getString(R.string.file_word)) + "：" +
                        (e.message ?: getString(R.string.import_failed))
                )
            }
        }
        return ImportSummary(success, errors)
    }

    private fun isMdd(name: String?): Boolean = name?.endsWith(".mdd", ignoreCase = true) == true

    private fun isCss(name: String?): Boolean = name?.endsWith(".css", ignoreCase = true) == true

    private fun isJs(name: String?): Boolean = name?.endsWith(".js", ignoreCase = true) == true

    private fun displayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun showDetails(item: DictItem) {
        io.execute {
            val stats = manager.stats(item)
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (stats == null) {
                    Toast.makeText(this, R.string.dict_detail_failed, Toast.LENGTH_SHORT).show()
                    return@post
                }
                val body = getString(
                    R.string.dict_detail_body,
                    stats.title,
                    stats.name,
                    Ui.formatSize(stats.sizeBytes),
                    stats.format.ifBlank { "-" },
                    stats.entryCount,
                    if (stats.resourceCount > 0) {
                        getString(R.string.dict_resource_count, stats.resourceCount)
                    } else {
                        getString(R.string.dict_none)
                    },
                    getString(if (stats.enabled) R.string.enabled_on else R.string.enabled_off),
                    stats.uri
                )
                AlertDialog.Builder(this)
                    .setTitle(R.string.dict_detail_title)
                    .setMessage(body)
                    .setPositiveButton(R.string.confirm, null)
                    .show()
            }
        }
    }

    private fun confirmDelete(item: DictItem) {
        val uploaded = manager.isUploadedFile(item)
        AlertDialog.Builder(this)
            .setTitle(R.string.dict_delete_title)
            .setMessage(
                getString(
                    if (uploaded) R.string.dict_delete_message_uploaded
                    else R.string.dict_delete_message,
                    item.title
                )
            )
            .setPositiveButton(R.string.confirm) { _, _ ->
                manager.delete(item)
                loadDictionaries()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
