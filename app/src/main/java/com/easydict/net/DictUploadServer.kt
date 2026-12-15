package com.easydict.net

import android.content.Context
import android.util.Log
import com.easydict.R
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * 局域网词典上传服务：仅监听随机端口；
 * 浏览器打开页面后拖拽/选择文件，逐个以原始 body POST 流式写入应用私有目录。
 *
 * 上传文件先写 `.upload-*.tmp` 再改名（避免半截文件）；重名自动改为 name (1).ext；
 * 只接受 .mdx/.mdd/.css/.js，文件名做路径穿越与非法字符校验。
 */
class DictUploadServer(
    context: Context,
    private val listener: Listener
) {

    fun interface Listener {
        fun onFileSaved(file: File)
    }

    private val appContext = context.applicationContext
    private val uploadDir = File(appContext.filesDir, "imported")

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = Executors.newFixedThreadPool(4)
    @Volatile
    private var stopped = false
    private val nameLock = Any()

    private val pageHtml: String by lazy { loadPage() }

    val port: Int
        get() = serverSocket?.localPort ?: -1

    val isRunning: Boolean
        get() = serverSocket != null && !stopped

    val uploadsDir: File
        get() = uploadDir

    /** 绑定随机端口并开始接受连接；失败返回 false。 */
    @Synchronized
    fun start(): Boolean {
        if (serverSocket != null) return true
        uploadDir.mkdirs()
        uploadDir.listFiles()?.forEach { if (it.name.startsWith(".upload-")) it.delete() }
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(0))
            serverSocket = socket
            stopped = false
            acceptThread = Thread({ acceptLoop(socket) }, "DictUploadServer").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            Log.w("EasyDict", "upload server start failed", e)
            runCatching { serverSocket?.close() }
            serverSocket = null
            false
        }
    }

    /** 当前局域网 IPv4 地址对应的访问链接。 */
    fun urls(): List<String> {
        val currentPort = port
        if (currentPort <= 0) return emptyList()
        return localIpv4Addresses().map { "http://$it:$currentPort/" }
    }

    @Synchronized
    fun stop() {
        stopped = true
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        for (client in sockets.toList()) runCatching { client.close() }
        sockets.clear()
        workers.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed && !stopped) {
            val client = try {
                socket.accept()
            } catch (e: SocketException) {
                break
            } catch (e: IOException) {
                continue
            }
            sockets.add(client)
            try {
                workers.execute {
                    try {
                        handle(client)
                    } catch (e: Throwable) {
                        Log.w("EasyDict", "upload request failed", e)
                    } finally {
                        sockets.remove(client)
                        runCatching { client.close() }
                    }
                }
            } catch (e: RejectedExecutionException) {
                sockets.remove(client)
                runCatching { client.close() }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 60_000
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) {
            respond(output, 400, "text/plain; charset=utf-8", "Bad Request")
            return
        }
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
            if (headers.size > 64) {
                respond(output, 431, "text/plain; charset=utf-8", "Request Header Fields Too Large")
                return
            }
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        when {
            method == "GET" && (path == "/" || path == "/index.html") -> {
                respond(output, 200, "text/html; charset=utf-8", pageHtml, CSP_HEADER)
            }
            method == "GET" && path == "/favicon.ico" ->
                respond(output, 204, "text/plain; charset=utf-8", ByteArray(0))
            method == "POST" && path == "/upload" ->
                handleUpload(input, output, query, headers)
            else -> respond(output, 404, "text/plain; charset=utf-8", "Not Found")
        }
    }

    private fun handleUpload(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        query: String,
        headers: Map<String, String>
    ) {
        val rawName = queryParam(query, "name")
        val name = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        if (name.isEmpty() || name.length > 180 || !isSafeName(name)) {
            respondJson(output, 400, false, appContext.getString(R.string.upload_error_name))
            return
        }
        val lower = name.lowercase()
        if (lower.endsWith(".mdx").not() && lower.endsWith(".mdd").not() &&
            lower.endsWith(".css").not() && lower.endsWith(".js").not()
        ) {
            respondJson(output, 400, false, appContext.getString(R.string.upload_error_type))
            return
        }
        val length = headers["content-length"]?.toLongOrNull()
        if (length == null || length <= 0) {
            respondJson(output, 400, false, appContext.getString(R.string.upload_error_size))
            return
        }
        val usable = uploadDir.usableSpace
        if (usable > 0 && usable < length + 50L * 1024 * 1024) {
            respondJson(output, 507, false, appContext.getString(R.string.upload_error_space))
            return
        }
        uploadDir.mkdirs()
        val temp = File(uploadDir, ".upload-${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { out ->
                val buffer = ByteArray(64 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read < 0) throw IOException("unexpected end of stream")
                    out.write(buffer, 0, read)
                    remaining -= read
                }
                out.flush()
                out.fd.sync()
            }
        } catch (e: IOException) {
            temp.delete()
            respondJson(output, 400, false, appContext.getString(R.string.upload_error_save))
            return
        }
        val target = synchronized(nameLock) {
            val dest = uniqueFile(name)
            if (!temp.renameTo(dest)) {
                runCatching { temp.copyTo(dest, overwrite = true) }
                temp.delete()
            }
            dest
        }
        if (!target.isFile) {
            temp.delete()
            respondJson(output, 500, false, appContext.getString(R.string.upload_error_save))
            return
        }
        respondJson(output, 200, true, null, target.name)
        runCatching { listener.onFileSaved(target) }
    }

    /** 同名文件已存在时追加序号：name (1).ext。 */
    private fun uniqueFile(name: String): File {
        val direct = File(uploadDir, name)
        if (!direct.exists()) return direct
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = File(uploadDir, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun isSafeName(name: String): Boolean {
        if (name == "." || name == "..") return false
        for (ch in name) {
            if (ch.code < 0x20 || ch in "\\/:*?\"<>|") return false
        }
        return true
    }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            out.write(b)
            if (out.size() > 16 * 1024) throw IOException("header too large")
        }
        return out.toString("UTF-8")
    }

    private fun queryParam(query: String, key: String): String? {
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            val k = if (eq >= 0) part.substring(0, eq) else part
            if (k == key) {
                val value = if (eq >= 0) part.substring(eq + 1) else ""
                return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()
            }
        }
        return null
    }

    private fun respondJson(
        output: BufferedOutputStream,
        code: Int,
        ok: Boolean,
        error: String?,
        name: String? = null
    ) {
        val json = JSONObject().put("ok", ok)
        if (name != null) json.put("name", name)
        if (error != null) json.put("error", error)
        respond(output, code, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun respond(
        output: BufferedOutputStream,
        code: Int,
        contentType: String,
        body: String,
        extraHeaders: String = ""
    ) = respond(output, code, contentType, body.toByteArray(Charsets.UTF_8), extraHeaders)

    private fun respond(
        output: BufferedOutputStream,
        code: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = ""
    ) {
        val reason = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"
            507 -> "Insufficient Storage"
            else -> "Error"
        }
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append(extraHeaders)
            append("\r\n")
        }
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun loadPage(): String {
        val raw = appContext.assets.open("upload_page.html")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
        val i18n = JSONObject()
            .put("subtitle", appContext.getString(R.string.upload_page_subtitle))
            .put("dropTitle", appContext.getString(R.string.upload_page_drop_title))
            .put("dropHint", appContext.getString(R.string.upload_page_drop_hint))
            .put("pick", appContext.getString(R.string.upload_page_pick))
            .put("waiting", appContext.getString(R.string.upload_page_waiting))
            .put("uploading", appContext.getString(R.string.upload_page_uploading))
            .put("done", appContext.getString(R.string.upload_page_done))
            .put("failed", appContext.getString(R.string.upload_page_failed))
            .put("unsupported", appContext.getString(R.string.upload_page_unsupported))
            .put("network", appContext.getString(R.string.upload_page_network))
        val language = appContext.resources.configuration.locales[0].language
        return raw
            .replace("__LANG__", if (language == "zh") "zh" else "en")
            .replace("__I18N__", i18n.toString())
            .replace("__UPLOAD_URL__", "/upload")
    }

    private fun localIpv4Addresses(): List<String> {
        val result = LinkedHashSet<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (address in iface.inetAddresses) {
                    if (address is Inet4Address && !address.isLoopbackAddress &&
                        address.isSiteLocalAddress
                    ) {
                        address.hostAddress?.let { result.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result.toList()
    }

    private companion object {
        const val CSP_HEADER =
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; " +
                "style-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data:; " +
                "base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n"
    }
}
