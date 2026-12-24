package com.danielpetty.accessibilitv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import com.danielpetty.accessibilitv.connect.speech.SpeechCheck
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.SoundCheck
import com.danielpetty.accessibilitv.core.settings.Assistant
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.SpeechServer
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import com.danielpetty.accessibilitv.home.home
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerScreensTest : RemoteControl() {
    @Test
    fun `a computer at home is connected, tried out and forgotten`() {
        val server = MockWebServer().apply { dispatcher = ComputerAtHome }
        server.start()
        val home = rule.activity.home
        home.change { Settings(assistant = Assistant(AssistantProvider.HOME_SERVER)) }
        show { MainScreen(home) }
        focus("Home computer")
        picture("computer-none")

        // This is what the page on the phone sends.
        val typed = mapOf("address" to " http://127.0.0.1/ ", "port" to "${server.port}", "password" to "", "sounds-port" to "${server.port}", "code" to "")
        assertTrue("port" in runBlocking { home.connect(typed + ("port" to "80a80")) }.orEmpty())
        assertTrue("address" in runBlocking { home.connect(typed + ("address" to " ")) }.orEmpty())
        assertFalse(home.settings.value.hub.configured)
        val refused = runBlocking { home.connect(typed + ("code" to "7KQ3M-X9PTD")) }.orEmpty()
        assertTrue(refused, "does not know this code" in refused)
        assertEquals("the rest counts anyway", Hub("127.0.0.1", speechPort = server.port, analysisPort = server.port), home.settings.value.hub)
        waitFor(hasText("The computer is ready"))
        assertTrue(isThere(hasText("ask not what your country can do for you", substring = true)))

        press(Key.DirectionRight)
        focused().assertTextContains("Change the connection", substring = true)
        picture("computer")
        home.change { it.copy(learning = it.learning.copy(nameSounds = true)) }
        focus("Turn surround sound off")
        focus("Forget this computer")
        press(Key.DirectionCenter)
        waitFor(hasText("No computer is connected"))
        focused().assertTextContains("Connect a computer", substring = true)
        assertEquals("the assistant ran on it", Settings(), home.settings.value)
        server.close()
    }

    /** Understands the same words in any sound, and knows no code. */
    private object ComputerAtHome : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.target) {
            "/v1/audio/transcriptions/realtime" -> MockResponse.Builder().webSocketUpgrade(Listener).build()
            "/api/client/pair" -> MockResponse(code = 401, body = """{"error": "invalid or expired pairing code"}""")
            else -> MockResponse(code = 404)
        }
    }

    private object Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type": "session.created"}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if ("session.update" in text) webSocket.send("""{"type": "session.updated"}""")
            if ("commit" !in text) return
            val words = "And so, my fellow Americans, ask not what your country can do for you, ask what you can do for your country."
            webSocket.send("""{"type": "conversation.item.input_audio_transcription.completed", "transcript": "$words"}""")
            webSocket.send("""{"type": "input_audio_buffer.committed"}""")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }
    }

    @Test
    fun `what the computer does is chosen with the remote control`() {
        var settings by mutableStateOf(Settings(hub = Hub("192.168.1.20"), subtitles = Subtitles(speechLanguage = "de-DE")))
        var isPaired by mutableStateOf(false)
        var surroundOff by mutableStateOf(false)
        val opened = mutableListOf<String>()
        val trouble = SpeechCheck(SpeechState.NOT_REACHABLE, "", 0.0)
        show {
            ComputerPage(
                settings, isPaired, now = null, trouble, SoundCheck(Trouble.KEY_REFUSED), surroundOff, keyStays = false,
                onOpen = { opened += it }, onSurround = { surroundOff = true }, onCheck = {}, onForget = {},
            ) { settings = it(settings) }
        }
        assertTrue(isThere(hasText("needs its larger model for German", substring = true)))
        focus("Nemotron")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(Hub("192.168.1.20", SpeechServer.WHISPER_LIVE_KIT, speechPort = 8000), settings.hub)
        assertFalse(isThere(hasText("needs its larger model", substring = true)))
        rule.runOnUiThread { settings = settings.copy(hub = settings.hub.copy(speechPort = 9000)) }
        press(Key.DirectionCenter)
        assertEquals("the same server again changes nothing", 9000, settings.hub.speechPort)
        picture("computer-trouble")
        focus("Let it say what loud sounds were")
        press(Key.DirectionCenter)
        assertEquals(listOf(Extra.PHONE_COMPUTER), opened)

        rule.runOnUiThread { isPaired = true }
        rule.waitForIdle()
        focus("Say what loud sounds were")
        press(Key.DirectionCenter)
        assertTrue(settings.learning.nameSounds)
        assertTrue(isThere(hasText("does not know this TV any more", substring = true)))
        press(Key.DirectionDown)
        focused().assertTextContains("Turn surround sound off", substring = true)
        press(Key.DirectionCenter)
        assertTrue(surroundOff)
        focused().assertTextContains("Say what loud sounds were", substring = true)
    }
}
