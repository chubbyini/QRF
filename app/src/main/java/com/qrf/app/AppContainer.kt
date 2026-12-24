package com.qrf.app

import android.content.Context
import com.qrf.app.capture.InMemoryReplyCache
import com.qrf.app.data.db.CallDao
import com.qrf.app.data.db.ConversationDao
import com.qrf.app.data.db.MessageDao
import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.db.SourceAccountDao
import com.qrf.app.data.db.TriageRuleDao
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.data.security.KeystoreKeyManager

/**
 * Lightweight manual dependency container owned by [QrfApplication].
 * Avoids Hilt/Dagger overhead while keeping persistence lazily initialized.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val keyManager: KeystoreKeyManager = KeystoreKeyManager(appContext)
    val preferences: QrfPreferences = QrfPreferences(appContext, keyManager)

    val database: QrfDatabase by lazy {
        QrfDatabase.openEncrypted(appContext, keyManager.getOrCreateDbPassphrase())
    }

    val sourceAccountDao: SourceAccountDao by lazy { database.sourceAccountDao() }
    val conversationDao: ConversationDao by lazy { database.conversationDao() }
    val messageDao: MessageDao by lazy { database.messageDao() }
    val triageRuleDao: TriageRuleDao by lazy { database.triageRuleDao() }
    val callDao: CallDao by lazy { database.callDao() }

    val replyCache: InMemoryReplyCache = InMemoryReplyCache()
    val messageRepository: MessageRepository by lazy {
        MessageRepository(database = database, preferences = preferences)
    }
}
