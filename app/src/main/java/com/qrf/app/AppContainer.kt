package com.qrf.app

import android.content.Context
import com.qrf.app.capture.InMemoryReplyCache
import com.qrf.app.capture.NotificationHealthMonitor
import com.qrf.app.capture.QrfAlertNotifier
import com.qrf.app.capture.QrfKeepAliveService
import com.qrf.app.capture.SmsReplyGateway
import com.qrf.app.capture.WhatsAppCallSilencer
import com.qrf.app.data.db.CallDao
import com.qrf.app.data.db.ConversationDao
import com.qrf.app.data.db.MessageDao
import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.db.SourceAccountDao
import com.qrf.app.data.db.TriageRuleDao
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.CallRepository
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.data.security.BackupManager
import com.qrf.app.data.security.BackupTempCleaner
import com.qrf.app.data.security.KeystoreKeyManager
import com.qrf.app.data.worker.SitrepStore
import com.qrf.app.data.worker.SitrepWorker
import com.qrf.app.ui.edge.LazyEdgePanelService
import com.qrf.app.ui.widget.SojournerWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight manual dependency container owned by [QrfApplication].
 * Avoids Hilt/Dagger overhead while keeping persistence lazily initialized and
 * atomically swappable during encrypted backup restore.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val keyManager: KeystoreKeyManager = KeystoreKeyManager(appContext)
    val preferences: QrfPreferences = QrfPreferences(appContext, keyManager)
    val sitrepStore: SitrepStore = SitrepStore(appContext, keyManager)

    private val dbGraphLock = Any()
    @Volatile
    private var dbGraph: DbGraph? = null
    private val _databaseVersion = MutableStateFlow(0)
    val databaseVersion: StateFlow<Int> = _databaseVersion.asStateFlow()

    private class DbGraph(
        appContext: Context,
        keyManager: KeystoreKeyManager,
        preferences: QrfPreferences
    ) {
        val database: QrfDatabase =
            QrfDatabase.openEncrypted(appContext, keyManager.getOrCreateDbPassphrase())
        val sourceAccountDao: SourceAccountDao = database.sourceAccountDao()
        val conversationDao: ConversationDao = database.conversationDao()
        val messageDao: MessageDao = database.messageDao()
        val triageRuleDao: TriageRuleDao = database.triageRuleDao()
        val callDao: CallDao = database.callDao()
        val messageRepository: MessageRepository = MessageRepository(
            database = database,
            preferences = preferences,
            onDataChanged = {
                if (!preferences.settings.value.appLockEnabled) {
                    SojournerWidgetProvider.refreshAll(appContext)
                }
            }
        )
        val callRepository: CallRepository = CallRepository(
            callDao = callDao,
            preferences = preferences,
            appContext = appContext
        )
    }

    private fun currentDbGraph(): DbGraph {
        val existing = dbGraph
        if (existing != null) return existing
        return synchronized(dbGraphLock) {
            dbGraph ?: run {
                BackupTempCleaner.recoverPendingRestoreIfNeeded(
                    appContext.getDatabasePath(QrfDatabase.DATABASE_NAME)
                )
                DbGraph(appContext, keyManager, preferences).also { dbGraph = it }
            }
        }
    }

    val database: QrfDatabase get() = currentDbGraph().database
    val sourceAccountDao: SourceAccountDao get() = currentDbGraph().sourceAccountDao
    val conversationDao: ConversationDao get() = currentDbGraph().conversationDao
    val messageDao: MessageDao get() = currentDbGraph().messageDao
    val triageRuleDao: TriageRuleDao get() = currentDbGraph().triageRuleDao
    val callDao: CallDao get() = currentDbGraph().callDao

    val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val replyCache: InMemoryReplyCache = InMemoryReplyCache()
    val alertNotifier: QrfAlertNotifier = QrfAlertNotifier(appContext, preferences)
    val notificationHealthMonitor: NotificationHealthMonitor = NotificationHealthMonitor(appContext)
    val messageRepository: MessageRepository get() = currentDbGraph().messageRepository
    val smsReplyGateway: SmsReplyGateway by lazy {
        SmsReplyGateway(context = appContext, scope = backgroundScope)
    }
    val whatsAppCallSilencer: WhatsAppCallSilencer by lazy {
        WhatsAppCallSilencer(context = appContext, scope = backgroundScope)
    }
    val callRepository: CallRepository get() = currentDbGraph().callRepository

    /**
     * Runs [block] while holding [dbGraphLock] against the open database without
     * closing Room, using reflection, or mutating [_databaseVersion], [replyCache],
     * or [sitrepStore].
     */
    fun <T> withDatabaseQuiesced(block: () -> T): T = synchronized(dbGraphLock) {
        block()
    }

    val backupManager: BackupManager = BackupManager(
        context = appContext,
        keyManager = keyManager,
        preferences = preferences,
        databaseProvider = { database },
        withDatabaseQuiesced = { block -> withDatabaseQuiesced(block) },
        withDatabaseClosed = { block ->
            val committed = synchronized(dbGraphLock) {
                val old = dbGraph
                dbGraph = null
                replyCache.clear()
                runCatching { old?.database?.close() }
                block()
            }
            _databaseVersion.value += 1
            if (committed) {
                sitrepStore.clear()
                SitrepWorker.scheduleDaily(appContext, preferences.sitrepTime, replaceExisting = true)
                LazyEdgePanelService.syncServiceState(
                    appContext,
                    enabled = preferences.settings.value.edgePanelEnabled
                )
                QrfKeepAliveService.syncServiceState(
                    appContext,
                    enabled = preferences.settings.value.backgroundKeepAliveEnabled
                )
                SojournerWidgetProvider.refreshAll(appContext)
            }
            committed
        }
    )
}
