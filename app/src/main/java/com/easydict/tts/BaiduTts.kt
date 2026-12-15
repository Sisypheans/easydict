package com.easydict.tts

import android.content.Context
import com.easydict.R
import com.easydict.data.TtsPrefs
import com.easydict.ui.SoundPlayer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 百度云短文本在线合成（REST API）。
 *
 * 文档：https://cloud.baidu.com/doc/SPEECH/s/mlbxh7xie
 * 使用 API Key / Secret Key 换取 access_token，再以表单方式提交文本合成 mp3。
 * 文本按 GBK 字节数切分，长句也能一次朗读；音频结果缓存 7 天。
 */
class BaiduTts(context: Context) {

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val executor = Executors.newSingleThreadExecutor()

    fun speak(
        text: String,
        tag: String,
        rate: Float,
        pitch: Float,
        onResult: (Boolean) -> Unit
    ) {
        synthesize(text, tag, rate, pitch) { bytes ->
            if (bytes == null) {
                onResult(false)
            } else {
                SoundPlayer.play(appContext, bytes)
                onResult(true)
            }
        }
    }

    /** 只合成不播放；未配置密钥、网络失败或返回错误时返回 null。 */
    fun synthesize(
        text: String,
        tag: String,
        rate: Float,
        pitch: Float,
        onResult: (ByteArray?) -> Unit
    ) {
        if (text.isBlank()) {
            onResult(null)
            return
        }
        val apiKey = TtsPrefs.baiduApiKey(appContext)
        val secret = TtsPrefs.baiduSecretKey(appContext)
        if (apiKey.isBlank() || secret.isBlank()) {
            onResult(null)
            return
        }
        val per = TtsPrefs.baiduPer(appContext)
        val cacheParts = cacheKey(per, tag, rate, pitch, text)
        TtsAudioCache.get(appContext, *cacheParts)?.let {
            onResult(it)
            return
        }
        executor.execute {
            synthesizeBlocking(apiKey, secret, per, text, rate, pitch) { bytes, _ ->
                if (bytes != null) {
                    TtsAudioCache.put(appContext, bytes, *cacheParts)
                }
                onResult(bytes)
            }
        }
    }

    /**
     * 设置页测试：直接使用输入框里的密钥与音色代码，不写音频缓存，
     * 失败时回传具体错误，便于判断音色是否已开通。
     */
    fun synthesizeForTest(
        apiKey: String,
        secret: String,
        per: Int,
        text: String,
        onResult: (ByteArray?, String?) -> Unit
    ) {
        if (apiKey.isBlank() || secret.isBlank()) {
            onResult(null, appContext.getString(R.string.tts_error_keys_empty))
            return
        }
        if (text.isBlank()) {
            onResult(null, appContext.getString(R.string.tts_error_text_empty))
            return
        }
        executor.execute {
            synthesizeBlocking(apiKey, secret, per, text, 1f, 1f, onResult)
        }
    }

    private fun synthesizeBlocking(
        apiKey: String,
        secret: String,
        per: Int,
        text: String,
        rate: Float,
        pitch: Float,
        onResult: (ByteArray?, String?) -> Unit
    ) {
        val outcome = runCatching {
            val out = ByteArrayOutputStream()
            for (chunk in splitText(text)) {
                out.write(requestChunk(apiKey, secret, per, chunk, rate, pitch))
            }
            out.toByteArray()
        }
        val bytes = outcome.getOrNull()?.takeIf { it.isNotEmpty() }
        onResult(
            bytes,
            if (bytes == null) outcome.exceptionOrNull()?.message ?: appContext.getString(R.string.tts_error_synthesis) else null
        )
    }

    private fun requestChunk(
        apiKey: String,
        secret: String,
        per: Int,
        chunk: String,
        rate: Float,
        pitch: Float
    ): ByteArray {
        repeat(2) { attempt ->
            val outcome = callSynthesis(token(apiKey, secret), per, chunk, rate, pitch)
            outcome.bytes?.let { return it }
            if (outcome.invalidToken && attempt == 0) {
                TtsPrefs.clearBaiduToken(appContext)
                return@repeat
            }
            error(outcome.error.ifBlank { appContext.getString(R.string.tts_error_synthesis) })
        }
        error(appContext.getString(R.string.tts_error_synthesis))
    }

