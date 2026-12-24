package com.qrf.app.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.qrf.app.data.prefs.PreferenceCipher
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object AesGcmEnvelope {
    const val GCM_TAG_LENGTH_BITS = 128
    const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8
    const val MIN_IV_BYTES = 12
    const val MAX_IV_BYTES = 16

    fun pack(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size in MIN_IV_BYTES..MAX_IV_BYTES) {
            "Unexpected GCM IV length: ${iv.size}"
        }
        return ByteArray(1 + iv.size + ciphertext.size).apply {
            this[0] = iv.size.toByte()
            iv.copyInto(this, destinationOffset = 1)
            ciphertext.copyInto(this, destinationOffset = 1 + iv.size)
        }
    }

    fun unpack(payload: ByteArray): Pair<ByteArray, ByteArray> {
        require(payload.isNotEmpty()) { "Encrypted payload is empty" }
        val ivLength = payload[0].toInt() and 0xFF
        require(ivLength in MIN_IV_BYTES..MAX_IV_BYTES) {
            "Invalid GCM IV length: $ivLength"
        }
        // Empty plaintext encrypts to a 0-byte body plus the 16-byte GCM authentication tag.
        require(payload.size >= 1 + ivLength + GCM_TAG_LENGTH_BYTES) {
            "Encrypted payload is truncated"
        }
        val iv = payload.copyOfRange(1, 1 + ivLength)
        val ciphertext = payload.copyOfRange(1 + ivLength, payload.size)
        return iv to ciphertext
    }
}

/**
 * Manages the Android Keystore AES-256-GCM master key used to wrap the SQLCipher
 * database passphrase and encrypt sensitive local preferences.
 *
 * The master key intentionally uses setUserAuthenticationRequired(false) so
 * background notification capture and call screening can write while the device is locked.
 */
class KeystoreKeyManager(context: Context) : PreferenceCipher {

    private val prefs = context.applicationContext.getSharedPreferences(
        WRAP_PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private val lock = Any()
    private val secureRandom = SecureRandom()

    fun getOrCreateDbPassphrase(): ByteArray = synchronized(lock) {
        val existing = prefs.getString(KEY_WRAPPED_DB_PASSPHRASE, null)
        if (existing != null) {
            val wrapped = runCatching { Base64.decode(existing, Base64.NO_WRAP) }
                .getOrElse { cause ->
                    throw IllegalStateException("Stored database passphrase envelope is corrupt", cause)
                }
            val unwrapped = runCatching { decrypt(wrapped) }
                .getOrElse { cause ->
                    throw IllegalStateException("Failed to unwrap database passphrase from Keystore", cause)
                }
            if (unwrapped.size != DB_PASSPHRASE_LENGTH_BYTES) {
                throw IllegalStateException(
                    "Unwrapped database passphrase has unexpected length ${unwrapped.size}"
                )
            }
            return unwrapped
        }

        val passphrase = ByteArray(DB_PASSPHRASE_LENGTH_BYTES).also(secureRandom::nextBytes)
        val wrapped = encrypt(passphrase)
        val encoded = Base64.encodeToString(wrapped, Base64.NO_WRAP)
        check(prefs.edit().putString(KEY_WRAPPED_DB_PASSPHRASE, encoded).commit()) {
            "Failed to persist wrapped database passphrase"
        }
        passphrase
    }

    fun encrypt(plaintext: ByteArray): ByteArray = synchronized(lock) {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        return AesGcmEnvelope.pack(cipher.iv, cipher.doFinal(plaintext))
    }

    fun decrypt(payload: ByteArray): ByteArray = synchronized(lock) {
        val (iv, ciphertext) = AesGcmEnvelope.unpack(payload)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateMasterKey(),
            GCMParameterSpec(AesGcmEnvelope.GCM_TAG_LENGTH_BITS, iv)
        )
        return cipher.doFinal(ciphertext)
    }

    override fun encryptString(value: String): String {
        val encrypted = encrypt(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    override fun decryptString(encoded: String): String {
        val payload = Base64.decode(encoded, Base64.NO_WRAP)
        return decrypt(payload).toString(Charsets.UTF_8)
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(MASTER_KEY_SIZE_BITS)
            // Must remain false so background capture and call screening can access DB while locked.
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val MASTER_KEY_ALIAS = "qrf_master_key_v1"
        const val MASTER_KEY_SIZE_BITS = 256
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val DB_PASSPHRASE_LENGTH_BYTES = 32
        const val WRAP_PREFS_NAME = "qrf_keystore_wrap"
        const val KEY_WRAPPED_DB_PASSPHRASE = "wrapped_db_passphrase_v1"
    }
}
