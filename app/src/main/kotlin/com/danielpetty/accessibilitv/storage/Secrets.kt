package com.danielpetty.accessibilitv.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keys and passwords. This is not a data class, because its text would then carry them into every log. */
@Serializable
class Keys(
    /** For Claude. */
    val claude: String = "",
    /** For the home server that turns speech into words. */
    val speech: String = "",
    /** From pairing with LocalAI, which says what a loud sound was. */
    val listening: String = "",
    /** For the language model on the home server. Blank means that [listening] is used. */
    val model: String = "",
) {
    fun with(claude: String = this.claude, speech: String = this.speech, listening: String = this.listening, model: String = this.model) =
        Keys(claude, speech, listening, model)
}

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
    } catch (e: SerializationException) {
        unreadable(e)
    } catch (e: IllegalArgumentException) {
        unreadable(e)
    }

    /** False when this TV cannot keep them safe, and then nothing is kept. */
    fun write(keys: Keys): Boolean = try {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(Json.encodeToString(Keys.serializer(), keys).toByteArray())
        val fresh = File(file.path + ".new")
        fresh.writeBytes(cipher.iv + encrypted)
        fresh.renameTo(file)
    } catch (e: IOException) {
        notKept(e)
    } catch (e: GeneralSecurityException) {
        notKept(e)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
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

    private fun notKept(e: Exception): Boolean {
        Log.w("Secrets", "The keys could not be saved: ${e.javaClass.simpleName}")
        return false
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val NAME = "keys"
        const val CIPHER = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
