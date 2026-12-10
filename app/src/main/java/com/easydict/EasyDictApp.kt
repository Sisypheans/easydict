package com.easydict

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.easydict.data.AppPrefs

class EasyDictApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 在任意 Activity 创建前应用主题，避免切换后首帧闪烁
        AppCompatDelegate.setDefaultNightMode(AppPrefs.themeMode(this))
    }
}
