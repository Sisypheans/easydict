package com.easydict.anki

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * app 自带 apkg 里的卡片模板，是模板的唯一来源。
 *
 * 这里不再硬编码 qfmt/afmt/css，而是在运行时从 assets/EasyDict.apkg
 * 的 collection.anki21 中读出 EasyDict 卡片类型，交给 [AnkiDroidClient] 比对与同步。
 */
internal object AnkiTemplate {

    private const val TAG = "AnkiTemplate"
    private const val ASSET_NAME = "EasyDict.apkg"
    private const val DB_ENTRY = "collection.anki21"
    private const val NOTE_TYPE_NAME = "EasyDict"

    /** 从 apkg 读出的模板内容。 */
    data class Template(val qfmt: String, val afmt: String, val css: String) {
        /** 模板指纹，用于判断 Anki 里的是不是 app 当前携带的这一版。 */
        val hash: String by lazy {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(qfmt.toByteArray(Charsets.UTF_8))
            digest.update(afmt.toByteArray(Charsets.UTF_8))
            digest.update(css.toByteArray(Charsets.UTF_8))
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    @Volatile
    private var cached: Template? = null

    /** 读取 app 自带的模板并应用用户样式；读取失败返回 null。 */
    fun load(context: Context, style: AnkiStyle): Template? =
        base(context)?.let { style.apply(it) }

    private fun base(context: Context): Template? {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: read(context).also { cached = it }
        }
    }

    private fun read(context: Context): Template? = runCatching {
        val dbFile = extractDatabase(context) ?: return null
        val modelsJson = SQLiteDatabase.openDatabase(
            dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            db.rawQuery("select models from col", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } ?: return null

        val models = JSONObject(modelsJson)
        val model = models.keys().asSequence()
            .map { models.getJSONObject(it) }
            .firstOrNull { it.optString("name") == NOTE_TYPE_NAME }
            ?: return null
        val template = model.getJSONArray("tmpls").getJSONObject(0)
        Template(
            qfmt = template.getString("qfmt"),
            afmt = template.getString("afmt"),
            css = model.optString("css")
        )
    }.onFailure { Log.w(TAG, "read bundled template failed", it) }.getOrNull()

    /** 从 apkg（zip）里取出 collection.anki21 到缓存目录，供 SQLite 打开。 */
    private fun extractDatabase(context: Context): File? {
        val dbFile = File(context.cacheDir, "anki-template.db")
        var found = false
        ZipInputStream(context.assets.open(ASSET_NAME)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == DB_ENTRY) {
                    dbFile.outputStream().use { zip.copyTo(it) }
                    found = true
                    break
                }
            }
        }
        return dbFile.takeIf { found && it.length() > 0 }
    }
}
