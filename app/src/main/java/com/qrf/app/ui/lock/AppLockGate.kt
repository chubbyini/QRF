package com.qrf.app.ui.lock

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.qrf.app.R
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.ui.theme.QrfColors
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppLockPolicy {
    fun shouldEnableFlagSecure(appLockEnabled: Boolean, flagSecureEnabled: Boolean): Boolean =
        appLockEnabled && flagSecureEnabled
}

/**
 * In-memory wrong-PIN backoff tracker (5 failed tries → 30-second cooldown).
 */
class PinAttemptTracker(
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    private var consecutiveFailures = 0
    private var lockedUntilMs = 0L

    @Synchronized
    fun remainingCooldownMs(nowMs: Long): Long {
        val remaining = (lockedUntilMs - nowMs).coerceAtLeast(0L)
        if (remaining == 0L && lockedUntilMs > 0L) {
            lockedUntilMs = 0L
            consecutiveFailures = 0
        }
        return remaining
    }

    @Synchronized
    fun isLockedOut(nowMs: Long): Boolean = remainingCooldownMs(nowMs) > 0L

    @Synchronized
    fun recordFailure(nowMs: Long): Long {
        consecutiveFailures++
        if (consecutiveFailures >= maxAttempts) {
            lockedUntilMs = nowMs + cooldownMs
            return cooldownMs
        }
        return 0L
    }

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        lockedUntilMs = 0L
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 5
        const val DEFAULT_COOLDOWN_MS = 30_000L
    }
}

internal val sharedPinAttemptTracker = PinAttemptTracker()

/**
 * Salted PBKDF2-HMAC-SHA256 PIN hasher. Uses java.util.Base64 (API 26+) so hashing
 * and verification work identically on JVM unit tests and Android devices.
 */
object PinHasher {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val VERSION = "v1"
    private const val ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256
    private val secureRandom = SecureRandom()

