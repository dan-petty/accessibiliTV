package com.danielpetty.accessibilitv.link

import android.os.Bundle
import android.os.Message
import android.os.Messenger
import android.os.RemoteException

/** Sends one message to the other process of this app. False when nobody is there any more. */
internal fun Messenger.sendText(text: String, answerTo: Messenger? = null): Boolean = try {
    send(Message.obtain().apply {
        data = Bundle().apply { putString(TEXT, text) }
        replyTo = answerTo
    })
    true
} catch (e: RemoteException) {
    false
}

internal val Message.text: String? get() = data.getString(TEXT)

private const val TEXT = "text"
