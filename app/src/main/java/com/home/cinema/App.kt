package com.home.cinema

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Cache.init(this)
        Thread { runCatching { Files.warmUp() } }.start()
        // Start connecting to the PC right away, while the home screen shows cached folders.
        if (Prefs.isConfigured()) Thread { runCatching { Smb.warmUp() } }.start()
    }
}
