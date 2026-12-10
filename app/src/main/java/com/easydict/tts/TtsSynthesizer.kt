package com.easydict.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.easydict.data.TtsPrefs
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 把发音合成为音频字节，供写入 Anki 卡片。
 * 语言与语速音高跟当前发音设置一致，在线引擎得到 mp3，本地引擎得到 wav。
 */
object TtsSynthesizer {

    data class Audio(val bytes: ByteArray, val extension: String, val tag: String)

    /** 同步等待合成结果，必须在后台线程调用。 */
    fun synthesize(context: Context, text: String, dictTitle: String? = null): Audio? {
        if (text.isBlank()) return null
        val app = context.applicationContext
        val (engine, tag) = TtsPrefs.enabledOrder(app).firstNotNullOfOrNull { candidate ->
            val resolved = Lang.resolve(
                text,
                TtsPrefs.languages(app, candidate),
                dictTitle
            ) ?: return@firstNotNullOfOrNull null
            candidate to resolved
        } ?: return null
        val rate = TtsPrefs.rate(app, engine, tag)
        val pitch = TtsPrefs.pitch(app, engine, tag)
        return when (engine) {
            TtsPrefs.ENGINE_MICROSOFT -> online(app, text, tag, rate, pitch)
            TtsPrefs.ENGINE_BAIDU -> baidu(app, text, tag, rate, pitch)
            else -> local(app, text, tag, rate, pitch)
        }
    }

    private fun online(context: Context, text: String, tag: String, rate: Float, pitch: Float): Audio? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<ByteArray?>()
        MicrosoftTts(context).synthesize(text, tag, rate, pitch) {
            result.set(it)
            latch.countDown()
        }
        if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) return null
        return result.get()?.let { Audio(it, "mp3", tag) }
    }

    private fun baidu(context: Context, text: String, tag: String, rate: Float, pitch: Float): Audio? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<ByteArray?>()
        BaiduTts(context).synthesize(text, tag, rate, pitch) {
            result.set(it)
            latch.countDown()
        }
        if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) return null
        return result.get()?.let { Audio(it, "mp3", tag) }
    }

    private fun local(context: Context, text: String, tag: String, rate: Float, pitch: Float): Audio? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<File?>()
        val engineRef = AtomicReference<TextToSpeech?>()
        Handler(Looper.getMainLooper()).post {
            val listener = TextToSpeech.OnInitListener { status ->
                val engine = engineRef.get()
                if (engine == null || status != TextToSpeech.SUCCESS) {
                    latch.countDown()
                    return@OnInitListener
                }
                val available = engine.setLanguage(TtsLanguages.locale(tag))
                if (available == TextToSpeech.LANG_MISSING_DATA ||
                    available == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    latch.countDown()
                    return@OnInitListener
                }
                engine.setSpeechRate(rate.coerceIn(0.3f, 2.5f))
                engine.setPitch(pitch.coerceIn(0.3f, 2.5f))
                val file = File.createTempFile("easydict-tts", ".wav", context.cacheDir)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        result.set(file)
                        latch.countDown()
                    }

                    @Deprecated("deprecated")
                    override fun onError(utteranceId: String?) {
                        latch.countDown()
                    }
                })
                engine.synthesizeToFile(text, null, file, "easydict-anki")
            }
            val pkg = TtsPrefs.localEngine(context)
            val tts = runCatching {
                if (pkg.isBlank()) TextToSpeech(context, listener)
                else TextToSpeech(context, listener, pkg)
            }.getOrNull()
            if (tts == null) latch.countDown()
            engineRef.set(tts)
        }
        val completed = latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        runCatching { engineRef.get()?.shutdown() }
        val file = if (completed) result.get() else null
        val bytes = file?.takeIf { it.length() > 0L }?.readBytes()
        file?.delete()
        return bytes?.let { Audio(it, "wav", tag) }
    }

    private const val TIMEOUT_SECONDS = 15L
}
