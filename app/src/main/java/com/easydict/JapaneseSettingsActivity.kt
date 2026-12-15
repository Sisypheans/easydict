package com.easydict

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.easydict.data.SudachiDicts
import com.easydict.databinding.ActivityJapaneseSettingsBinding
import com.easydict.databinding.ItemSudachiDictBinding
import com.easydict.ui.Ui
import java.util.concurrent.Executors

/**
 * 日语设置：Sudachi 词典的下载、切换、更新、删除与下载源选择。
 *
 * 日语分词与词形还原由 Sudachi 提供；词典不随 APK 打包，按档位按需下载，
 * 各档独立存放并可随时切换当前启用的一档。
 */
class JapaneseSettingsActivity : AppCompatActivity() {

    private enum class Stage { FETCHING, DOWNLOADING, EXTRACTING }

    private lateinit var binding: ActivityJapaneseSettingsBinding
    private val rows = LinkedHashMap<SudachiDicts.Type, ItemSudachiDictBinding>()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var busyType: SudachiDicts.Type? = null
    @Volatile
    private var busyStage: Stage = Stage.FETCHING
    @Volatile
    private var downloaded: Long = 0L
    @Volatile
    private var total: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityJapaneseSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.sourceRow.setOnClickListener { chooseSource() }
        for ((index, type) in SudachiDicts.Type.entries.withIndex()) {
            if (index > 0) binding.dictContainer.addView(divider())
            val row = ItemSudachiDictBinding.inflate(layoutInflater, binding.dictContainer, false)
            row.dictRadio.setOnClickListener { select(type) }
            row.actionPrimary.setOnClickListener { startDownload(type, update = false) }
            row.actionUpdate.setOnClickListener { startDownload(type, update = true) }
            row.actionDelete.setOnClickListener { confirmDelete(type) }
            rows[type] = row
            binding.dictContainer.addView(row.root)
        }
        refresh()
    }

    private fun divider(): View =
        View(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.divider))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(1)
            )
        }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    private fun dictLabel(type: SudachiDicts.Type): String = getString(
        when (type) {
            SudachiDicts.Type.SMALL -> R.string.sudachi_dict_small
            SudachiDicts.Type.CORE -> R.string.sudachi_dict_core
            SudachiDicts.Type.FULL -> R.string.sudachi_dict_full
        }
    )

    private fun sourceLabel(source: SudachiDicts.Source): String = getString(
        when (source) {
            SudachiDicts.Source.GITHUB -> R.string.sudachi_source_github
            SudachiDicts.Source.OFFICIAL -> R.string.sudachi_source_official
            SudachiDicts.Source.MIRROR -> R.string.sudachi_source_mirror
        }
    )

    private fun refresh() {
        binding.sourceValue.text = sourceLabel(SudachiDicts.source(this))
        val states = SudachiDicts.states(this).associateBy { it.type }
        val secondary = ContextCompat.getColor(this, R.color.secondary)
        val danger = ContextCompat.getColor(this, R.color.danger)
        for ((type, row) in rows) {
            val state = states[type] ?: continue
            // 未下载显示压缩包体积，下载后显示解压占用
            val sizeMb = if (state.installed) type.extractedMb else type.downloadMb
            row.dictName.text = getString(R.string.sudachi_dict_title, dictLabel(type), sizeMb)
            val busy = busyType == type
            row.dictProgress.visibility = if (busy) View.VISIBLE else View.GONE
            row.actionPrimary.visibility = if (!busy && !state.installed) View.VISIBLE else View.GONE
            row.actionUpdate.visibility = if (!busy && state.installed) View.VISIBLE else View.GONE
            row.actionDelete.visibility = if (!busy && state.installed) View.VISIBLE else View.GONE
            val selectable = !busy && state.installed
            row.dictRadio.isEnabled = selectable
            row.dictRadio.isChecked = state.active
            row.dictRadio.alpha = if (selectable) 1f else 0.38f
            if (busy) {
                val stage = busyStage
                row.dictStatus.text = when (stage) {
                    Stage.FETCHING -> getString(R.string.sudachi_status_getting_version)
                    Stage.DOWNLOADING -> if (total > 0) {
                        getString(
                            R.string.sudachi_status_downloading,
                            Ui.formatSize(downloaded),
                            Ui.formatSize(total)
                        )
                    } else {
                        getString(R.string.sudachi_status_downloading_unknown, Ui.formatSize(downloaded))
                    }
                    Stage.EXTRACTING -> getString(R.string.sudachi_status_unpacking)
                }
                row.dictStatus.setTextColor(secondary)
                val determinate = stage == Stage.DOWNLOADING && total > 0
                row.dictProgress.isIndeterminate = !determinate
                if (determinate) {
                    row.dictProgress.progress =
                        ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                }
            } else if (state.installed) {
                row.dictStatus.text = getString(R.string.sudachi_version, state.version.orEmpty())
                row.dictStatus.setTextColor(secondary)
            } else {
                row.dictStatus.text = getString(R.string.sudachi_status_not_installed)
                row.dictStatus.setTextColor(danger)
            }
        }
    }

    private fun select(type: SudachiDicts.Type) {
        SudachiDicts.setActive(this, type)
        refresh()
    }

    private fun chooseSource() {
        val sources = SudachiDicts.Source.entries
        val labels = sources.map { sourceLabel(it) }.toTypedArray()
        val checked = sources.indexOf(SudachiDicts.source(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.sudachi_download_source)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                SudachiDicts.setSource(this, sources[which])
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(type: SudachiDicts.Type) {
        AlertDialog.Builder(this)
            .setTitle(R.string.sudachi_delete_title)
            .setMessage(getString(R.string.sudachi_delete_message, dictLabel(type), type.extractedMb))
            .setPositiveButton(R.string.confirm) { _, _ ->
                SudachiDicts.remove(this, type)
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startDownload(type: SudachiDicts.Type, update: Boolean) {
        if (busyType != null) {
            toast(R.string.sudachi_download_busy)
            return
        }
        val source = SudachiDicts.source(this)
        busyType = type
        busyStage = Stage.FETCHING
        downloaded = 0L
        total = 0L
        refresh()
        io.execute {
            var version = ""
            val outcome = runCatching {
                val latest = SudachiDicts.latestVersion(source)
                version = latest
                if (update) {
                    val current = SudachiDicts.installedVersion(this, type)
                    if (!SudachiDicts.isNewer(latest, current)) return@runCatching false
                }
                busyStage = Stage.DOWNLOADING
                main.post { if (!isFinishing && !isDestroyed) refresh() }
                var lastPost = 0L
                SudachiDicts.download(
                    this,
                    type,
                    latest,
                    source,
                    onProgress = { done, length ->
                        downloaded = done
                        total = length
                        val now = System.currentTimeMillis()
                        if (now - lastPost >= 150 || done == length) {
                            lastPost = now
                            main.post { if (!isFinishing && busyType == type) refresh() }
                        }
                    },
                    onExtracting = {
                        busyStage = Stage.EXTRACTING
                        main.post { if (!isFinishing && !isDestroyed) refresh() }
                    }
                )
                if (SudachiDicts.activeType(this) == null) SudachiDicts.setActive(this, type)
                true
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                busyType = null
                outcome.onSuccess { installed ->
                    if (installed) {
                        toast(getString(R.string.sudachi_download_done, dictLabel(type), version))
                    } else {
                        toast(getString(R.string.sudachi_up_to_date, version))
                    }
                }.onFailure { error ->
                    toast(getString(R.string.sudachi_download_failed, error.message.orEmpty()))
                }
                refresh()
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) = toast(getString(resId))
}
