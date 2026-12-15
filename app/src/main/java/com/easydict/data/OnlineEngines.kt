package com.easydict.data

import android.content.Context
import com.easydict.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * 在线翻译引擎配置。
 *
 * 内置 Index-Translate 与 DeepSeek，二者都使用 OpenAI 兼容的 chat/completions，
 * 但服务地址、密钥和可选模型相互独立；以后新增引擎时复用同一套存储与界面。
 */
data class OnlineEngine(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val apiBase: String,
    val apiKey: String,
    val model: String,
    val temperature: Float,
    val maxTokens: Int,
    val prompt: String
)

object OnlineEngines {

    const val ID_INDEX = "index-translate"
    const val ID_DEEPSEEK = "deepseek"

    const val MODEL_35B = "Index-Translate-35B-A3B"
    const val MODEL_9B = "Index-Translate-9B"
    const val MODEL_2B = "Index-Translate-2B"
    const val MODEL_NAILONG = "Index-Nailong-9B"

    const val DEEPSEEK_FLASH = "deepseek-flash"
    const val DEEPSEEK_PRO = "deepseek-v4-pro"

    val INDEX_MODELS = listOf(MODEL_9B, MODEL_35B, MODEL_2B, MODEL_NAILONG)
    val DEEPSEEK_MODELS = listOf(DEEPSEEK_FLASH, DEEPSEEK_PRO)

    /** 兼容旧调用；未知的自定义引擎仍允许手动填写模型名。 */
    val MODELS = INDEX_MODELS

    private const val PREFS = "easydict_online"
    private const val KEY = "engines"
    private const val KEY_DEFAULT_MIGRATION = "default_model_9b_v1"
    private const val DEFAULT_API_BASE = "https://index-translate.bilibili.com/v1"
    private const val DEEPSEEK_API_BASE = "https://api.deepseek.com"

    /** 默认提示词随应用语言本地化（见 strings.xml 的 online_default_prompt）。 */
    fun defaultPrompt(context: Context): String = context.getString(R.string.online_default_prompt)

    fun defaultEngine(context: Context): OnlineEngine = OnlineEngine(
        id = ID_INDEX,
        name = "Index-Translate",
        enabled = true,
        apiBase = DEFAULT_API_BASE,
        apiKey = "",
        model = MODEL_9B,
        temperature = 0f,
        maxTokens = 4096,
        prompt = defaultPrompt(context)
    )

    fun deepSeekEngine(context: Context): OnlineEngine = OnlineEngine(
        id = ID_DEEPSEEK,
        name = "DeepSeek",
        enabled = false,
        apiBase = DEEPSEEK_API_BASE,
        apiKey = "",
        model = DEEPSEEK_FLASH,
        temperature = 0f,
        maxTokens = 4096,
        prompt = defaultPrompt(context)
    )

    fun modelsFor(engine: OnlineEngine): List<String> = when (engine.id) {
        ID_DEEPSEEK -> DEEPSEEK_MODELS
        else -> INDEX_MODELS
    }

    fun defaultModelFor(id: String): String = when (id) {
        ID_DEEPSEEK -> DEEPSEEK_FLASH
        else -> MODEL_9B
    }

    fun defaultApiBaseFor(id: String): String = when (id) {
        ID_DEEPSEEK -> DEEPSEEK_API_BASE
        else -> DEFAULT_API_BASE
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(context: Context): List<OnlineEngine> {
        val preferences = prefs(context)
        // 从未配置过时给出内置引擎，删除全部后保持空列表
        val raw = preferences.getString(KEY, null)
        if (raw == null) {
            preferences.edit().putBoolean(KEY_DEFAULT_MIGRATION, true).apply()
            return listOf(defaultEngine(context), deepSeekEngine(context))
        }
        val engines = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { fromJson(context, it) }
            }
        }.getOrDefault(emptyList())
        if (!preferences.getBoolean(KEY_DEFAULT_MIGRATION, false)) {
            var migrated = engines.map { engine ->
                if (engine.id == ID_INDEX && engine.model == MODEL_35B) {
                    engine.copy(model = MODEL_9B)
                } else {
                    engine
                }
            }
            // 旧版本只有 Index；为已有配置补一个默认关闭的 DeepSeek，空列表保持为空。
            if (migrated.isNotEmpty() && migrated.none { it.id == ID_DEEPSEEK }) {
                migrated = migrated + deepSeekEngine(context)
            }
            preferences.edit()
                .putBoolean(KEY_DEFAULT_MIGRATION, true)
                .apply()
            if (migrated != engines) save(context, migrated)
            return migrated
        }
        return engines
    }

    fun firstEnabled(context: Context): OnlineEngine? = list(context).firstOrNull { it.enabled }

    fun save(context: Context, engines: List<OnlineEngine>) {
        val array = JSONArray()
        engines.forEach { array.put(toJson(it)) }
        prefs(context).edit().putString(KEY, array.toString()).apply()
    }

    fun update(context: Context, engine: OnlineEngine) {
        val engines = list(context).toMutableList()
        val index = engines.indexOfFirst { it.id == engine.id }
        if (index >= 0) engines[index] = engine else engines.add(engine)
        save(context, engines)
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        val engines = list(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        save(context, engines)
    }

    fun remove(context: Context, id: String) {
        save(context, list(context).filterNot { it.id == id })
    }

    /** 重新加入内置引擎（删除后可从列表页的「添加」恢复）。 */
    fun addDefault(context: Context, id: String = ID_INDEX) {
        val engines = list(context)
        if (engines.any { it.id == id }) return
        val default = if (id == ID_DEEPSEEK) deepSeekEngine(context) else defaultEngine(context)
        save(context, engines + default)
    }

    private fun toJson(engine: OnlineEngine): JSONObject = JSONObject()
        .put("id", engine.id)
        .put("name", engine.name)
        .put("enabled", engine.enabled)
        .put("apiBase", engine.apiBase)
        .put("apiKey", engine.apiKey)
        .put("model", engine.model)
        .put("temperature", engine.temperature.toDouble())
        .put("maxTokens", engine.maxTokens)
        .put("prompt", engine.prompt)

    private fun fromJson(context: Context, json: JSONObject): OnlineEngine {
        val id = json.optString("id", ID_INDEX)
        val isDeepSeek = id == ID_DEEPSEEK
        return OnlineEngine(
            id = id,
            name = json.optString("name", if (isDeepSeek) "DeepSeek" else "Index-Translate"),
            enabled = json.optBoolean("enabled", !isDeepSeek),
            apiBase = json.optString("apiBase", defaultApiBaseFor(id)),
            apiKey = json.optString("apiKey", ""),
            model = json.optString("model", defaultModelFor(id))
                .let { if (id == ID_INDEX && it == "Index-Homura-9B") MODEL_9B else it },
            temperature = json.optDouble("temperature", 0.0).toFloat(),
            maxTokens = json.optInt("maxTokens", 4096),
            prompt = json.optString("prompt", "").ifBlank { defaultPrompt(context) }
        )
    }
}
