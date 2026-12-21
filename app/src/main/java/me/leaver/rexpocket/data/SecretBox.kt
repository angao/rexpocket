package me.leaver.rexpocket.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.Base64
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The SSH private keys and pairing credentials, sealed with a key that never leaves Android's keystore.
 *
 * The settings file is plain SharedPreferences and is included in Android's backup; a private key
 * must not be readable from either. The keystore key is not backed up, so a restored file holds
 * ciphertext nothing on the new phone can open, which the app treats as "no credentials yet".
 */
class SecretBox {
    sealed interface OpenResult {
        data class Ok(val plain: String) : OpenResult
        data object BadKey : OpenResult
        data object Transient : OpenResult
    }

    @Volatile private var cachedKey: SecretKey? = null

    private fun currentKey(): SecretKey? {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey ?: loadKey()?.also { cachedKey = it }
        }
    }

    /** Encrypts [plain], returning `""` when empty and `null` when the keystore cannot seal it. */
    fun seal(plain: String): String? {
        if (plain.isEmpty()) return ""
        return sealWith(plain, retry = true)
    }

    private fun sealWith(plain: String, retry: Boolean): String? {
        val secret = currentKey() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val iv = cipher.iv
            val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.getEncoder().encodeToString(iv + bytes)
        }.getOrElse {
            cachedKey = null
            if (retry) return sealWith(plain, retry = false)
            Log.e(TAG, "Could not encrypt an SSH credential", it)
            null
        }
    }

    /** Decrypts [sealed], distinguishing permanent key mismatch/corruption from transient keystore failures. */
    fun openResult(sealed: String): OpenResult {
        if (sealed.isEmpty()) return OpenResult.Ok("")
        if (!sealed.startsWith(PREFIX)) return OpenResult.BadKey
        val raw = runCatching { Base64.getDecoder().decode(sealed.removePrefix(PREFIX)) }
            .getOrElse { return OpenResult.BadKey }
        if (raw.size <= IV_BYTES) return OpenResult.BadKey
        return openWith(raw, retry = true)
    }

    private fun openWith(raw: ByteArray, retry: Boolean): OpenResult {
        val secret = currentKey() ?: return OpenResult.Transient
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES))
            OpenResult.Ok(String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8))
        }.getOrElse { err ->
            // An AEAD tag mismatch (AEADBadTagException extends BadPaddingException) means the
            // ciphertext was sealed by another key (e.g. restored backup), not a stale handle.
            if (err is BadPaddingException || err is IllegalArgumentException) {
                Log.w(TAG, "Could not decrypt a saved SSH credential", err)
                OpenResult.BadKey
            } else {
                cachedKey = null
                if (retry) return openWith(raw, retry = false)
                Log.w(TAG, "Could not decrypt a saved SSH credential", err)
                OpenResult.Transient
            }
        }
    }

    private fun loadKey(): SecretKey? = runCatching {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: generate()
    }.getOrElse {
        Log.e(TAG, "Android keystore is not available; SSH credentials will not be saved", it)
        null
    }

    private fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TAG = "SecretBox"
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "rexpocket-ssh"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFIX = "v1:"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
