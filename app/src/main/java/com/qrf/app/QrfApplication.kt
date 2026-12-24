package com.qrf.app

import android.app.Application
import com.qrf.app.data.worker.RetentionPruneWorker
import com.qrf.app.data.worker.SitrepWorker

class QrfApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.alertNotifier.ensureChannels()
        RetentionPruneWorker.scheduleDaily(this)
        SitrepWorker.scheduleDaily(this, container.preferences.sitrepTime, replaceExisting = false)
    }
}
