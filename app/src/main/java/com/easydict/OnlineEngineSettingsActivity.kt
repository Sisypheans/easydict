package com.easydict

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.easydict.data.OnlineEngine
import com.easydict.data.OnlineEngines
import com.easydict.databinding.ActivityOnlineEngineSettingsBinding

/**
 * 单个在线翻译引擎的设置：接口地址、密钥、模型、采样参数与提示词模板。
 */
class OnlineEngineSettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "extra_id"
    }

    private lateinit var binding: ActivityOnlineEngineSettingsBinding
    private var engine: OnlineEngine? = null
    private var model: String = OnlineEngines.MODEL_9B

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnlineEngineSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val id = intent.getStringExtra(EXTRA_ID) ?: OnlineEngines.ID_INDEX
        val current = OnlineEngines.list(this).firstOrNull { it.id == id }
        if (current == null) {
            finish()
            return
        }
        engine = current
        model = current.model
        bind(current)

        binding.backButton.setOnClickListener { finish() }
        binding.saveAction.setOnClickListener { save() }
        binding.modelValue.setOnClickListener { chooseModel() }
    }

    private fun bind(item: OnlineEngine) {
        binding.titleText.text = item.name
        binding.enableSwitch.isChecked = item.enabled
        binding.nameInput.setText(item.name)
        binding.apiBaseInput.setText(item.apiBase)
        binding.apiKeyInput.setText(item.apiKey)
        binding.apiKeyInput.hint = getString(
            if (item.id == OnlineEngines.ID_DEEPSEEK) {
                R.string.online_engine_api_key_required
            } else {
                R.string.online_engine_api_key_optional
            }
        )
        binding.modelValue.text = item.model
        binding.temperatureInput.setText(item.temperature.toString())
        binding.maxTokensInput.setText(item.maxTokens.toString())
        binding.promptInput.setText(item.prompt)
    }

    private fun chooseModel() {
        val current = engine ?: return
        val models = OnlineEngines.modelsFor(current)
        val checked = models.indexOf(model).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.online_engine_model)
            .setSingleChoiceItems(models.toTypedArray(), checked) { dialog, which ->
                model = models[which]
                binding.modelValue.text = model
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun save() {
        val current = engine ?: return
        val updated = current.copy(
            enabled = binding.enableSwitch.isChecked,
            name = binding.nameInput.text.toString().trim().ifBlank { current.name },
            apiBase = binding.apiBaseInput.text.toString().trim().ifBlank { current.apiBase },
            apiKey = binding.apiKeyInput.text.toString().trim(),
            model = model,
            temperature = binding.temperatureInput.text.toString().toFloatOrNull()
                ?.coerceIn(0f, 2f) ?: current.temperature,
            maxTokens = binding.maxTokensInput.text.toString().toIntOrNull()
                ?.coerceIn(64, 32768) ?: current.maxTokens,
            prompt = binding.promptInput.text.toString().ifBlank { OnlineEngines.defaultPrompt(this) }
        )
        OnlineEngines.update(this, updated)
        engine = updated
        binding.titleText.text = updated.name
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }
}
