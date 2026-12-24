package com.danielpetty.accessibilitv.core.storage

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * One value in one JSON file, for one writer and any number of readers in other processes.
 *
 * TVs are often switched off at the wall. A new version is therefore written beside the old one and takes its place in
 * one step, and a file that cannot be read counts as [default] instead of stopping the app.
 */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>, private val default: () -> T) {
    /**
     * Different after every [write], by whichever process. Cheap to look at. Up to Android 13 it only counts whole seconds, so
     * each version gets a second of its own.
     */
    val stamp: Long get() = file.lastModified()

    fun read(): T {
        val text = try {
            file.readText()
        } catch (e: IOException) {
            return default()
        }
        return try {
            json.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            default()
        }
    }

    @Throws(IOException::class)
    fun write(value: T) {
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".new")
        FileOutputStream(fresh).use {
            it.write(json.encodeToString(serializer, value).toByteArray())
            it.fd.sync()
        }
        fresh.setLastModified(maxOf(System.currentTimeMillis(), stamp + 1_000))
        try {
            Files.move(fresh.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(fresh.toPath(), file.toPath(), REPLACE_EXISTING)
        }
    }

    private companion object {
        /** Older and newer versions of the app must be able to read each other's files. */
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
        }
    }
}
