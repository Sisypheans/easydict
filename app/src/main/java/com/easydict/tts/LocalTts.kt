package com.easydict.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import com.easydict.data.TtsPrefs

/**
 * 本地 TTS 引擎（Android TextToSpeech）。
 *
 * 复用同一个引擎实例，按语言标签切换 Locale，并应用该语言的语速与音高。
 * 引擎初始化是异步的，初始化完成前的发音请求会排队等待；
 * 引擎或系统缺少对应语言数据时通过 onUnavailable 通知调用方，而不是静默失败。
 */
class LocalTts(context: Context) {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private var engine: TextToSpeech? = null
    private var enginePackage: String? = null
    private var initialized = false
    private var pending: Request? = null

    private data class Request(
        val text: String,
        val tag: String,
        val rate: Float,
        val pitch: Float,
        val onUnavailable: (() -> Unit)?
    )

    fun speak(
        text: String,
        tag: String,
        rate: Float,
        pitch: Float,
        onUnavailable: (() -> Unit)? = null
    ) {
        if (text.isBlank()) return
        val request = Request(text, tag, rate, pitch, onUnavailable)
        main.post {
            val target = TtsPrefs.localEngine(appContext)
            if (engine == null || enginePackage != target) {
                releaseEngine()
                createEngine(target)
            }
            // 重建引擎会清空 pending，必须在其之后登记，否则首次发音会被丢弃
            pending = request
            if (initialized) flush()
        }
    }

    fun stop() {
        main.post { runCatching { engine?.stop() } }
    }

    fun release() {
        main.post { releaseEngine() }
    }

    private fun createEngine(pkg: String) {
        enginePackage = pkg
        initialized = false
        val listener = TextToSpeech.OnInitListener { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    initialized = true
                    flush()
                } else {
                    val request = pending
                    releaseEngine()
                    request?.onUnavailable?.invoke()
                }
            }
        }
        engine = runCatching {
            if (pkg.isBlank()) TextToSpeech(appContext, listener)
            else TextToSpeech(appContext, listener, pkg)
        }.getOrNull()
    }

    private fun flush() {
        val request = pending ?: return
        val tts = engine ?: return
        pending = null
        val result = tts.setLanguage(TtsLanguages.locale(request.tag))
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            // 引擎缺少该语言数据，交由调用方提示用户
            request.onUnavailable?.invoke()
            return
        }
        tts.setSpeechRate(request.rate.coerceIn(0.3f, 2.5f))
        tts.setPitch(request.pitch.coerceIn(0.3f, 2.5f))
        tts.speak(
            request.text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "easydict-" + System.currentTimeMillis()
        )
    }

    private fun releaseEngine() {
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        enginePackage = null
        initialized = false
        pending = null
    }
}
