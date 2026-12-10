package com.easydict.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.easydict.ui.SoundPlayer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 微软在线 TTS：使用 Edge 朗读接口实时合成音频（无需密钥）。
 *
 * 失败、超时或返回空音频时通过 [onResult] 返回 false，由调用方回退到本地引擎。
 */
class MicrosoftTts(context: Context) {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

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

    /** 只合成不播放，返回完整 mp3 字节；失败或超时返回 null。 */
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
        val voice = TtsLanguages.voice(tag)
        val cacheParts = arrayOf(
            "v1", "microsoft", voice, rate.toString(), pitch.toString(), text
        )
        TtsAudioCache.get(appContext, *cacheParts)?.let {
            onResult(it)
            return
        }
        val audio = java.io.ByteArrayOutputStream()
        val done = AtomicBoolean(false)
        val socketRef = arrayOfNulls<WebSocket>(1)
        var timeout: Runnable? = null

        fun finish(ok: Boolean) {
            if (!done.compareAndSet(false, true)) return
            timeout?.let { main.removeCallbacks(it) }
            runCatching { socketRef[0]?.close(1000, "done") }
            val bytes = synchronized(audio) {
                if (audio.size() > 0) audio.toByteArray() else null
            }
            if (ok && bytes != null) TtsAudioCache.put(appContext, bytes, *cacheParts)
            onResult(if (ok) bytes else null)
        }

        timeout = Runnable { finish(false) }
        // 长句合成耗时明显大于单词，超时时间随文本长度放宽
        val timeoutMs = (8_000L + text.length * 60L).coerceAtMost(45_000L)
        main.postDelayed(timeout, timeoutMs)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket 已连接：HTTP ${response.code}")
                webSocket.send(configMessage())
                webSocket.send(ssmlMessage(text, voice, rate, pitch))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                parseAudio(bytes.toByteArray())?.let { synchronized(audio) { audio.write(it) } }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end", ignoreCase = true)) finish(true)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(
                    TAG,
                    "WebSocket 失败：${t.javaClass.simpleName}: ${t.message}" +
                        "，HTTP=${response?.code} ${response?.message.orEmpty()}"
                )
                finish(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(true)
            }
        }

        socketRef[0] = client.newWebSocket(wssRequest(), listener)
    }

    /**
     * 微软已升级为 Sec-MS-GEC v2 校验：时间窗（5 分钟）+ 浏览器握手头缺一不可，
     * 否则握手直接返回 403。
     */
    private fun wssRequest(): Request {
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase()
        return Request.Builder()
            .url(url())
            .header("User-Agent", USER_AGENT)
            .header("Origin", ORIGIN)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()
    }

    private fun url(): String {
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val gec = EdgeGec.generateToken(fileTimeTicks())
        return "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_TOKEN&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
    }

    /** Windows 文件时间：1601-01-01 起的 100ns 数。 */
    private fun fileTimeTicks(): Long =
        (System.currentTimeMillis() + EPOCH_1601_OFFSET_MILLIS) * 10_000L

    private fun configMessage(): String =
        "X-Timestamp:${timestamp()}\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""

    private fun ssmlMessage(text: String, voice: String, rate: Float, pitch: Float): String {
        val language = voice.split('-').take(2).joinToString("-")
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$language'>" +
            "<voice name='$voice'><prosody pitch='${percent(pitch)}' rate='${percent(rate)}'>" +
            escapeXml(text) +
            "</prosody></voice></speak>"
        return "X-RequestId:$requestId\r\n" +
            "Content-Type:application/ssml+xml\r\n" +
            "X-Timestamp:${timestamp()}\r\n" +
            "Path:ssml\r\n\r\n$ssml"
    }

    /** 二进制帧：前两字节为头部长度，其后是 "Path:audio" 头，再往后才是 mp3 数据。 */
    private fun parseAudio(raw: ByteArray): ByteArray? {
        if (raw.size < 2) return null
        val headerLength = ((raw[0].toInt() and 0xFF) shl 8) or (raw[1].toInt() and 0xFF)
        val start = 2 + headerLength
        if (start >= raw.size) return null
        return raw.copyOfRange(start, raw.size)
    }

    private fun percent(value: Float): String {
        val percent = ((value - 1f) * 100f).toInt()
        return (if (percent >= 0) "+" else "") + percent + "%"
    }

    private fun timestamp(): String {
        val format = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("GMT")
        return format.format(Date())
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private companion object {
        const val TAG = "MicrosoftTts"

        /** Edge 朗读接口的公开客户端令牌。 */
        const val TRUSTED_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"

        const val SEC_MS_GEC_VERSION = "2-143.0.3650.75"

        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"

        const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"

        const val EPOCH_1601_OFFSET_MILLIS = 11_644_473_600_000L
    }
}
