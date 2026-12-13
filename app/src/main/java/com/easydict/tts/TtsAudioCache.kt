package com.easydict.tts

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * 在线语音合成的本地音频缓存，保留 7 天。
 *
 * 键由引擎、语言、语速、音高与文本共同决定；读取和写入时都会顺手清理过期文件，
 * 因此不需要额外的定时任务。
 */
object TtsAudioCache {

    private const val TTL_MS = 7L * 24 * 60 * 60 * 1000
    private const val DIR = "tts"

    fun get(context: Context, vararg parts: String): ByteArray? {
        val file = fileOf(context, parts) ?: return null
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > TTL_MS) {
            file.delete()
            return null
        }
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun put(context: Context, bytes: ByteArray, vararg parts: String) {
        if (bytes.isEmpty()) return
        val file = fileOf(context, parts) ?: return
        runCatching {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
        prune(context)
    }

    /** 删除超过 7 天的缓存文件。 */
    fun prune(context: Context) {
        val dir = File(context.applicationContext.cacheDir, DIR)
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > TTL_MS) file.delete()
        }
    }

    /** 清空全部音频缓存，返回释放的字节数。 */
    fun clear(context: Context): Long {
        val dir = File(context.applicationContext.cacheDir, DIR)
        var freed = 0L
        dir.listFiles()?.forEach { file ->
            freed += file.length()
            runCatching { file.delete() }
        }
        return freed
    }

    private fun fileOf(context: Context, parts: Array<out String>): File? {
        val dir = File(context.applicationContext.cacheDir, DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return File(dir, sha256(parts.joinToString("\u0000")) + ".audio")
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) out.append("%02x".format(byte.toInt() and 0xFF))
        return out.toString()
    }
}
