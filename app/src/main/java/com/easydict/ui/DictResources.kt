package com.easydict.ui

import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.easydict.data.DictionaryManager
import java.io.ByteArrayInputStream

/**
 * MDD 资源请求处理。
 *
 * 词条 HTML 里的相对资源地址（图片、发音）会被改写成
 * `https://easydict.local/mdd/<词库>/<资源路径>`，WebView 发起请求时在这里拦截，
 * 从对应词库的 .mdd 中读取原始字节返回，避免把资源解压到磁盘。
 */
object DictResources {

    const val ORIGIN = "https://easydict.local"
    private const val HOST = "easydict.local"
    private const val PATH_PREFIX = "/mdd/"

    fun resourceUrl(dictId: String, path: String): String {
        val clean = path.trimStart('/', '\\').replace('\\', '/')
        return "$ORIGIN$PATH_PREFIX${Uri.encode(dictId)}/$clean"
    }

    fun intercept(manager: DictionaryManager, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (!url.host.equals(HOST, ignoreCase = true)) return null
        val encodedPath = url.encodedPath ?: return null
        if (!encodedPath.startsWith(PATH_PREFIX)) return null
        val rest = encodedPath.substring(PATH_PREFIX.length)
        val slash = rest.indexOf('/')
        if (slash <= 0 || slash == rest.length - 1) return notFound()
        val dictId = Uri.decode(rest.substring(0, slash))
        val path = Uri.decode(rest.substring(slash + 1))
        val bytes = manager.readResource(dictId, path) ?: return notFound()
        return WebResourceResponse(
            mimeTypeOf(path),
            null,
            200,
            "OK",
            mapOf(
                "Cache-Control" to "max-age=86400",
                "Access-Control-Allow-Origin" to "*"
            ),
            ByteArrayInputStream(bytes)
        )
    }

    private fun notFound(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        404,
        "Not Found",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0))
    )

    private fun mimeTypeOf(path: String): String {
        val ext = path.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when (ext) {
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "m4a" -> "audio/mp4"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            else -> "application/octet-stream"
        }
    }
}
