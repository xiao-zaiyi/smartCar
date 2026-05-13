package com.august.smartcar

import android.app.Application

class SmartCarApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: SmartCarApplication
            private set
    }
}
