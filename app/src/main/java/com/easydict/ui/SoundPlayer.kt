package com.easydict.ui

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/**
 * 播放 MDD 里的发音资源（词条中用 `sound://` 链接引用）。
 * 数据先落到缓存文件，再交给 MediaPlayer；同一时刻只保留一个播放器。
 */
object SoundPlayer {

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var player: MediaPlayer? = null

    fun play(context: Context, data: ByteArray?) {
        if (data == null || data.isEmpty()) return
        val appContext = context.applicationContext
        val bytes = data
        executor.execute {
            val file = runCatching {
                File.createTempFile("easydict_sound_", ".audio", appContext.cacheDir)
                    .also { it.writeBytes(bytes) }
            }.getOrNull() ?: return@execute
            main.post { start(file) }
        }
    }

    private fun start(file: File) {
        stop()
        val mp = MediaPlayer()
        val ok = runCatching {
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            mp.start()
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { mp.release() }
            file.delete()
            return
        }
        mp.setOnCompletionListener {
            runCatching { it.release() }
            file.delete()
            if (player === it) player = null
        }
        player = mp
    }

    fun stop() {
        player?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        player = null
    }
}
