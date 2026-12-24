package com.danielpetty.accessibilitv.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.danielpetty.accessibilitv.connect.Keys
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps [Keys] encrypted with a key that never leaves the TV's own key store. If that key is lost, which happens on
 * cheap devices, nothing can be read any more, and it is as if nothing had been saved. Reading and writing take time, so
 * neither belongs on the main thread.
 */
class Secrets(context: Context) {
    private val file = File(context.filesDir, "keys")

    fun read(): Keys = try {
        val bytes = file.readBytes()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES))
        Json.decodeFromString(Keys.serializer(), cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES).decodeToString())
    } catch (e: IOException) {
        Keys()
    } catch (e: GeneralSecurityException) {
        unreadable(e)
    } catch (e: ProviderException) {
        unreadable(e)
    } catch (e: SerializationException) {
        unreadable(e)
    } catch (e: IllegalArgumentException) {
        unreadable(e)
    }

    /** False when this TV cannot keep them safe or has no room for them. Then everything is as it was. */
    fun write(keys: Keys): Boolean {
        // This works even when storage is full.
        if (keys == Keys()) return file.delete() || !file.exists()
        val plain = Json.encodeToString(Keys.serializer(), keys).toByteArray()
        // Some TVs spoil the key of the key store. A new one is as good, because everything is written anew.
        val encrypted = encrypt(plain) ?: encrypt(plain, withNewKey = true) ?: return false
        return try {
            val fresh = File(file.path + ".new")
            fresh.writeBytes(encrypted)
            fresh.renameTo(file)
        } catch (e: IOException) {
            Log.w("Secrets", "The keys could not be saved: $e")
            false
        }
    }

    private fun encrypt(plain: ByteArray, withNewKey: Boolean = false): ByteArray? = try {
        if (withNewKey) store().deleteEntry(NAME)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(plain)
        cipher.iv + encrypted
    } catch (e: IOException) {
        notEncrypted(e)
    } catch (e: GeneralSecurityException) {
        notEncrypted(e)
    } catch (e: ProviderException) {
        notEncrypted(e)
    }

    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }

    private fun key(): SecretKey {
        (store().getKey(NAME, null) as? SecretKey)?.let { return it }
        val use = KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(use) }.generateKey()
    }

    private fun unreadable(e: Exception): Keys {
        Log.w("Secrets", "The saved keys cannot be read any more: ${e.javaClass.simpleName}")
        return Keys()
    }

    private fun notEncrypted(e: Exception): ByteArray? {
        Log.w("Secrets", "The keys could not be encrypted: ${e.javaClass.simpleName}")
        return null
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val NAME = "keys"
        const val CIPHER = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
