package com.gamebooster.app

import android.app.Application
import rikka.shizuku.ShizukuProvider

class GameBoosterApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Enable Shizuku multi-process support if needed
        ShizukuProvider.enableMultiProcessSupport(true)
    }
}