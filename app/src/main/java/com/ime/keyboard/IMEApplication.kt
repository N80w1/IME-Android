package com.ime.keyboard

import android.app.Application
import com.ime.keyboard.prefs.ImePreferences

class IMEApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ImePreferences(this).applyThemeMode()
    }
}
