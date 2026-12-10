package com.easydict.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.Executors

data class WordRecord(
    val word: String,
    val dict: String,
    val time: Long,
    /** 历史表里的累计查询次数；收藏表通过关联历史表得到。 */
    val count: Int = 0
)

class HistoryDb(context: Context) : SQLiteOpenHelper(context, "easydict.db", null, 2) {

    companion object {
        /**
         * 历史写入用进程级线程池：页面销毁时不会被取消，
         * 快速退出结果页（快捷查询、划词弹框）也能把词条记进历史。
         */
        private val writeExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE history (" +
                "word TEXT PRIMARY KEY COLLATE NOCASE, " +
                "dict TEXT NOT NULL DEFAULT '', " +
                "time INTEGER NOT NULL, " +
                "count INTEGER NOT NULL DEFAULT 1)"
        )
        db.execSQL(
            "CREATE TABLE favorites (" +
                "word TEXT PRIMARY KEY COLLATE NOCASE, " +
                "dict TEXT NOT NULL DEFAULT '', " +
                "time INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 只做增量迁移，保留用户的查询历史与收藏
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE history ADD COLUMN count INTEGER NOT NULL DEFAULT 1")
        }
    }

    fun recordHistory(word: String, dict: String) {
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            val statement = db.compileStatement(
                "UPDATE history SET dict = ?, time = ?, count = count + 1 WHERE word = ?"
            )
            statement.bindString(1, dict)
            statement.bindLong(2, now)
            statement.bindString(3, word)
            val updated = statement.executeUpdateDelete()
            if (updated == 0) {
                val values = ContentValues().apply {
                    put("word", word)
                    put("dict", dict)
                    put("time", now)
                    put("count", 1)
                }
                db.insertWithOnConflict(
                    "history",
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 异步记录历史，不绑定调用页面的生命周期。 */
    fun recordHistoryAsync(word: String, dict: String) {
        writeExecutor.execute { recordHistory(word, dict) }
    }

    fun history(limit: Int = 300): List<WordRecord> =
        query("history", limit)

    fun favorites(limit: Int = 500): List<WordRecord> =
        query("favorites", limit)

    fun deleteHistory(word: String) {
        writableDatabase.delete("history", "word = ?", arrayOf(word))
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    fun isFavorite(word: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM favorites WHERE word = ? COLLATE NOCASE LIMIT 1",
            arrayOf(word)
        ).use { it.moveToFirst() }

    /** 返回切换后是否为收藏状态。 */
    fun toggleFavorite(word: String, dict: String): Boolean {
        if (isFavorite(word)) {
            writableDatabase.delete("favorites", "word = ?", arrayOf(word))
            return false
        }
        val values = ContentValues().apply {
            put("word", word)
            put("dict", dict)
            put("time", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("favorites", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun removeFavorite(word: String) {
        writableDatabase.delete("favorites", "word = ?", arrayOf(word))
    }

    fun clearFavorites() {
        writableDatabase.delete("favorites", null, null)
    }

    /** 导入收藏；已存在的单词保持不变。返回是否新增成功。 */
    fun addFavorite(word: String, dict: String): Boolean {
        val values = ContentValues().apply {
            put("word", word)
            put("dict", dict)
            put("time", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict(
            "favorites",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    private fun query(table: String, limit: Int): List<WordRecord> {
        val sql = if (table == "favorites") {
            // 收藏列表展示的是该单词在历史里的累计查询次数
            "SELECT f.word, f.dict, f.time, COALESCE(h.count, 0) AS count " +
                "FROM favorites f LEFT JOIN history h ON h.word = f.word COLLATE NOCASE " +
                "ORDER BY f.time DESC LIMIT $limit"
        } else {
            "SELECT word, dict, time, count FROM history ORDER BY time DESC LIMIT $limit"
        }
        val result = ArrayList<WordRecord>()
        readableDatabase.rawQuery(sql, null).use { cursor ->
            val wordIndex = cursor.getColumnIndexOrThrow("word")
            val dictIndex = cursor.getColumnIndexOrThrow("dict")
            val timeIndex = cursor.getColumnIndexOrThrow("time")
            val countIndex = cursor.getColumnIndexOrThrow("count")
            while (cursor.moveToNext()) {
                result.add(
                    WordRecord(
                        word = cursor.getString(wordIndex),
                        dict = cursor.getString(dictIndex),
                        time = cursor.getLong(timeIndex),
                        count = cursor.getInt(countIndex)
                    )
                )
            }
        }
        return result
    }
}
