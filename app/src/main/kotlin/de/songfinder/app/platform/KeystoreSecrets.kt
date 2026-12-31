package de.songfinder.app.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Small secrets (tokens), encrypted with a key that never leaves the AndroidKeyStore. Blocking. */
class KeystoreSecrets(context: Context) : de.songfinder.core.spotify.SecretStore {
    private val prefs = context.applicationContext.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    @Synchronized override fun save(key: String, value: String) {
        val stored = try {
            encrypt(key, value)
        } catch (e: Exception) {
            // The key became unusable, e.g. after a system update: start over with a new one.
            keyStore().deleteEntry(ALIAS)
            encrypt(key, value)
        }
        prefs.edit().putString(key, stored).commit()
    }

    /** Null when missing or no longer readable; the user then has to sign in again. */
    @Synchronized override fun load(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        return try {
            val (iv, data) = stored.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val secret = keyStore().getKey(ALIAS, null) as SecretKey
            cipher(key) { init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv)) }.doFinal(data).decodeToString()
        } catch (e: Exception) { // GeneralSecurityException, but also unchecked ProviderException on some devices
            delete(key)
            null
        }
    }

    @Synchronized override fun delete(key: String) { prefs.edit().remove(key).commit() }

    private fun encrypt(name: String, value: String): String {
        val c = cipher(name) { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val data = c.doFinal(value.toByteArray())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    }

    /** The entry name is authenticated, so stored values cannot be swapped with each other. */
    private fun cipher(name: String, init: Cipher.() -> Unit) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(); updateAAD(name.toByteArray()) }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secretKey(): SecretKey = keyStore().getKey(ALIAS, null) as SecretKey?
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
            generateKey()
        }

    private companion object { const val ALIAS = "songfinder-secrets" }
}
