package com.pekispace.pekifile

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        applyTheme(Prefs(this).theme)
        DynamicColors.applyToActivitiesIfAvailable(this)
    }

    companion object {
        /** 0 podle systému, 1 světlý, 2 tmavý */
        fun applyTheme(mode: Int) {
            AppCompatDelegate.setDefaultNightMode(
                when (mode) {
                    1 -> AppCompatDelegate.MODE_NIGHT_NO
                    2 -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
        }
    }
}
