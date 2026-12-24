package com.devsstream.pos

import android.app.Application
import android.util.Log
import androidx.work.Configuration

class PosApp : Application(), Configuration.Provider {
    lateinit var container: AppContainer
        private set

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(Log.INFO).build()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.start()
    }
}
