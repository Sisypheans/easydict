package com.easydict.data

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/**
 * 发音设置：自动发音开关、引擎选择，以及每种引擎各自的启用语言与语速 / 音高。
 *
 * 本地 TTS 与微软在线是两套独立配置：语言列表、语速、音高都按引擎分别保存，
 * 因为两者可用的语言并不相同（本地凭系统引擎，在线凭微软语音库）。
 */
object TtsPrefs {

    const val ENGINE_LOCAL = "local"
    const val ENGINE_MICROSOFT = "microsoft"
    const val ENGINE_BAIDU = "baidu"

    /** 百度云默认发音人（音色代码）。 */
    const val DEFAULT_BAIDU_PER = 4119

    /** 引擎全集；实际顺序以用户拖动结果为准。 */
    val ALL_ENGINES = listOf(ENGINE_LOCAL, ENGINE_MICROSOFT, ENGINE_BAIDU)

    private const val NAME = "easydict_tts"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun autoPronounce(context: Context): Boolean = prefs(context).getBoolean("auto", true)

    fun setAutoPronounce(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("auto", value).apply()
    }

    /** 旧版单选引擎；仅用于首次迁移到“开关 + 排序”配置。 */
    fun engine(context: Context): String =
        prefs(context).getString("engine", ENGINE_LOCAL) ?: ENGINE_LOCAL

    fun setEngine(context: Context, value: String) {
        prefs(context).edit().putString("engine", value).apply()
    }

    /** 引擎展示顺序，包含已关闭的引擎。 */
    fun engineOrder(context: Context): List<String> {
        val stored = prefs(context).getString("engine_order", null)
        val list = stored?.split(',')?.filter { it in ALL_ENGINES }.orEmpty()
        return (list + ALL_ENGINES).distinct()
    }

    fun setEngineOrder(context: Context, engines: List<String>) {
        val order = (engines.filter { it in ALL_ENGINES } + ALL_ENGINES).distinct()
        prefs(context).edit().putString("engine_order", order.joinToString(",")).apply()
    }

    /** 参与发音的引擎；首次使用时沿用旧版选中的单个引擎。 */
    fun enabledEngines(context: Context): Set<String> {
        val stored = prefs(context).getString("engine_enabled", null)
            ?: return setOf(engine(context))
        return stored.split(',').filter { it in ALL_ENGINES }.toSet()
    }

    fun setEngineEnabled(context: Context, engine: String, enabled: Boolean) {
        if (engine !in ALL_ENGINES) return
        val engines = enabledEngines(context).toMutableSet()
        if (enabled) engines.add(engine) else engines.remove(engine)
        prefs(context).edit().putString("engine_enabled", engines.joinToString(",")).apply()
    }

    /** 按用户排序得到实际发音尝试顺序。 */
    fun enabledOrder(context: Context): List<String> {
        val enabled = enabledEngines(context)
        return engineOrder(context).filter { it in enabled }
    }

    /** 设置页当前展开配置的引擎，默认列表第一个。 */
    fun selectedEngine(context: Context): String {
        val stored = prefs(context).getString("selected_engine", null)
        if (stored != null && stored in ALL_ENGINES) return stored
        return engineOrder(context).firstOrNull() ?: ENGINE_LOCAL
    }

    fun setSelectedEngine(context: Context, engine: String) {
        if (engine in ALL_ENGINES) {
            prefs(context).edit().putString("selected_engine", engine).apply()
        }
    }

    /** 本地 TTS 引擎包名；空串表示跟随系统默认引擎。 */
    fun localEngine(context: Context): String =
        prefs(context).getString("local_engine", "").orEmpty()

    fun setLocalEngine(context: Context, value: String) {
        prefs(context).edit().putString("local_engine", value).apply()
    }

    /** 引擎的显示名，仅用于设置页展示。 */
    fun localEngineLabel(context: Context): String =
        prefs(context).getString("local_engine_label", "").orEmpty()

    fun setLocalEngineLabel(context: Context, value: String) {
        prefs(context).edit().putString("local_engine_label", value).apply()
    }

