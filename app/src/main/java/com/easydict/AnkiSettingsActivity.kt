package com.easydict

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.easydict.anki.AnkiDroidClient
import com.easydict.anki.AnkiPrefs
import com.easydict.anki.AnkiStyle
import com.easydict.databinding.ActivityAnkiSettingsBinding
import com.easydict.databinding.DialogChoiceBinding
import java.io.File

/** Anki 设置：检测 AnkiDroid 状态、导入卡片类型模板、选择牌组与标签。 */
class AnkiSettingsActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_PERMISSION = 21
        private const val ASSET_PACKAGE = "EasyDict.apkg"
    }

    private lateinit var binding: ActivityAnkiSettingsBinding
    private var deckNames: List<String> = emptyList()
    private var setupNotesCleaned = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAnkiSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.grantButton.setOnClickListener {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(AnkiDroidClient.PERMISSION),
                REQUEST_PERMISSION
            )
        }
        binding.importButton.setOnClickListener { importPackage() }
        binding.launchButton.setOnClickListener { launchAnki() }
        binding.deckRow.setOnClickListener { chooseDeck() }

        binding.tagsInput.setText(AnkiPrefs.tags(this))
        binding.tagsInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveTags()
        }
        bindStyle()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onPause() {
        saveTags()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    private fun saveTags() {
        AnkiPrefs.setTags(this, binding.tagsInput.text?.toString()?.trim().orEmpty())
    }

    private fun bindStyle() {
        val style = AnkiPrefs.style(this)
        binding.phoneticSwitch.isChecked = style.showPhoneticOnFront
        binding.sentenceSwitch.isChecked = style.showSentenceOnFront
        binding.frontAudioSwitch.isChecked = style.speakOnFront
        updateFontSizeLabel(style.fontSize)

        binding.phoneticSwitch.setOnCheckedChangeListener { _, checked ->
            updateStyle { it.copy(showPhoneticOnFront = checked) }
        }
        binding.sentenceSwitch.setOnCheckedChangeListener { _, checked ->
            updateStyle { it.copy(showSentenceOnFront = checked) }
        }
        binding.frontAudioSwitch.setOnCheckedChangeListener { _, checked ->
            updateStyle { it.copy(speakOnFront = checked) }
        }
        binding.fontSizeRow.setOnClickListener { chooseFontSize() }
    }

    private fun updateStyle(change: (AnkiStyle) -> AnkiStyle) {
        AnkiPrefs.setStyle(this, change(AnkiPrefs.style(this)))
        val noteType = AnkiDroidClient.findNoteType(this) ?: return
        Thread { AnkiDroidClient.syncLayout(this, noteType) }.start()
    }

    private fun chooseFontSize() {
        val sizes = AnkiStyle.FontSize.values()
        val labels = sizes.map { fontSizeLabel(it) }.toTypedArray()
        val current = AnkiPrefs.style(this).fontSize.ordinal
        AlertDialog.Builder(this)
            .setTitle(R.string.anki_style_font_size)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                updateStyle { it.copy(fontSize = sizes[which]) }
                updateFontSizeLabel(sizes[which])
                dialog.dismiss()
            }
            .show()
    }

    private fun updateFontSizeLabel(size: AnkiStyle.FontSize) {
        binding.fontSizeValue.setText(fontSizeLabel(size))
    }

    private fun fontSizeLabel(size: AnkiStyle.FontSize): String = getString(
        when (size) {
            AnkiStyle.FontSize.SMALL -> R.string.anki_style_font_small
            AnkiStyle.FontSize.MEDIUM -> R.string.anki_style_font_medium
            AnkiStyle.FontSize.LARGE -> R.string.anki_style_font_large
        }
    )

    private fun refreshStatus() {
        val installed = AnkiDroidClient.isInstalled(this)
        val granted = installed && AnkiDroidClient.hasPermission(this)
        val models = if (granted) AnkiDroidClient.queryNoteTypes(this) else null
        val noteType = models?.firstOrNull { it.name == AnkiDroidClient.NOTE_TYPE_NAME }
        // Provider 连接失败，或模型表尚未加载出任何内容，通常都是 Anki 没启动/还在初始化。
        val ankiReady = models != null && models.isNotEmpty()
        val statusText = when {
            !installed -> getString(R.string.anki_status_no_app)
            !granted -> getString(R.string.anki_status_no_permission)
            !ankiReady -> getString(R.string.anki_status_not_running)
            noteType == null -> getString(R.string.anki_status_no_note_type)
            else -> getString(R.string.anki_status_ready)
        }
        val ready = installed && granted && noteType != null && ankiReady
        binding.statusText.text = statusText
        binding.statusText.setTextColor(
            ContextCompat.getColor(this, if (ready) R.color.success else R.color.danger)
        )
        binding.statusText.setBackgroundResource(
            if (ready) R.drawable.bg_status_success else R.drawable.bg_status_error
        )
        binding.grantButton.visibility = if (installed && !granted) View.VISIBLE else View.GONE
        binding.launchButton.visibility =
            if (installed && granted && !ankiReady) View.VISIBLE else View.GONE
        binding.importButton.visibility = if (installed) View.VISIBLE else View.GONE
        binding.deckValue.text = AnkiPrefs.deck(this)
        deckNames = if (granted) AnkiDroidClient.decks(this).map { it.name } else emptyList()
        // 导入完成后清掉 apkg 里用来携带卡片类型的占位笔记
        if (noteType != null && !setupNotesCleaned) {
            setupNotesCleaned = true
            Thread {
                AnkiDroidClient.syncLayout(this, noteType)
                AnkiDroidClient.deleteSetupNotes(this)
            }.start()
        }
    }

    private fun chooseDeck() {
        if (deckNames.isEmpty()) {
            deckNames = AnkiDroidClient.decks(this).map { it.name }
        }
        if (deckNames.isEmpty()) return
        showChoiceDialog(
            title = getString(R.string.anki_deck),
            options = deckNames,
            selected = AnkiPrefs.deck(this)
        ) { name ->
            AnkiPrefs.setDeck(this, name)
            binding.deckValue.text = name
        }
    }

    /** 圆角单选弹层，替代系统默认的单选框样式。 */
    private fun showChoiceDialog(
        title: String,
        options: List<String>,
        selected: String,
        onPick: (String) -> Unit
    ) {
        val view = DialogChoiceBinding.inflate(layoutInflater)
        view.choiceTitle.text = title
        val accent = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent))
        val ink = ContextCompat.getColor(this, R.color.ink)
        val ripple = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        val rowHeight = (52 * resources.displayMetrics.density).toInt()
        val radioAreaWidth = (48 * resources.displayMetrics.density).toInt()
        val textPaddingEnd = (24 * resources.displayMetrics.density).toInt()
        val verticalPadding = (12 * resources.displayMetrics.density).toInt()
        val dialogWidth = (resources.displayMetrics.widthPixels * 0.88f).toInt()

        val dialog = android.app.Dialog(this)
        dialog.setContentView(view.root)
        options.forEach { option ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = rowHeight
                setBackgroundResource(ripple.resourceId)
                contentDescription = option
                setOnClickListener {
                    onPick(option)
                    dialog.dismiss()
                }
            }

            // Material 单选列表：左侧为独立的 48dp 触控/指示区域，圆圈在区域内居中。
            val radioArea = FrameLayout(this).apply {
                minimumHeight = rowHeight
                isClickable = false
                isFocusable = false
            }
            val radio = RadioButton(this).apply {
                isChecked = option == selected
                buttonTintList = accent
                isClickable = false
                isFocusable = false
                setPadding(0, 0, 0, 0)
                minimumWidth = 0
                minWidth = 0
                minimumHeight = 0
                minHeight = 0
            }
            radioArea.addView(
                radio,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER
                )
            )
            row.addView(
                radioArea,
                LinearLayout.LayoutParams(radioAreaWidth, LinearLayout.LayoutParams.MATCH_PARENT)
            )

            // 右侧文字单独占满剩余空间，始终左对齐，不随圆圈居中。
            val label = TextView(this).apply {
                text = option
                textSize = 16f
                setTextColor(ink)
                gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, verticalPadding, textPaddingEnd, verticalPadding)
            }
            row.addView(
                label,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            view.choiceOptions.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        view.choiceCancel.setOnClickListener { dialog.dismiss() }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            setDimAmount(0.32f)
            val width = dialogWidth
            val height = if (options.size > 7) {
                (resources.displayMetrics.heightPixels * 0.68f).toInt()
            } else {
                ViewGroup.LayoutParams.WRAP_CONTENT
            }
            setLayout(width, height)
        }
    }

    private fun launchAnki() {
        val intent = packageManager.getLaunchIntentForPackage(AnkiDroidClient.PACKAGE)
        if (intent == null) {
            Toast.makeText(this, R.string.anki_status_no_app, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun importPackage() {
        val file = File(cacheDir, ASSET_PACKAGE)
        val copied = runCatching {
            assets.open(ASSET_PACKAGE).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }.isSuccess
        if (!copied) {
            Toast.makeText(this, R.string.anki_import_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/apkg")
            .setPackage(AnkiDroidClient.PACKAGE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.anki_import_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
