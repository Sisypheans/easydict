package com.easydict

import android.content.DialogInterface
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.easydict.data.TtsPrefs
import com.easydict.databinding.ActivityTtsSettingsBinding
import com.easydict.databinding.DialogBaiduKeysBinding
import com.easydict.databinding.ItemTtsLanguageBinding
import com.easydict.tts.BaiduTts
import com.easydict.tts.Pronouncer
import com.easydict.tts.TtsLanguages
import com.easydict.ui.SoundPlayer
import com.easydict.ui.TtsEngineAdapter
import com.easydict.ui.TtsEngineItem
import java.util.Locale

/**
 * 发音设置二级页：自动发音、可排序的引擎列表、本地引擎，以及用户自行增删的语言与语速/音高。
 */
class TtsSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTtsSettingsBinding
    private lateinit var engineAdapter: TtsEngineAdapter
    private lateinit var engineTouchHelper: ItemTouchHelper

    /** 查询引擎列表与语言支持情况用的临时 TTS 实例。 */
    private var probe: TextToSpeech? = null
    private var probeReady = false
    private val probeQueue = ArrayList<(TextToSpeech?) -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTtsSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.addLanguageButton.setOnClickListener { addLanguage() }
        setupAuto()
        setupEngines()
        setupLocalEngine()
        setupBaiduKeys()
        refreshEngines()
        buildLanguageRows(selectedEngine())
        ensureProbe()
    }

    override fun onResume() {
        super.onResume()
        // 回到本页时同步一次，保证列表与当前配置一致
        refreshEngines()
        buildLanguageRows(selectedEngine())
    }

    override fun onDestroy() {
        releaseProbe()
        Pronouncer.stop()
        super.onDestroy()
    }

    private fun setupAuto() {
        binding.autoSwitch.isChecked = TtsPrefs.autoPronounce(this)
        binding.autoSwitch.setOnCheckedChangeListener { _, checked ->
            TtsPrefs.setAutoPronounce(this, checked)
        }
    }

    // ---------- 引擎列表 ----------

    private fun setupEngines() {
        engineAdapter = TtsEngineAdapter(
            onToggle = { item, enabled ->
                TtsPrefs.setEngineEnabled(this, item.id, enabled)
                refreshEngines()
            },
            onSelect = { item ->
                TtsPrefs.setSelectedEngine(this, item.id)
                refreshEngines()
                // 每个引擎都是独立配置，选中后立刻按该引擎重建语言列表
                buildLanguageRows(item.id)
                if (item.id == TtsPrefs.ENGINE_LOCAL) ensureProbe()
            },
            onDragStart = { holder -> engineTouchHelper.startDrag(holder) }
        )
        binding.engineList.layoutManager = LinearLayoutManager(this)
        binding.engineList.adapter = engineAdapter
        engineTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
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
                return engineAdapter.move(from, to)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                // 保存后的顺序同时决定发音时的引擎尝试顺序
                TtsPrefs.setEngineOrder(this@TtsSettingsActivity, engineAdapter.currentItems().map { it.id })
            }
        })
        engineTouchHelper.attachToRecyclerView(binding.engineList)
    }

    private fun selectedEngine(): String = TtsPrefs.selectedEngine(this)

    private fun refreshEngines() {
        val selected = selectedEngine()
        val enabled = TtsPrefs.enabledEngines(this)
        val items = TtsPrefs.engineOrder(this).map { engine ->
            TtsEngineItem(
                id = engine,
                title = engineTitle(engine),
                meta = engineMeta(engine),
                enabled = engine in enabled,
                selected = engine == selected
            )
        }
        engineAdapter.submit(items)
        updateDetailRows(selected)
    }

    private fun engineTitle(engine: String): String = getString(
        when (engine) {
            TtsPrefs.ENGINE_MICROSOFT -> R.string.tts_engine_microsoft
            TtsPrefs.ENGINE_BAIDU -> R.string.tts_engine_baidu
            else -> R.string.tts_engine_local
        }
    )

    private fun engineMeta(engine: String): String = when (engine) {
        TtsPrefs.ENGINE_MICROSOFT -> getString(R.string.tts_engine_microsoft_meta)
        TtsPrefs.ENGINE_BAIDU -> getString(
            if (baiduConfigured()) R.string.tts_baidu_keys_configured
            else R.string.tts_baidu_keys_unconfigured
        )
        else -> TtsPrefs.localEngineLabel(this).ifBlank {
            getString(R.string.tts_local_engine_default)
        }
    }

    private fun updateDetailRows(engine: String) {
        binding.localEngineRow.visibility =
            if (engine == TtsPrefs.ENGINE_LOCAL) View.VISIBLE else View.GONE
        binding.baiduKeysRow.visibility =
            if (engine == TtsPrefs.ENGINE_BAIDU) View.VISIBLE else View.GONE
        binding.baiduKeysValue.setText(
            if (baiduConfigured()) R.string.tts_baidu_keys_configured
            else R.string.tts_baidu_keys_unconfigured
        )
    }

    private fun baiduConfigured(): Boolean =
        TtsPrefs.baiduApiKey(this).isNotBlank() && TtsPrefs.baiduSecretKey(this).isNotBlank()

    // ---------- 百度云密钥 ----------

    private fun setupBaiduKeys() {
        binding.baiduKeysRow.setOnClickListener { showBaiduKeysDialog() }
    }

    private fun showBaiduKeysDialog() {
        val view = DialogBaiduKeysBinding.inflate(layoutInflater)
        view.baiduApiKeyInput.setText(TtsPrefs.baiduApiKey(this))
        view.baiduSecretKeyInput.setText(TtsPrefs.baiduSecretKey(this))
        view.baiduPerInput.setText(TtsPrefs.baiduPer(this).toString())
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.tts_baidu_keys)
            .setView(view.root)
            .setPositiveButton(android.R.string.ok) { _, _ -> saveBaiduKeys(view) }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.tts_test, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener { testBaidu(view, dialog) }
        }
        dialog.show()
    }

    private fun saveBaiduKeys(view: DialogBaiduKeysBinding) {
        TtsPrefs.setBaiduApiKey(this, view.baiduApiKeyInput.text.toString().trim())
        TtsPrefs.setBaiduSecretKey(this, view.baiduSecretKeyInput.text.toString().trim())
        TtsPrefs.setBaiduPer(
            this,
            view.baiduPerInput.text.toString().trim().toIntOrNull()
                ?.takeIf { it >= 0 } ?: TtsPrefs.DEFAULT_BAIDU_PER
        )
        // 密钥变化后旧 token 失效
        TtsPrefs.clearBaiduToken(this)
        refreshEngines()
    }

    /** 用输入框里尚未保存的密钥直接合成一句示例，播放成功即可判断音色是否生效。 */
    private fun testBaidu(view: DialogBaiduKeysBinding, dialog: AlertDialog) {
        val apiKey = view.baiduApiKeyInput.text.toString().trim()
        val secret = view.baiduSecretKeyInput.text.toString().trim()
        if (apiKey.isBlank() || secret.isBlank()) {
            toast(R.string.tts_test_no_keys)
            return
        }
        val per = view.baiduPerInput.text.toString().trim().toIntOrNull()
        if (per == null || per < 0) {
            toast(R.string.tts_per_invalid)
            return
        }
        val button = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
        button.isEnabled = false
        button.text = getString(R.string.tts_testing)
        BaiduTts(this).synthesizeForTest(
            apiKey,
            secret,
            per,
            getString(R.string.tts_test_text)
        ) { bytes, error ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                button.isEnabled = true
                button.text = getString(R.string.tts_test)
                if (bytes != null) {
                    SoundPlayer.play(this, bytes)
                    toast(R.string.tts_test_ok)
                } else {
                    toast(getString(R.string.tts_test_failed, error.orEmpty()))
                }
            }
        }
    }

    // ---------- 本地引擎 ----------

    private fun setupLocalEngine() {
        updateLocalEngineLabel()
        binding.localEngineRow.setOnClickListener {
            ensureProbe { tts ->
                if (tts == null) toast(R.string.tts_engine_missing) else showEngineDialog(tts)
            }
        }
    }

    private fun updateLocalEngineLabel() {
        val label = TtsPrefs.localEngineLabel(this)
        binding.localEngineValue.text =
            label.ifBlank { getString(R.string.tts_local_engine_default) }
    }

    /** 系统 TTS 引擎列表与语言支持情况都只能在初始化回调之后查询。 */
    private fun ensureProbe(action: ((TextToSpeech?) -> Unit)? = null) {
        if (probeReady) {
            action?.invoke(probe)
            return
        }
        if (action != null) {
            probeQueue.add(action)
        }
        if (probe != null) {
            return
        }
        val pkg = TtsPrefs.localEngine(this)
        probe = runCatching {
            if (pkg.isBlank()) {
                TextToSpeech(this) { status -> onProbeInit(status) }
            } else {
                TextToSpeech(this, { status -> onProbeInit(status) }, pkg)
            }
        }.getOrNull()
    }

    private fun onProbeInit(status: Int) {
        runOnUiThread {
            probeReady = status == TextToSpeech.SUCCESS
            val actions = probeQueue.toList()
            probeQueue.clear()
            if (!probeReady) {
                runCatching { probe?.shutdown() }
                probe = null
            }
            actions.forEach { it(if (probeReady) probe else null) }
            if (selectedEngine() == TtsPrefs.ENGINE_LOCAL) {
                // 拿到语言支持情况后刷新一次，标出当前引擎不支持的语言
                buildLanguageRows()
            }
        }
    }

    private fun releaseProbe() {
        runCatching { probe?.shutdown() }
        probe = null
        probeReady = false
        probeQueue.clear()
    }

    private fun showEngineDialog(tts: TextToSpeech) {
        val engines = tts.engines.orEmpty()
        if (engines.isEmpty()) {
            toast(R.string.tts_engine_missing)
            return
        }
        val labels = ArrayList<String>()
        val packages = ArrayList<String>()
        labels.add(getString(R.string.tts_local_engine_default))
        packages.add("")
        for (engine in engines) {
            labels.add(engine.label ?: engine.name)
            packages.add(engine.name)
        }
        val checked = packages.indexOf(TtsPrefs.localEngine(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.tts_local_engine)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                TtsPrefs.setLocalEngine(this, packages[which])
                TtsPrefs.setLocalEngineLabel(this, if (which == 0) "" else labels[which])
                updateLocalEngineLabel()
                refreshEngines()
                dialog.dismiss()
                // 换引擎后语言支持情况要重新检测
                releaseProbe()
                ensureProbe()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- 语言列表 ----------

    private fun buildLanguageRows(engine: String = selectedEngine()) {
        binding.languageContainer.removeAllViews()
        val languages = TtsPrefs.languages(this, engine)
        if (languages.isEmpty()) {
            binding.languageContainer.addView(emptyHint())
            return
        }
        for (tag in languages) {
            val row = ItemTtsLanguageBinding.inflate(layoutInflater, binding.languageContainer, false)
            val label = TtsLanguages.label(this, tag)
            row.languageName.text =
                if (engine == TtsPrefs.ENGINE_LOCAL && !isLocallySupported(tag)) {
                    getString(R.string.tts_language_unsupported, label)
                } else {
                    label
                }
            bindRate(row, tag, engine)
            bindPitch(row, tag, engine)
            row.previewButton.setOnClickListener {
                Pronouncer.speakTag(this, TtsLanguages.sample(tag), tag, engine) { reason ->
                    val message = if (reason == Pronouncer.FAILED) {
                        getString(R.string.tts_speak_failed)
                    } else {
                        getString(R.string.tts_unsupported, TtsLanguages.label(this@TtsSettingsActivity, reason))
                    }
                    toast(message)
                }
            }
            row.removeButton.setOnClickListener {
                TtsPrefs.removeLanguage(this, engine, tag)
                buildLanguageRows()
            }
            binding.languageContainer.addView(row.root)
        }
    }

    /** 当前本地引擎是否真的支持该语言；probe 未就绪时不做判断。 */
    private fun isLocallySupported(tag: String): Boolean {
        val tts = probe ?: return true
        return tts.isLanguageAvailable(TtsLanguages.locale(tag)) >= TextToSpeech.LANG_AVAILABLE
    }

    private fun emptyHint(): android.widget.TextView =
        android.widget.TextView(this).apply {
            text = getString(R.string.tts_language_empty)
            setTextColor(getColor(R.color.hint))
            textSize = 13f
            setPadding(4, 12, 4, 12)
        }

    private fun bindRate(row: ItemTtsLanguageBinding, tag: String, engine: String) {
        val value = TtsPrefs.rate(this, engine, tag)
        row.rateSeek.progress = ((value - MIN_VALUE) * 100).toInt().coerceIn(0, 150)
        updateRateLabel(row, value)
        row.rateSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val rate = MIN_VALUE + progress / 100f
                updateRateLabel(row, rate)
                if (fromUser) TtsPrefs.setRate(this@TtsSettingsActivity, engine, tag, rate)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun bindPitch(row: ItemTtsLanguageBinding, tag: String, engine: String) {
        val value = TtsPrefs.pitch(this, engine, tag)
        row.pitchSeek.progress = ((value - MIN_VALUE) * 100).toInt().coerceIn(0, 100)
        updatePitchLabel(row, value)
        row.pitchSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pitch = MIN_VALUE + progress / 100f
                updatePitchLabel(row, pitch)
                if (fromUser) TtsPrefs.setPitch(this@TtsSettingsActivity, engine, tag, pitch)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun updateRateLabel(row: ItemTtsLanguageBinding, value: Float) {
        row.rateLabel.text = getString(R.string.tts_rate, format(value))
    }

    private fun updatePitchLabel(row: ItemTtsLanguageBinding, value: Float) {
        row.pitchLabel.text = getString(R.string.tts_pitch, format(value))
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.1f", value)

    private fun addLanguage() {
        val engine = selectedEngine()
        if (engine == TtsPrefs.ENGINE_MICROSOFT || engine == TtsPrefs.ENGINE_BAIDU) {
            showAddLanguageDialog(null, engine)
            return
        }
        ensureProbe { tts ->
            if (tts == null) {
                toast(R.string.tts_engine_missing)
            } else {
                showAddLanguageDialog(tts, engine)
            }
        }
    }

    /** 只列出当前引擎确实存在的语言，各引擎各自维护自己的列表。 */
    private fun showAddLanguageDialog(tts: TextToSpeech?, engine: String) {
        val added = TtsPrefs.languages(this, engine)
        val options = TtsLanguages.ALL.filter { option ->
            added.none { it.equals(option.tag, ignoreCase = true) } &&
                supports(engine, tts, option.tag)
        }
        if (options.isEmpty()) {
            toast(R.string.tts_all_languages_added)
            return
        }
        val labels = options.map { TtsLanguages.label(this, it.tag) }.toTypedArray()
        val checked = BooleanArray(options.size)
        AlertDialog.Builder(this)
            .setTitle(R.string.tts_add_language)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var changed = false
                options.forEachIndexed { index, option ->
                    if (checked[index]) {
                        TtsPrefs.addLanguage(this, engine, option.tag)
                        changed = true
                    }
                }
                if (changed) buildLanguageRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 微软在线按语音库判断，百度云只支持中英文混合，本地按系统引擎实际支持的语言判断。 */
    private fun supports(engine: String, tts: TextToSpeech?, tag: String): Boolean {
        if (engine == TtsPrefs.ENGINE_BAIDU) {
            val base = TtsLanguages.base(tag)
            return base == "zh" || base == "en"
        }
        if (engine == TtsPrefs.ENGINE_MICROSOFT) {
            return TtsLanguages.voice(tag).isNotBlank()
        }
        val probe = tts ?: return false
        return probe.isLanguageAvailable(TtsLanguages.locale(tag)) >= TextToSpeech.LANG_AVAILABLE
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun toast(resId: Int) = toast(getString(resId))

    private companion object {
        /** 语速与音高都从 0.5 起步。 */
        const val MIN_VALUE = 0.5f
    }
}