    fun hash(pin: String): String {
        require(pin.isNotBlank()) { "PIN must not be blank" }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val derived = derive(pin.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val encoder = Base64.getEncoder()
        return "$VERSION\$$ITERATIONS\$${encoder.encodeToString(salt)}\$${encoder.encodeToString(derived)}"
    }

    fun verify(pin: String, encodedHash: String?): Boolean {
        if (pin.isBlank() || encodedHash.isNullOrBlank()) return false
        val parts = encodedHash.split('$')
        if (parts.size != 4 || parts[0] != VERSION) return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return false
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return false
        if (salt.isEmpty() || expected.isEmpty()) return false
        val actual = derive(pin.toCharArray(), salt, iterations, expected.size * 8)
        return MessageDigest.isEqual(actual, expected)
    }

    private fun derive(chars: CharArray, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray {
        val spec = PBEKeySpec(chars, salt, iterations, keyBits)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}

private fun allowedAuthenticators(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
        // biometric:1.1.0 forbids combining BIOMETRIC_STRONG with DEVICE_CREDENTIAL on API 29.
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

internal fun canAuthenticateWithDevice(context: Context): Boolean {
    val manager = BiometricManager.from(context)
    return manager.canAuthenticate(allowedAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS
}

private fun launchBiometricPrompt(
    activity: FragmentActivity,
    onUnlocked: () -> Unit,
    onAuthStateChanged: (Boolean) -> Unit,
    onError: (String?) -> Unit
) {
    val executor = ContextCompat.getMainExecutor(activity)
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            onAuthStateChanged(false)
            sharedPinAttemptTracker.reset()
            onError(null)
            onUnlocked()
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            onAuthStateChanged(false)
            if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                errorCode != BiometricPrompt.ERROR_CANCELED
            ) {
                onError(errString.toString())
            }
        }

        override fun onAuthenticationFailed() {
            // Keep authenticating=true while BiometricPrompt remains active.
            onError("Authentication not recognized")
        }
    }

    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle("Unlock QRF")
        .setSubtitle("Verify with fingerprint, face, or device PIN")
        .setAllowedAuthenticators(allowedAuthenticators())
        .build()

    onAuthStateChanged(true)
    try {
        BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
    } catch (e: Exception) {
        onAuthStateChanged(false)
        onError(e.message ?: "Unable to open biometric prompt")
    }
}

/**
 * UI gate wrapping QRF's main Compose tree. Background capture and call screening
 * services never wait on this gate.
 */
@Composable
fun AppLockGate(
    activity: FragmentActivity,
    preferences: QrfPreferences,
    isUnlocked: Boolean,
    onUnlocked: () -> Unit,
    onAuthenticatingChanged: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    val settings by preferences.settings.collectAsState()
    if (!settings.appLockEnabled || isUnlocked) {
        content()
        return
    }

    val scope = rememberCoroutineScope()
    val deviceAuthAvailable = remember(activity) { canAuthenticateWithDevice(activity) }
    val hasCustomPin = !settings.pinHash.isNullOrBlank()
    var showPinEntry by remember(hasCustomPin, deviceAuthAvailable) {
        mutableStateOf(!deviceAuthAvailable && hasCustomPin)
    }
    var pinInput by remember { mutableStateOf("") }
    var isVerifying by remember { mutableStateOf(false) }
    var cooldownRemainingMs by remember {
        mutableLongStateOf(sharedPinAttemptTracker.remainingCooldownMs(System.currentTimeMillis()))
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var autoPrompted by remember { mutableStateOf(false) }

    LaunchedEffect(cooldownRemainingMs > 0L) {
        while (true) {
            val remaining = sharedPinAttemptTracker.remainingCooldownMs(System.currentTimeMillis())
            cooldownRemainingMs = remaining
            if (remaining <= 0L) break
            delay(1_000L)
        }
    }

    LaunchedEffect(deviceAuthAvailable, settings.appLockEnabled) {
        if (deviceAuthAvailable && !autoPrompted) {
            autoPrompted = true
            launchBiometricPrompt(
                activity = activity,
                onUnlocked = onUnlocked,
                onAuthStateChanged = onAuthenticatingChanged,
                onError = { errorMessage = it }
            )
        }
    }

    val isLockedOut = cooldownRemainingMs > 0L
    val cooldownSeconds = ((cooldownRemainingMs + 999L) / 1_000L).toInt()
    val displayedError = if (isLockedOut) {
        "Too many wrong PIN attempts. Try again in ${cooldownSeconds}s."
    } else {
        errorMessage
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(QrfColors.Background)
            .safeDrawingPadding()
            .imePadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 320.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_sojourner_waymark),
                contentDescription = "Sojourner waymark",
                modifier = Modifier.size(96.dp)
            )
            Text(
                text = "QRF Locked",
                style = MaterialTheme.typography.headlineMedium,
                color = QrfColors.TextPrimary
            )
            Text(
                text = "Background capture and call screening remain active.",
                style = MaterialTheme.typography.bodyMedium,
                color = QrfColors.TextSecondary,
                textAlign = TextAlign.Center
            )

            if (displayedError != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = QrfColors.DangerSurface,
                    border = BorderStroke(1.dp, QrfColors.AccentDanger.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = displayedError,
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.AccentDanger,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (showPinEntry && hasCustomPin) {
                OutlinedTextField(
                    value = pinInput,
                    onValueChange = {
                        pinInput = it.filter(Char::isDigit).take(12)
                        errorMessage = null
                    },
                    enabled = !isVerifying && !isLockedOut,
                    label = { Text("QRF PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = QrfColors.AccentPrimary,
                        unfocusedBorderColor = QrfColors.Border,
                        focusedTextColor = QrfColors.TextPrimary,
                        unfocusedTextColor = QrfColors.TextPrimary,
                        focusedContainerColor = QrfColors.Surface,
                        unfocusedContainerColor = QrfColors.Surface,
                        focusedLabelColor = QrfColors.AccentPrimary,
                        unfocusedLabelColor = QrfColors.TextSecondary,
                        cursorColor = QrfColors.AccentPrimary
                    )
                )
                Button(
                    onClick = {
                        val candidate = pinInput
                        val storedHash = settings.pinHash
                        val nowMs = System.currentTimeMillis()
                        val remaining = sharedPinAttemptTracker.remainingCooldownMs(nowMs)
                        if (remaining > 0L) {
                            cooldownRemainingMs = remaining
                            return@Button
                        }
                        if (isVerifying) return@Button
                        isVerifying = true
                        errorMessage = null
                        scope.launch {
                            val matched = try {
                                withContext(Dispatchers.Default) {
                                    PinHasher.verify(candidate, storedHash)
                                }
                            } finally {
                                isVerifying = false
                            }
                            if (matched) {
                                sharedPinAttemptTracker.reset()
                                cooldownRemainingMs = 0L
                                pinInput = ""
                                errorMessage = null
                                onUnlocked()
                            } else {
                                val lockedMs = sharedPinAttemptTracker.recordFailure(System.currentTimeMillis())
                                cooldownRemainingMs = lockedMs
                                pinInput = ""
                                errorMessage = if (lockedMs > 0L) null else "Incorrect PIN"
                            }
                        }
                    },
                    enabled = pinInput.length >= 4 && !isVerifying && !isLockedOut,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentPrimary,
                        contentColor = QrfColors.Background
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = QrfColors.Background,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Checking…")
                    } else {
                        Text("Unlock with PIN")
                    }
                }
            }

            if (deviceAuthAvailable) {
                Button(
                    onClick = {
                        errorMessage = null
                        launchBiometricPrompt(
                            activity = activity,
                            onUnlocked = onUnlocked,
                            onAuthStateChanged = onAuthenticatingChanged,
                            onError = { errorMessage = it }
                        )
                    },
                    enabled = !isVerifying,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentPrimary,
                        contentColor = QrfColors.Background
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Unlock")
                }
            }

            if (hasCustomPin && deviceAuthAvailable) {
                OutlinedButton(
                    onClick = {
                        showPinEntry = !showPinEntry
                        errorMessage = null
                    },
                    enabled = !isVerifying,
                    border = BorderStroke(1.dp, QrfColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (showPinEntry) "Hide QRF PIN" else "Use QRF PIN",
                        color = QrfColors.TextPrimary
                    )
                }
            }

            if (!deviceAuthAvailable && !hasCustomPin) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "No device screen lock or QRF PIN is set. Configure one in Rules → Lock.",
                    style = MaterialTheme.typography.labelMedium,
                    color = QrfColors.AccentWarning,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onUnlocked,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentPrimary,
                        contentColor = QrfColors.Background
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Unlock")
                }
            }
        }
    }
}
