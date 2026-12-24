package com.qrf.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.qrf.app.domain.calls.PhoneNormalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Dispatches Auto-SMS replies asynchronously off the call-screening hot path.
 * Never throws, never logs phone numbers or message bodies, and enforces permission
 * and shortcode/private checks as defense in depth.
 */
open class SmsReplyGateway(
    context: Context?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val appContext: Context? = context?.applicationContext

    private val isDebuggable: Boolean
        get() = ((appContext?.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    open fun sendAsync(
        normalizedNumber: String,
        message: String,
        onResult: (Boolean) -> Unit = {}
    ) {
        scope.launch {
            val sent = sendInternal(normalizedNumber, message)
            runCatching { onResult(sent) }
        }
    }

    private fun sendInternal(normalizedNumber: String, message: String): Boolean {
        val ctx = appContext ?: return false
        if (normalizedNumber.isBlank() || message.isBlank()) return false
        if (PhoneNormalizer.isShortcodeOrPrivate(normalizedNumber)) return false

        val hasPermission = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            if (isDebuggable) {
                Log.d(TAG, "Auto-SMS skipped: SEND_SMS not granted")
            }
            return false
        }

        return runCatching {
            val smsManager = resolveSmsManager(ctx) ?: return false
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(normalizedNumber, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(normalizedNumber, null, message, null, null)
            }
            true
        }.onFailure { err ->
            if (isDebuggable) {
                Log.w(TAG, "Auto-SMS dispatch failed: ${err.javaClass.simpleName}")
            }
        }.getOrDefault(false)
    }

    private fun resolveSmsManager(context: Context): SmsManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

    companion object {
        private const val TAG = "QrfSmsGateway"
    }
}
