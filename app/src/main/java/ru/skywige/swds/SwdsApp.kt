package ru.skywige.swds

import android.app.Application

class SwdsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        MediaHub.createChannel(this)
        if (Prefs(this).paired) {
            runCatching { SyncWorker.schedule(this) }
        }
        if (Prefs(this).paired && Prefs(this).subEnabled) Thread { runCatching { LocalServer.start(this) } }.start()      // саб-сервер: офлайн-приложение на 127.0.0.1
    }
}
