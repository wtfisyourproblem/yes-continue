package org.ao3reader.core.data.online

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AO3 会话值使用 Android Keystore 中的 AES-GCM 密钥加密。 */
actual object SessionStore {
    private const val PREFS = "ao3_session_v1"
    private const val ENCRYPTED_SESSION = "encrypted_session"
    private const val USERNAME = "username"
    private const val LAST_VERIFIED = "last_verified"
    private const val KEY_ALIAS = "ao3_reader_session_aes_v1"
    private const val IV_BYTES = 12

    actual fun save(context: Context, username: String, sessionValue: String) {
        require(username.isNotBlank()) { "AO3 用户名不能为空。" }
        require(sessionValue.isNotBlank()) { "AO3 会话为空。" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val payload = cipher.iv + cipher.doFinal(sessionValue.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(USERNAME, username.trim())
            .putString(ENCRYPTED_SESSION, Base64.encodeToString(payload, Base64.NO_WRAP))
            .putLong(LAST_VERIFIED, System.currentTimeMillis())
            .apply()
    }

    actual fun username(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(USERNAME, null)

    actual fun sessionValue(context: Context): String? {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(ENCRYPTED_SESSION, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            require(bytes.size > IV_BYTES)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(128, bytes.copyOfRange(0, IV_BYTES)),
            )
            String(cipher.doFinal(bytes.copyOfRange(IV_BYTES, bytes.size)), Charsets.UTF_8)
        }.getOrElse {
            clear(context)
            null
        }
    }

    actual fun cookieHeader(context: Context): String? {
        val session = sessionValue(context) ?: return null
        return "_otwarchive_session=$session; user_credentials=1"
    }

    actual fun isSignedIn(context: Context): Boolean =
        !username(context).isNullOrBlank() && !sessionValue(context).isNullOrBlank()

    actual fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }
}
