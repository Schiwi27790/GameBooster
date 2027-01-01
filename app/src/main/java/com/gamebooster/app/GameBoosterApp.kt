package com.gamebooster.app

import android.app.Application

class GameBoosterApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Shizuku's provider runs in the single app process; calling
        // ShizukuProvider.enableMultiProcessSupport(true) here is wrong for
        // this app (it marks the non-provider process as multi-process and
        // makes it skip binder requests). The provider receives the binder
        // automatically when the Shizuku server sends it.
    }
}