    private fun callSynthesis(
        token: String,
        per: Int,
        text: String,
        rate: Float,
        pitch: Float
    ): Outcome {
        val spd = ((rate - 0.5f) / 1.5f * 15f).roundToInt().coerceIn(0, 15)
        val pit = (5f + (pitch - 1f) * 10f).roundToInt().coerceIn(0, 15)
        // 文档建议 tex 做两次 urlencode，覆盖全部特殊字符
        val tex = encode(encode(text))
        val body = "tex=$tex&lan=zh&cuid=${encode(TtsPrefs.baiduCuid(appContext))}" +
            "&ctp=1&aue=3&tok=${encode(token)}&spd=$spd&pit=$pit&vol=5&per=$per"
        val request = Request.Builder()
            .url("https://tsn.baidu.com/text2audio")
            .post(body.toRequestBody("application/x-www-form-urlencoded; charset=utf-8".toMediaType()))
            .build()
        return client.newCall(request).execute().use { response ->
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.startsWith("audio", ignoreCase = true)) {
                val bytes = response.body?.bytes()
                if (bytes == null || bytes.isEmpty()) {
                    Outcome(null, false, appContext.getString(R.string.tts_error_audio_empty))
                } else {
                    Outcome(bytes, false, "")
                }
            } else {
                val message = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(message) }.getOrNull()
                val code = json?.optInt("err_no", -1) ?: -1
                val error = json?.optString("err_msg").orEmpty().ifBlank { message.take(120) }
                Outcome(null, code == 110 || code == 111, appContext.getString(R.string.tts_error_code, code, error))
            }
        }
    }

    private fun token(apiKey: String, secret: String): String {
        val cached = TtsPrefs.baiduToken(appContext)
        if (cached.isNotBlank() &&
            TtsPrefs.baiduTokenOwner(appContext) == apiKey &&
            TtsPrefs.baiduTokenExpires(appContext) > System.currentTimeMillis()
        ) {
            return cached
        }
        val url = "https://aip.baidubce.com/oauth/2.0/token" +
            "?grant_type=client_credentials&client_id=${encode(apiKey)}" +
            "&client_secret=${encode(secret)}"
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) error(appContext.getString(R.string.tts_error_token_http, response.code))
            val json = JSONObject(body)
            val token = json.optString("access_token")
            if (token.isBlank()) {
                error(json.optString("error_description").ifBlank { appContext.getString(R.string.tts_error_token) })
            }
            val expiresIn = json.optLong("expires_in", 2_592_000L)
            TtsPrefs.setBaiduToken(
                appContext,
                token,
                System.currentTimeMillis() + (expiresIn - 60) * 1000L,
                apiKey
            )
            return token
        }
    }

    /** 按 GBK 字节数切分，优先在空格或标点处断开，避免超过单次 1024 字节上限。 */
    private fun splitText(text: String): List<String> {
        if (gbkLength(text) <= MAX_BYTES) return listOf(text)
        val chunks = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = start
            var bytes = 0
            while (end < text.length) {
                val size = gbkLength(text[end].toString())
                if (bytes + size > MAX_BYTES) break
                bytes += size
                end++
            }
            if (end == start) end = start + 1
            if (end < text.length) {
                val cut = text.lastIndexOfAny(BREAK_CHARS, end - 1)
                if (cut > start) end = cut + 1
            }
            chunks.add(text.substring(start, end))
            start = end
        }
        return chunks
    }

    private fun gbkLength(value: String): Int =
        runCatching { value.toByteArray(charset("GBK")).size }.getOrDefault(value.length)

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun cacheKey(
        per: Int,
        tag: String,
        rate: Float,
        pitch: Float,
        text: String
    ): Array<String> = arrayOf(
        "v1", "baidu", per.toString(), tag, rate.toString(), pitch.toString(), text
    )

    private data class Outcome(val bytes: ByteArray?, val invalidToken: Boolean, val error: String)

    private companion object {
        const val MAX_BYTES = 900
        val BREAK_CHARS = charArrayOf(
            ' ', ',', '.', ';', ':', '!', '?', '\n', '\t',
            '，', '。', '；', '：', '！', '？'
        )
    }
}
