package com.easydict.data

import android.content.Context
import com.easydict.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 在线翻译调用（OpenAI 兼容的 chat/completions）。
 *
 * Index-Translate 参考 https://github.com/bilibili/Index-Translate，关闭思考链
 * （chat_template_kwargs.enable_thinking=false）。DeepSeek 使用官方 thinking 开关。
 * 返回内容里可能残留 `<think>` 块，需要剥离。
 */
object OnlineTranslator {

    fun translate(context: Context, engine: OnlineEngine, text: String): Result<String> = runCatching {
        val prompt = buildPrompt(context, engine.prompt, text)
        val payload = JSONObject()
            .put("model", engine.model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .put("max_tokens", engine.maxTokens)
            .put("stream", false)
        if (engine.id == OnlineEngines.ID_DEEPSEEK) {
            // DeepSeek 思考模式默认开启；词典解析只需最终答案，同时避免额外推理耗时。
            payload.put("thinking", JSONObject().put("type", "disabled"))
        } else {
            payload.put("temperature", engine.temperature.toDouble())
            payload.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        }

        val url = URL(engine.apiBase.trim().trimEnd('/') + "/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "Index-Translate-Client/1.0")
            if (engine.apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${engine.apiKey.trim()}")
            }
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code ${errorMessage(body)}".trim())
            }
            val content = JSONObject(body)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            val cleaned = stripThink(content)
            if (cleaned.isBlank()) throw IllegalStateException(context.getString(R.string.online_empty_result))
            cleaned
        } finally {
            conn.disconnect()
        }
    }

    private fun buildPrompt(context: Context, prompt: String, text: String): String {
        val template = prompt.ifBlank { OnlineEngines.defaultPrompt(context) }
        return if (template.contains("{{text}}")) {
            template.replace("{{text}}", text)
        } else {
            template.trimEnd() + "\n\n" + text
        }
    }

    private fun errorMessage(body: String): String {
        val message = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        return message.ifBlank { body.take(160) }
    }

    private fun stripThink(text: String): String {
        var value = text
        if (value.contains("</think>")) value = value.substringAfter("</think>")
        return value.replace("<think>", "").trim()
    }
}
