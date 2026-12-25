package com.danielpetty.accessibilitv.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import com.danielpetty.accessibilitv.connect.Helpers
import com.danielpetty.accessibilitv.connect.Keys
import com.danielpetty.accessibilitv.connect.phone.PhoneField
import com.danielpetty.accessibilitv.core.assistant.AssistantCheck
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.SettingsChange
import com.danielpetty.accessibilitv.core.assistant.WishProblem
import com.danielpetty.accessibilitv.core.assistant.WishState
import com.danielpetty.accessibilitv.core.settings.Adjustment
import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.Assistant
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.home.home
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class AssistantScreensTest : RemoteControl() {
    private val claude = Settings(assistant = Assistant(AssistantProvider.CLAUDE))
    private val models = listOf(OfferedModel("claude-opus-5-6", "Claude Opus 5.6"), OfferedModel("claude-sonnet-5-6", "Claude Sonnet 5.6"), OfferedModel("claude-haiku-5-5", "Claude Haiku 5.5"))

    private fun change(words: String) = SettingsChange({ listOf(words) }) { it }

    @Test
    fun `a wish goes to the computer at home, comes back as a setting, and can be taken back`() {
        val server = MockWebServer().apply { dispatcher = ModelAtHome }
        server.start()
        val home = rule.activity.home
        home.change { Settings(assistant = Assistant(AssistantProvider.HOME_SERVER), hub = Hub("127.0.0.1", modelPort = server.port)) }
        show { MainScreen(home) }
        focus("Assistant")
        waitFor(hasText("The computer in your home is ready"))

        press(Key.DirectionRight)
        focused().assertTextContains("Say what should be different", substring = true)
        press(Key.DirectionCenter)
        focused().performTextInput("Advertisements are too loud")
        picture("write")
        focus("Send it")
        press(Key.DirectionCenter)
        waitFor(hasText("Done"))
        assertEquals(16.0, home.settings.value.ads.softenDb, 0.0)
        focused().assertTextContains("Advertisements are quieter now.", substring = true)
        picture("wish-done")

        focus("Take it back")
        press(Key.DirectionCenter)
        assertEquals(Settings().ads, home.settings.value.ads)
        focused().assertTextContains("Say what should be different", substring = true)
        back()
        focused().assertTextContains("Assistant", substring = true)
        server.close()
    }

    /** A language model that turns advertisements down, whatever it is asked. */
    private object ModelAtHome : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val asked = request.body?.utf8().orEmpty()
            val answer = when {
                request.target == "/v1/models" -> """{"data": [{"id": "gemma"}]}"""
                """"role":"tool"""" in asked ->
                    """{"choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": "Advertisements are quieter now."}}]}"""
                else ->
                    """{"choices": [{"index": 0, "finish_reason": "tool_calls", "message": {"role": "assistant", "content": null, "tool_calls": [{"id": "a", "type": "function",
                        "function": {"name": "set_ad_handling", "arguments": "{\"app\": null, \"action\": null, \"soften_db\": 16}"}}]}}]}"""
            }
            return MockResponse(body = answer)
        }
    }

    @Test
    fun `without an assistant, the page only leads to choosing one`() {
        var opened = ""
        show { AssistantPage(Settings(), Helpers(Settings(), Keys()), null, null, { it }, onWish = {}, onOpen = { opened = it }) {} }
        focus("Choose who helps")
        picture("assistant-none")
        press(Key.DirectionCenter)
        assertEquals(Extra.HELPER, opened)
    }

    @Test
    fun `what the assistant holds down by itself can be seen and taken back`() {
        var settings by mutableStateOf(
            claude.copy(
                adjustments = listOf(
                    Adjustment("Clips", onlyAds = true, db = 3.0, reason = "You turned the TV down after three advertisements."),
                    Adjustment("Films", onlyAds = false, db = 2.0, reason = "There were many sirens and alarms."),
                ),
            ),
        )
        val wishes = mutableListOf<String>()
        show {
            AssistantPage(settings, Helpers(settings, Keys("key")), AssistantCheck(models), WishState("Voices are too quiet", isBusy = false, needAgreement = listOf(change("Quiet speech: raised by 4 dB"))), { it }, { wishes += it }, {}) {
                settings = it(settings)
            }
        }
        focus("Advertisements are too loud")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(listOf("Explosions are too loud"), wishes)
        picture("assistant")
        focus("Hold down further what keeps getting through")
        press(Key.DirectionCenter)
        assertTrue(settings.learning.adjustItself)
        focus("Clips, only advertisements")
        picture("assistant-end")
        press(Key.DirectionCenter)
        assertEquals(listOf("Films"), settings.adjustments.map { it.app })
        focused().assertTextContains("Hold down further what keeps getting through", substring = true)
    }

    @Test
    fun `the assistant and its models are chosen with the remote control`() {
        var settings by mutableStateOf(Settings())
        var key by mutableStateOf("")
        var keyStays by mutableStateOf(false)
        var opened = ""
        show {
            val helpers = Helpers(settings, Keys(key))
            val check = AssistantCheck(models).takeIf { helpers.hasAssistant }
            HelperPage(settings, helpers, check, key.isNotEmpty(), keyStays, onOpen = { opened = it }, onForgetKey = { if (keyStays) key = "" else keyStays = true }, onCheck = {}) {
                settings = it(settings)
            }
        }
        focus("Nobody")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(AssistantProvider.CLAUDE, settings.assistant.provider)
        press(Key.DirectionDown)
        focused().assertTextContains("Enter a key with your phone", substring = true)
        picture("helper-key")
        press(Key.DirectionCenter)
        assertEquals(Extra.PHONE_KEY, opened)

        rule.runOnUiThread { key = "sk-ant-key" }
        rule.waitForIdle()
        focus("Model for wishes: previous")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals("claude-sonnet-5-6", settings.assistant.model)
        focus("Model for subtitles: next")
        press(Key.DirectionCenter)
        assertEquals("the one after the last is the first", "claude-opus-5-6", settings.assistant.captionModel)
        picture("helper")

        press(Key.DirectionUp, times = 3)
        focused().assertTextContains("Forget the key", substring = true)
        press(Key.DirectionCenter)
        assertTrue(isThere(hasText("nothing was forgotten", substring = true)))
        focus("Forget the key")
        press(Key.DirectionCenter)
        focused().assertTextContains("Enter a key with your phone", substring = true)
    }

    @Test
    fun `whatever could be louder waits for a yes`() {
        val louder = change("Protection: gentle")
        var wish by mutableStateOf(WishState("I want more drama"))
        val agreed = mutableListOf<SettingsChange>()
        var repeated = 0
        val trouble = "Films sends its sound past the protection. Loud sounds in this app are not held down."
        show { WishPage(wish, atHome = false, Settings(), trouble, onAgree = { agreed += it }, onUndo = {}, onRepeat = { repeated++ }) }
        picture("wish-busy")
        rule.runOnUiThread { wish = wish.copy(isBusy = false, reply = "I can let more of the drama through. Sudden sounds would then stand out more.", needAgreement = listOf(louder)) }
        focus("Protection: gentle")
        picture("wish-agree")
        press(Key.DirectionCenter)
        assertEquals(listOf(louder), agreed)
        focused().assertTextContains("I can let more of the drama through", substring = true)
        assertFalse(isThere(hasText(trouble)))
        rule.runOnUiThread { wish = wish.copy(reply = "Explosions are held down more firmly now.", needAgreement = emptyList(), done = listOf(change("Protection: strong"))) }
        rule.waitForIdle()
        assertTrue("the change does nothing in that app", isThere(hasText(trouble)))
        picture("wish-trouble")
        val noChange = hasText("All settings are as they were", substring = true)
        assertFalse(isThere(noChange))
        rule.runOnUiThread { wish = WishState("Explosions are too loud", isBusy = false, reply = "I have set the protection to strong.") }
        rule.waitForIdle()
        assertTrue("whatever the assistant claims", isThere(hasText("Nothing was changed")) && isThere(noChange))
        picture("wish-answer")
        val sameForOne = Settings(apps = mapOf("youtube" to AppRule(adSoftenDb = Settings().ads.softenDb)))
        rule.runOnUiThread { wish = wish.copy(reply = "Advertisements in YouTube are quieter now.", done = listOf(louder), before = Settings(), after = sameForOne) }
        rule.waitForIdle()
        assertTrue(isThere(hasText("nothing sounds different", substring = true)))
        rule.runOnUiThread { wish = WishState("I want more drama", isBusy = false, problem = WishProblem.NOT_REACHABLE) }
        rule.waitForIdle()
        assertFalse(isThere(noChange))
        assertTrue("nobody else says so when the assistant does not answer", isThere(hasText(trouble)))
        focus("Try again")
        picture("wish-problem")
        press(Key.DirectionCenter)
        assertEquals(1, repeated)
    }

    @Test
    fun `a phone can read the code from the screen`() {
        show { PhonePage("A key for Claude", "You can make a key at platform.claude.com, under \"API keys\".", listOf(PhoneField("key", "Key")), InetAddress::getLoopbackAddress) { null } }
        val code = hasContentDescription("Code for the camera of a phone")
        waitFor(code)
        picture("phone")
        val screen = BitmapFactory.decodeFile("build/pictures/phone.png")
        val colours = IntArray(screen.width * screen.height).also { screen.getPixels(it, 0, screen.width, 0, 0, screen.width, screen.height) }
        // Each code is different. On a whole screen, this reader misses one in eighty that newer ones read, so it gets only the code.
        val place = rule.onNode(code).fetchSemanticsNode().boundsInWindow.deflate(8f)
        val picture = RGBLuminanceSource(screen.width, screen.height, colours).crop(place.left.toInt(), place.top.toInt(), place.width.toInt(), place.height.toInt())
        val address = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(picture)), mapOf(DecodeHintType.PURE_BARCODE to true)).text
        assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/#[\\w-]{43}").matches(address))
    }

    @Test
    fun `without a network there is nothing to scan`() {
        var isConnected = false
        show { PhonePage("Write it on your phone", "In your own words.", listOf(PhoneField("wish", "Wish")), { InetAddress.getLoopbackAddress().takeIf { isConnected } }) { null } }
        waitFor(hasText("Try again"))
        picture("phone-no-network")
        focus("Try again")
        isConnected = true
        press(Key.DirectionCenter)
        waitFor(hasContentDescription("Code for the camera of a phone"))
    }
}
