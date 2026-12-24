package com.danielpetty.accessibilitv.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.danielpetty.accessibilitv.savePicture
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** For tests that go through the screens with the keys of a remote control, and leave a picture of each in build/pictures. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xlarge-long-notround-television-xhdpi-keyshidden-dpad")
abstract class RemoteControl {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(inputMode = InputMode.Keyboard))

    private lateinit var view: View

    protected fun show(content: @Composable () -> Unit) = rule.setContent {
        view = LocalView.current
        AppTheme(content)
    }

    protected fun focused() = rule.onNode(isFocused())

    protected fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    protected fun press(key: Key, times: Int = 1) = repeat(times) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** Walks down until the row or button with this text or description has the focus. */
    protected fun focus(name: String) {
        repeat(20) {
            if (isThere(isFocused() and (hasText(name, substring = true) or hasContentDescription(name)))) return
            press(if (isThere(isFocused())) Key.DirectionDown else Key.Tab)
        }
        rule.onNode(hasText(name, substring = true) or hasContentDescription(name)).assertIsFocused()
    }

    /** Waits for something that takes real time, such as an answer from a server. */
    protected fun waitFor(what: SemanticsMatcher) = rule.waitUntil(timeoutMillis = 20_000) { isThere(what) }

    protected fun isThere(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    protected fun picture(name: String) {
        rule.waitForIdle()
        rule.runOnUiThread { view.rootView.let { savePicture(name, it.width, it.height, it::draw) } }
    }
}
