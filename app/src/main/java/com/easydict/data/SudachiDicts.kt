package com.easydict.data

import android.content.Context
import com.easydict.R
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * SudachiDict 内置词典的下载、存储与选择。
 *
 * 词典不随 APK 分发，用户按需下载 small / core / full；各档独立存放，
 * 可同时存在并随时切换当前启用的一档（见 [SudachiTokenizer]）。
 */
object SudachiDicts {

    enum class Type(val key: String, val downloadMb: String, val extractedMb: String) {
        SMALL("small", "40.5", "110"),
        CORE("core", "73.4", "193"),
        FULL("full", "131.1", "350");

        companion object {
            fun from(key: String?): Type? = entries.firstOrNull { it.key == key }
        }
    }

    enum class Source(val key: String) {
        GITHUB("github"),
        OFFICIAL("official"),
        MIRROR("mirror");

        companion object {
            fun from(key: String?): Source? = entries.firstOrNull { it.key == key }
        }
    }

    data class DictState(
        val type: Type,
        val installed: Boolean,
        val version: String?,
        val active: Boolean
    )

    private const val PREFS = "easydict_sudachi"
    private const val KEY_ACTIVE = "active_type"
    private const val KEY_SOURCE = "download_source"
    private const val KEY_VERSION_PREFIX = "version_"

    private const val GITHUB_REPO = "WorksApplications/SudachiDict"
    private const val GITHUB_LATEST = "https://github.com/$GITHUB_REPO/releases/latest"
    private const val GITHUB_DOWNLOAD = "https://github.com/$GITHUB_REPO/releases/download"
    private const val MIRROR_PREFIX = "https://ghproxy.net/"
    private const val S3_BASE = "https://sudachi.s3.ap-northeast-1.amazonaws.com"
    private const val S3_LIST = "$S3_BASE/?list-type=2&prefix=sudachidict/v1/"
    private const val S3_FILES = "$S3_BASE/sudachidict/v1"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
    private val redirectClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun directory(context: Context): File = File(context.applicationContext.filesDir, "sudachi")

    fun dicFile(context: Context, type: Type): File =
        File(File(directory(context), type.key), "system_${type.key}.dic")

    fun installedVersion(context: Context, type: Type): String? {
        if (!dicFile(context, type).isFile) return null
        return prefs(context).getString(KEY_VERSION_PREFIX + type.key, null).orEmpty()
    }

    /** 当前启用的词典档位；词典文件被外部清理后视为未启用。 */
    fun activeType(context: Context): Type? {
        val type = Type.from(prefs(context).getString(KEY_ACTIVE, null)) ?: return null
        return type.takeIf { dicFile(context, it).isFile }
    }

    fun activeFile(context: Context): File? = activeType(context)?.let { dicFile(context, it) }

    fun states(context: Context): List<DictState> {
        val active = activeType(context)
        return Type.entries.map { type ->
            DictState(
                type = type,
                installed = dicFile(context, type).isFile,
                version = installedVersion(context, type),
                active = active == type
            )
        }
    }

    fun setActive(context: Context, type: Type) {
        prefs(context).edit().putString(KEY_ACTIVE, type.key).apply()
        SudachiTokenizer.release()
    }

    fun source(context: Context): Source =
        Source.from(prefs(context).getString(KEY_SOURCE, null)) ?: Source.GITHUB

    fun setSource(context: Context, source: Source) {
        prefs(context).edit().putString(KEY_SOURCE, source.key).apply()
    }

    fun remove(context: Context, type: Type) {
        val file = dicFile(context, type)
        file.delete()
        file.parentFile?.delete()
        val edit = prefs(context).edit().remove(KEY_VERSION_PREFIX + type.key)
        if (prefs(context).getString(KEY_ACTIVE, null) == type.key) edit.remove(KEY_ACTIVE)
        edit.apply()
        SudachiTokenizer.release()
    }

    /** 远端版本号（如 20261015）是否比本地新；无法解析时返回 false。 */
    fun isNewer(remote: String, local: String?): Boolean {
        if (local.isNullOrBlank()) return true
        val remoteDate = remote.toLongOrNull() ?: return remote > local
        val localDate = local.toLongOrNull() ?: return remote > local
        return remoteDate > localDate
    }

