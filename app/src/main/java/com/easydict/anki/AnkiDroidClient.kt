package com.easydict.anki

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider

/**
 * AnkiDroid 内容提供者的封装：检测安装、权限、卡片类型与牌组，并写入笔记。
 * 读写细节参考 AnkiDroid 的 FlashCardsContract。
 */
object AnkiDroidClient {

    const val PACKAGE = "com.ichi2.anki"
    const val PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
    const val NOTE_TYPE_NAME = "EasyDict"

    private const val FIELD_SEPARATOR = "\u001f"
    private const val TAG = "AnkiDroidClient"

    private val base: Uri = Uri.parse("content://com.ichi2.anki.flashcards")

    data class NoteType(val id: Long, val name: String, val fields: List<String>)
    data class Deck(val id: Long, val name: String)

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(PACKAGE, 0)
    }.isSuccess

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** AnkiDroid 已安装、已授权且 EasyDict 卡片类型存在时才算可用。 */
    fun isReady(context: Context): Boolean =
        isInstalled(context) && hasPermission(context) && findNoteType(context) != null

    fun noteTypes(context: Context): List<NoteType> = queryNoteTypes(context).orEmpty()

    /**
     * 返回模型表的查询结果；null 表示 Provider 尚不可用（常见于 Anki 未启动或正在加载），
     * 空列表表示查询成功但还没有任何模型，不能与“缺少 EasyDict 卡片类型”混为一谈。
     */
    fun queryNoteTypes(context: Context): List<NoteType>? {
        if (!isInstalled(context) || !hasPermission(context)) return null
        val uri = Uri.withAppendedPath(base, "models")
        val result = runCatching {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
                ?: error("models query returned null")
            cursor.use {
                val idIndex = it.getColumnIndex("_id")
                val nameIndex = it.getColumnIndex("name")
                val fieldsIndex = it.getColumnIndex("field_names")
                if (idIndex < 0 || nameIndex < 0) error("models cursor is missing columns")
                val parsed = mutableListOf<NoteType>()
                while (it.moveToNext()) {
                    val fields = if (fieldsIndex >= 0) {
                        it.getString(fieldsIndex)?.split(FIELD_SEPARATOR).orEmpty()
                    } else {
                        emptyList()
                    }
                    parsed += NoteType(
                        it.getLong(idIndex),
                        it.getString(nameIndex).orEmpty(),
                        fields
                    )
                }
                parsed
            }
        }.onFailure { Log.w(TAG, "query models failed", it) }
        return result.getOrNull()
    }

    fun findNoteType(context: Context, name: String = NOTE_TYPE_NAME): NoteType? =
        noteTypes(context).firstOrNull { it.name == name }

    fun decks(context: Context): List<Deck> {
        if (!isInstalled(context) || !hasPermission(context)) return emptyList()
        val uri = Uri.withAppendedPath(base, "decks")
        val cursor = runCatching {
            context.contentResolver.query(uri, null, null, null, null)
        }.onFailure { Log.w(TAG, "query decks failed", it) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<Deck>()
        cursor.use {
            val idIndex = it.getColumnIndex("deck_id")
            val nameIndex = it.getColumnIndex("deck_name")
            if (idIndex < 0 || nameIndex < 0) return emptyList()
            while (it.moveToNext()) {
                result += Deck(it.getLong(idIndex), it.getString(nameIndex).orEmpty())
            }
        }
        return result
    }

    /** 写入一条笔记，返回笔记 id；失败返回 null。 */
    fun addNote(
        context: Context,
        noteType: NoteType,
        deckName: String,
        tags: String,
        fields: Map<String, String>
    ): Long? {
        if (!hasPermission(context)) return null
        val flds = noteType.fields.joinToString(FIELD_SEPARATOR) { fields[it].orEmpty() }
        val tagList = tags.split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }
        val values = ContentValues().apply {
            put("mid", noteType.id)
            put("flds", flds)
            put("tags", if (tagList.isEmpty()) "" else " " + tagList.joinToString(" ") + " ")
            // 允许除首字段外为空，避免用户删掉音标/释义时插入失败
            put("allow_empty", 1)
        }
        val noteUri = runCatching {
            context.contentResolver.insert(Uri.withAppendedPath(base, "notes"), values)
        }.onFailure { Log.w(TAG, "insert note failed", it) }.getOrNull() ?: return null
        val noteId = noteUri.lastPathSegment?.toLongOrNull() ?: return null

        // 卡片由笔记自动生成，只能改所属牌组（与 AnkiDroid 的 AddContentApi 一致）
        val deckId = deckId(context, deckName) ?: return noteId
        val cardsUri = Uri.withAppendedPath(noteUri, "cards")
        runCatching {
            context.contentResolver.query(cardsUri, null, null, null, null)?.use { cursor ->
                val ordIndex = cursor.getColumnIndex("ord")
                if (ordIndex < 0) return@use
                while (cursor.moveToNext()) {
                    val cardUri = Uri.withAppendedPath(cardsUri, cursor.getString(ordIndex))
                    val cardValues = ContentValues().apply { put("deck_id", deckId) }
                    context.contentResolver.update(cardUri, cardValues, null, null)
                }
            }
        }.onFailure { Log.w(TAG, "move card failed", it) }
        return noteId
    }

    /**
     * 用 app 自带的模板校准 Anki 里的卡片类型。
     *
     * 模板内容来自 assets/EasyDict.apkg，代码不生成模板：
     * 只判断 Anki 里已应用的模板版本是否与 app 当前一致，不一致才写回。
     */
    fun syncLayout(context: Context, noteType: NoteType) {
        if (!hasPermission(context)) return
        val template = AnkiTemplate.load(context, AnkiPrefs.style(context)) ?: return
        if (AnkiPrefs.templateUpToDate(context, noteType.id, template.hash) &&
            templateMatches(context, noteType.id, template)
        ) return

        val templatesUri = Uri.withAppendedPath(base, "models/${noteType.id}/templates")
        val templateUpdated = runCatching {
            context.contentResolver.update(
                Uri.withAppendedPath(templatesUri, "0"),
                ContentValues().apply {
                    // AnkiDroid API 的列名是 question_format / answer_format，不是数据库里的 qfmt / afmt
                    put("question_format", template.qfmt)
                    put("answer_format", template.afmt)
                },
                null,
                null
            )
        }.onFailure { Log.w(TAG, "update template failed", it) }.getOrNull() ?: 0

        val cssUpdated = runCatching {
            context.contentResolver.update(
                Uri.withAppendedPath(base, "models/${noteType.id}"),
                ContentValues().apply { put("css", template.css) },
                null,
                null
            )
        }.onFailure { Log.w(TAG, "update css failed", it) }.getOrNull() ?: 0

        if (templateUpdated > 0 && cssUpdated > 0) {
            AnkiPrefs.setTemplateVersion(context, noteType.id, template.hash)
        }
    }

    /** 实际读取 Anki 里的模板做比对，避免本地版本号过期导致开关不生效。 */
    private fun templateMatches(
        context: Context,
        noteTypeId: Long,
        template: AnkiTemplate.Template
    ): Boolean = runCatching {
        val formats = context.contentResolver.query(
            Uri.withAppendedPath(base, "models/$noteTypeId/templates/0"),
            arrayOf("question_format", "answer_format"),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null
        } ?: return@runCatching false
        val css = context.contentResolver.query(
            Uri.withAppendedPath(base, "models/$noteTypeId"),
            arrayOf("css"),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: return@runCatching false
        formats.first == template.qfmt &&
            formats.second == template.afmt &&
            css == template.css
    }.getOrDefault(false)

    /** 上传媒体文件，返回 Anki 媒体库里的文件名，可直接用于 [sound:] 或 img。 */
    fun insertMedia(context: Context, file: java.io.File, preferredName: String): String? {
        if (!hasPermission(context)) return null
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        // AnkiDroid 是另一个进程，读取我们的 FileProvider 前必须显式授权
        context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val result = try {
            runCatching {
                val values = ContentValues().apply {
                    put("file_uri", uri.toString())
                    put("preferred_name", preferredName)
                }
                context.contentResolver.insert(Uri.withAppendedPath(base, "media"), values)
            }.onFailure { Log.w(TAG, "insert media failed", it) }.getOrNull()
        } finally {
            context.revokeUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return result?.lastPathSegment
    }

    /** 删除导入 apkg 时用来携带卡片类型的占位笔记。 */
    fun deleteSetupNotes(context: Context) {
        if (!hasPermission(context)) return
        val notesUri = Uri.withAppendedPath(base, "notes")
        val cursor = runCatching {
            context.contentResolver.query(notesUri, arrayOf("_id"), "tag:easydict-setup", null, null)
        }.onFailure { Log.w(TAG, "query setup notes failed", it) }.getOrNull() ?: return
        val ids = mutableListOf<Long>()
        cursor.use {
            while (it.moveToNext()) ids += it.getLong(0)
        }
        ids.forEach { id ->
            runCatching {
                context.contentResolver.delete(
                    Uri.withAppendedPath(notesUri, id.toString()), null, null
                )
            }.onFailure { Log.w(TAG, "delete setup note failed", it) }
        }
    }

    /** 按名称找牌组，找不到就用该名称新建一个。 */
    private fun deckId(context: Context, name: String): Long? {
        val all = decks(context)
        all.firstOrNull { it.name == name }?.let { return it.id }
        all.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it.id }
        val values = ContentValues().apply { put("deck_name", name) }
        val uri = runCatching {
            context.contentResolver.insert(Uri.withAppendedPath(base, "decks"), values)
        }.onFailure { Log.w(TAG, "insert deck failed", it) }.getOrNull() ?: return null
        return uri.lastPathSegment?.toLongOrNull()
    }
}
