package com.easydict.anki

import android.content.Context
import android.util.Log
import com.easydict.tts.TtsSynthesizer
import java.io.File
import java.security.MessageDigest

/** 为卡片准备发音：按当前 TTS 语言合成音频并上传为 Anki 媒体。 */
object AnkiAudio {

    /** 合成并上传发音，返回 Audio 字段值；语言未启用或失败时返回 null。 */
    fun build(context: Context, word: String, dictTitle: String?): String? {
        val audio = runCatching { TtsSynthesizer.synthesize(context, word, dictTitle) }
            .onFailure { Log.w(TAG, "synthesize failed", it) }
            .getOrNull() ?: return null
        val name = "easydict-" + hash(word + audio.tag) + "." + audio.extension
        val file = File(context.cacheDir, name)
        val stored = runCatching {
            file.writeBytes(audio.bytes)
            AnkiDroidClient.insertMedia(context, file, name)
        }.onFailure { Log.w(TAG, "upload audio failed", it) }.getOrNull()
        file.delete()
        return if (stored.isNullOrBlank()) null else "[sound:$stored]"
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private const val TAG = "AnkiAudio"
}