    /** 阻塞调用：从所选下载源解析最新词典版本号。 */
    @Throws(IOException::class)
    fun latestVersion(source: Source): String = when (source) {
        Source.OFFICIAL -> latestFromS3()
        Source.GITHUB -> latestFromRedirect(GITHUB_LATEST)
        Source.MIRROR -> latestFromRedirect(MIRROR_PREFIX + GITHUB_LATEST)
    }

    /**
     * releases/latest 会 302 到 /releases/tag/v20261015，从 Location 里取版本号，
     * 不依赖有速率限制的 GitHub API。
     */
    private fun latestFromRedirect(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "EasyDict").build()
        redirectClient.newCall(request).execute().use { response ->
            val location = response.header("Location").orEmpty()
            val version = TAG_PATTERN.find(location)?.groupValues?.getOrNull(1)
            if (version.isNullOrBlank()) {
                throw IOException("HTTP ${response.code}")
            }
            return version
        }
    }

    private fun latestFromS3(): String {
        val request = Request.Builder().url(S3_LIST).header("User-Agent", "EasyDict").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body?.string().orEmpty()
            val versions = S3_REGEX.findAll(body).map { it.groupValues[1] }.toList()
            val latest = versions.maxWithOrNull(compareBy { it.toLongOrNull() ?: 0L })
                ?: throw IOException("no dictionary listed")
            return latest
        }
    }

    fun downloadUrl(type: Type, version: String, source: Source): String {
        val file = "sudachi-dictionary-$version-${type.key}.zip"
        return when (source) {
            Source.GITHUB -> "$GITHUB_DOWNLOAD/v$version/$file"
            Source.MIRROR -> MIRROR_PREFIX + "$GITHUB_DOWNLOAD/v$version/$file"
            Source.OFFICIAL -> "$S3_FILES/$file"
        }
    }

    /**
     * 阻塞下载并解压安装一份词典。
     *
     * @param onProgress 已下载字节数与总字节数（总长未知时为 -1），在调用线程回调。
     */
    @Throws(IOException::class)
    fun download(
        context: Context,
        type: Type,
        version: String,
        source: Source,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        onExtracting: () -> Unit = {}
    ) {
        val app = context.applicationContext
        val url = downloadUrl(type, version, source)
        val request = Request.Builder().url(url).header("User-Agent", "EasyDict").build()
        val temp = File(app.cacheDir, "sudachi-${type.key}.zip")
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw IOException(app.getString(R.string.sudachi_error_empty))
                val total = body.contentLength()
                temp.outputStream().use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                        }
                    }
                }
            }
            onExtracting()
            extract(app, type, temp)
            prefs(app).edit().putString(KEY_VERSION_PREFIX + type.key, version).apply()
            SudachiTokenizer.release()
        } finally {
            temp.delete()
        }
    }

    /** 解压 zip 中唯一的 system_*.dic 到该档位目录，先写临时文件再替换。 */
    private fun extract(context: Context, type: Type, zip: File) {
        val target = dicFile(context, type)
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, target.name + ".part")
        var found = false
        try {
            ZipInputStream(zip.inputStream().buffered()).use { input ->
                var entry = input.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && name.endsWith(".dic") &&
                        name.substringAfterLast('/').startsWith("system_")
                    ) {
                        partial.outputStream().buffered().use { output ->
                            input.copyTo(output, 64 * 1024)
                        }
                        found = true
                        input.closeEntry()
                        break
                    }
                    input.closeEntry()
                    entry = input.nextEntry
                }
            }
            if (!found || partial.length() < 1024) throw IOException()
            if (target.exists()) target.delete()
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
        } catch (e: Exception) {
            partial.delete()
            throw IOException(context.getString(R.string.sudachi_error_archive), e)
        }
    }

    private val TAG_PATTERN = Regex("/releases/tag/v?([0-9][0-9A-Za-z._-]*)")
    private val S3_REGEX = Regex("sudachi-dictionary-(\\d{8})-")
}
