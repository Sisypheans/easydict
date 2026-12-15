package com.easydict

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 基于 GitHub Releases 的更新检查与安装。
 *
 * 约定：发布时创建 tag（例如 v1.1.0），并把签名后的 APK 作为 release asset 上传。
 * 客户端比较 tag 与 versionName，下载 asset 后交给系统安装器。
 */
object UpdateManager {

    const val REPO_URL = "https://github.com/Sisypheans/easydict"
    const val ISSUES_URL = "$REPO_URL/issues"

    private const val API_URL =
        "https://api.github.com/repos/Sisypheans/easydict/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    data class ReleaseInfo(
        val version: String,
        val notes: String,
        val apkUrl: String
    )

    sealed interface Result {
        data object UpToDate : Result
        data class Available(val info: ReleaseInfo) : Result
        data class Error(val message: String) : Result
    }

    fun check(context: Context, callback: (Result) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val result = runCatching {
                val info = fetchLatest(app)
                if (info != null && isNewer(info.version, BuildConfig.VERSION_NAME)) {
                    Result.Available(info)
                } else {
                    Result.UpToDate
                }
            }.getOrElse { error ->
                Result.Error(error.message ?: app.getString(R.string.error_network))
            }
            main.post { callback(result) }
        }
    }

    fun download(context: Context, info: ReleaseInfo, callback: (File?, String?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val result = runCatching {
                val dir = File(app.cacheDir, "updates").apply { mkdirs() }
                val safeVersion = info.version.replace(Regex("[^0-9A-Za-z._-]"), "_")
                val file = File(dir, "easydict-$safeVersion.apk")
                val request = Request.Builder()
                    .url(info.apkUrl)
                    .header("User-Agent", "EasyDict")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error(app.getString(R.string.error_http, response.code))
                    val body = response.body ?: error(app.getString(R.string.error_empty_response))
                    file.outputStream().use { output ->
                        body.byteStream().copyTo(output)
                    }
                }
                if (file.length() < 100_000) error(app.getString(R.string.error_incomplete_apk))
                val header = ByteArray(2)
                file.inputStream().use { it.read(header) }
                if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                    error(app.getString(R.string.error_not_apk))
                }
                file
            }
            main.post {
                callback(result.getOrNull(), result.exceptionOrNull()?.message)
            }
        }
    }

    /** @return true 表示已拉起安装器；false 表示需要用户先授予“安装未知应用”权限。 */
    fun install(context: Context, file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    private fun fetchLatest(app: Context): ReleaseInfo? {
        val request = Request.Builder()
            .url(API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "EasyDict")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) error(app.getString(R.string.error_no_release))
            if (!response.isSuccessful) error(app.getString(R.string.error_http, response.code))
            val json = JSONObject(response.body?.string().orEmpty())
            val version = json.optString("tag_name").removePrefix("v").removePrefix("V")
            if (version.isBlank()) error(app.getString(R.string.error_no_version))
            val notes = json.optString("body")
            val assets = json.optJSONArray("assets") ?: JSONArray()
            var apkUrl = ""
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url")
                    break
                }
            }
            if (apkUrl.isBlank()) error(app.getString(R.string.error_no_apk))
            return ReleaseInfo(version, notes, apkUrl)
        }
    }

    private fun isNewer(remote: String, current: String): Boolean {
        val remoteParts = versionParts(remote)
        val currentParts = versionParts(current)
        val size = maxOf(remoteParts.size, currentParts.size)
        for (index in 0 until size) {
            val left = remoteParts.getOrElse(index) { 0 }
            val right = currentParts.getOrElse(index) { 0 }
            if (left != right) return left > right
        }
        return false
    }

    private fun versionParts(version: String): List<Int> =
        Regex("\\d+").findAll(version).map { it.value.toIntOrNull() ?: 0 }.toList()
}