    /** 百度云短文本合成的 API Key 与 Secret Key。 */
    fun baiduApiKey(context: Context): String =
        prefs(context).getString("baidu_api_key", "").orEmpty()

    fun setBaiduApiKey(context: Context, value: String) {
        prefs(context).edit().putString("baidu_api_key", value).apply()
    }

    fun baiduSecretKey(context: Context): String =
        prefs(context).getString("baidu_secret_key", "").orEmpty()

    fun setBaiduSecretKey(context: Context, value: String) {
        prefs(context).edit().putString("baidu_secret_key", value).apply()
    }

    /** 百度云发音人（音色代码），默认 4119。 */
    fun baiduPer(context: Context): Int {
        val value = prefs(context).getInt("baidu_per", DEFAULT_BAIDU_PER)
        return if (value >= 0) value else DEFAULT_BAIDU_PER
    }

    fun setBaiduPer(context: Context, value: Int) {
        prefs(context).edit().putInt("baidu_per", value.coerceAtLeast(0)).apply()
    }

    fun baiduToken(context: Context): String =
        prefs(context).getString("baidu_token", "").orEmpty()

    /** token 对应的 API Key，避免测试密钥与正式密钥混用。 */
    fun baiduTokenOwner(context: Context): String =
        prefs(context).getString("baidu_token_owner", "").orEmpty()

    fun baiduTokenExpires(context: Context): Long =
        prefs(context).getLong("baidu_token_expires", 0L)

    fun setBaiduToken(context: Context, token: String, expiresAt: Long, apiKey: String) {
        prefs(context).edit()
            .putString("baidu_token", token)
            .putLong("baidu_token_expires", expiresAt)
            .putString("baidu_token_owner", apiKey)
            .apply()
    }

    fun clearBaiduToken(context: Context) {
        prefs(context).edit()
            .remove("baidu_token")
            .remove("baidu_token_expires")
            .remove("baidu_token_owner")
            .apply()
    }

    /** 百度云要求的用户唯一标识，首次使用时生成并固定下来。 */
    fun baiduCuid(context: Context): String {
        val prefs = prefs(context)
        prefs.getString("baidu_cuid", null)?.takeIf { it.isNotBlank() }?.let { return it }
        val value = UUID.randomUUID().toString()
        prefs.edit().putString("baidu_cuid", value).apply()
        return value
    }

    /** 指定引擎启用的语言标签，按添加顺序；默认没有任何语言，由用户自行添加。 */
    fun languages(context: Context, engine: String): List<String> {
        val prefs = prefs(context)
        val key = languagesKey(engine)
        if (!prefs.contains(key)) {
            return emptyList()
        }
        return prefs.getString(key, "").orEmpty().split(',').filter { it.isNotBlank() }
    }

    fun setLanguages(context: Context, engine: String, tags: List<String>) {
        prefs(context).edit().putString(languagesKey(engine), tags.joinToString(",")).apply()
    }

    fun addLanguage(context: Context, engine: String, tag: String) {
        val current = languages(context, engine)
        if (current.none { it.equals(tag, ignoreCase = true) }) {
            setLanguages(context, engine, current + tag)
        }
    }

    fun removeLanguage(context: Context, engine: String, tag: String) {
        setLanguages(
            context,
            engine,
            languages(context, engine).filterNot { it.equals(tag, ignoreCase = true) }
        )
    }

    fun rate(context: Context, engine: String, tag: String): Float =
        prefs(context).getFloat("${engine}_rate_$tag", 1f)

    fun setRate(context: Context, engine: String, tag: String, value: Float) {
        prefs(context).edit().putFloat("${engine}_rate_$tag", value).apply()
    }

    fun pitch(context: Context, engine: String, tag: String): Float =
        prefs(context).getFloat("${engine}_pitch_$tag", 1f)

    fun setPitch(context: Context, engine: String, tag: String, value: Float) {
        prefs(context).edit().putFloat("${engine}_pitch_$tag", value).apply()
    }

    private fun languagesKey(engine: String): String = when (engine) {
        ENGINE_MICROSOFT -> "microsoft_languages"
        ENGINE_BAIDU -> "baidu_languages"
        else -> "local_languages"
    }
}
