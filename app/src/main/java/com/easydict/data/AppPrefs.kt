package com.easydict.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** 应用级设置：主题与自动更新。 */
object AppPrefs {

    private const val NAME = "easydict_app"

    private fun prefs(context: Context) =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun themeMode(context: Context): Int =
        prefs(context).getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

    fun setThemeMode(context: Context, mode: Int) {
        prefs(context).edit().putInt("theme_mode", mode).apply()
    }

    fun autoUpdate(context: Context): Boolean =
        prefs(context).getBoolean("auto_update", true)

    fun setAutoUpdate(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("auto_update", enabled).apply()
    }

    fun lastUpdateCheck(context: Context): Long =
        prefs(context).getLong("last_update_check", 0L)

    fun setLastUpdateCheck(context: Context, time: Long) {
        prefs(context).edit().putLong("last_update_check", time).apply()
    }
}
