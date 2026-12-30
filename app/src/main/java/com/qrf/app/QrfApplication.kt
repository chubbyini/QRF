package com.qrf.app

import android.app.Application
import android.os.UserManager
import com.qrf.app.data.worker.RetentionPruneWorker
import com.qrf.app.data.worker.SitrepWorker
import kotlinx.coroutines.launch

class QrfApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.backgroundScope.launch {
            runCatching { container.backupManager.cleanupOrphanTempFiles() }
            if (getSystemService(UserManager::class.java)?.isUserUnlocked != false) {
                runCatching {
                    container.database
                    container.callRepository.refreshSnapshot()
                }
            }
        }
        container.alertNotifier.ensureChannels()
        RetentionPruneWorker.scheduleDaily(this)
        SitrepWorker.scheduleDaily(this, container.preferences.sitrepTime, replaceExisting = false)
    }
}
