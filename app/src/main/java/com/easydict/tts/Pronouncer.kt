package com.easydict.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.easydict.data.TtsPrefs
import com.easydict.ui.SoundPlayer
import java.util.concurrent.Executors

/**
 * 发音统一入口。
 *
 * 自动发音固定走在线 / 本地 TTS；词库自带的 `sound://` 音频只在用户点击词条里的
 * 发音图标时播放。朗读语言只在用户启用的语言里选择（[Lang.resolve]），未启用对应
 * 语言时不发音，本地引擎缺少语音数据时通过 onUnavailable 回调提示，而不是静默失败。
 */
object Pronouncer {

    /** onUnavailable 的特殊值：有可用引擎，但所有引擎都合成失败。 */
    const val FAILED = "failed"

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var local: LocalTts? = null

    @Volatile
    private var microsoft: MicrosoftTts? = null

    @Volatile
    private var baidu: BaiduTts? = null

    private fun localOf(context: Context): LocalTts =
        local ?: synchronized(this) { local ?: LocalTts(context).also { local = it } }

    private fun microsoftOf(context: Context): MicrosoftTts =
        microsoft ?: synchronized(this) { microsoft ?: MicrosoftTts(context).also { microsoft = it } }

    private fun baiduOf(context: Context): BaiduTts =
        baidu ?: synchronized(this) { baidu ?: BaiduTts(context).also { baidu = it } }

    /** 查询完成后的自动发音；开关关闭时不做任何事。自动发音固定使用 TTS。 */
    fun autoSpeak(context: Context, word: String, dictTitle: String? = null) {
        if (!TtsPrefs.autoPronounce(context) || word.isBlank()) return
        // 句子不需要自动朗读，只响应页面上的发音按钮
        if (word.length > 40 && word.any { it.isWhitespace() }) return
        val appContext = context.applicationContext
        executor.execute { speakText(appContext, word, dictTitle = dictTitle) }
    }

    /**
     * 按设置里的引擎顺序依次尝试：前一个引擎没有该文本对应的已启用语言时，换下一个。
     * 纯汉字等歧义场景参考词典标题裁决。
     */
    fun speakText(
        context: Context,
        text: String,
        onUnavailable: ((String) -> Unit)? = null,
        dictTitle: String? = null
    ) {
        if (text.isBlank()) return
        val candidates = TtsPrefs.enabledOrder(context).mapNotNull { engine ->
            val tag = Lang.resolve(text, TtsPrefs.languages(context, engine), dictTitle)
                ?: return@mapNotNull null
            engine to tag
        }
        if (candidates.isEmpty()) {
            notify(onUnavailable, "")
            return
        }
        speakCandidate(context, text, candidates, 0, onUnavailable)
    }

    /** 当前引擎合成失败时继续尝试后面的引擎。 */
    private fun speakCandidate(
        context: Context,
        text: String,
        candidates: List<Pair<String, String>>,
        index: Int,
        onUnavailable: ((String) -> Unit)?
    ) {
        if (index >= candidates.size) {
            notify(onUnavailable, FAILED)
            return
        }
        val (engine, tag) = candidates[index]
        speakWithEngine(context, text, tag, engine) { ok ->
            if (!ok) speakCandidate(context, text, candidates, index + 1, onUnavailable)
        }
    }

    /** 用指定引擎与语言朗读（试听按钮走这里，确保用的是该卡片对应的引擎）。 */
    fun speakTag(
        context: Context,
        text: String,
        tag: String,
        engine: String,
        onUnavailable: ((String) -> Unit)? = null
    ) {
        if (text.isBlank()) return
        speakWithEngine(context, text, tag, engine) { ok ->
            if (!ok) notify(onUnavailable, FAILED)
        }
    }

    private fun notify(onUnavailable: ((String) -> Unit)?, tag: String) {
        if (onUnavailable == null) return
        main.post { onUnavailable(tag) }
    }

    private fun speakWithEngine(
        context: Context,
        text: String,
        tag: String,
        engine: String,
        onResult: (Boolean) -> Unit
    ) {
        val appContext = context.applicationContext
        TtsAudioCache.prune(appContext)
        val rate = TtsPrefs.rate(appContext, engine, tag)
        val pitch = TtsPrefs.pitch(appContext, engine, tag)
        // 在线引擎的回调发生在 OkHttp / 线程池里，统一切回主线程再通知调用方
        val deliver: (Boolean) -> Unit = { ok -> main.post { onResult(ok) } }
        when (engine) {
            TtsPrefs.ENGINE_MICROSOFT -> microsoftOf(appContext).speak(text, tag, rate, pitch, deliver)
            TtsPrefs.ENGINE_BAIDU -> baiduOf(appContext).speak(text, tag, rate, pitch, deliver)
            else -> localOf(appContext).speak(text, tag, rate, pitch) { deliver(false) }
        }
    }

    fun stop() {
        local?.stop()
        SoundPlayer.stop()
    }
}
