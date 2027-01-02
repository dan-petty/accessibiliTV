package com.danielpetty.accessibilitv.guard

import android.accessibilityservice.AccessibilityService
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.TextView
import com.danielpetty.accessibilitv.core.guard.CheckStep
import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.warning
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import com.danielpetty.accessibilitv.core.subtitle.CaptionLine
import com.danielpetty.accessibilitv.core.subtitle.charsPerLine
import com.danielpetty.accessibilitv.savePicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xlarge-long-notround-television-xhdpi-keyshidden-dpad")
class OverlayTest {
    class Service : AccessibilityService() {
        override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
        override fun onInterrupt() = Unit
    }

    private val service = Robolectric.buildService(Service::class.java).create().get()
    private val overlay = Overlay(service) {}
    private val siren = CaptionFrame(listOf(CaptionLine("[siren]", isSound = true), CaptionLine("Somebody has to go out there", tentative = "and look")))

    @Test
    fun `subtitles sit where they are wanted, in the size that is wanted, and go away by themselves`() {
        overlay.showSubtitles(siren, Subtitles())
        val lines = lines()
        assertEquals(listOf("[siren]", "Somebody has to go out there and look"), lines.map { it.text.toString() })
        assertTrue(params().gravity and Gravity.BOTTOM == Gravity.BOTTOM)
        // The remote control belongs to the film.
        assertTrue(params().flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        val size = lines[1].textSize
        picture("subtitles")

        overlay.showSubtitles(siren, Subtitles(textScale = 2.0, atTop = true, backgroundOpacity = 1.0))
        assertEquals(2 * size, lines()[1].textSize, 0.5f)
        assertTrue(params().gravity and Gravity.TOP == Gravity.TOP)

        ShadowLooper.idleMainLooper(9, TimeUnit.SECONDS)
        assertTrue("whoever makes the subtitles has fallen silent", windows().isEmpty())
    }

    @Test
    fun `a full line stays in one row in every size`() {
        val text = "Somebody has to go out there and look at what is left of it"
        for (scale in listOf(0.75, 1.0, 1.5, 1.75, 2.0)) for (pace in CaptionPace.entries) {
            val style = Subtitles(textScale = scale, pace = pace)
            overlay.showSubtitles(CaptionFrame(listOf(CaptionLine(text.take(style.charsPerLine())))), style)
            layOut()
            assertEquals("$scale, $pace", 1, lines().single().lineCount)
        }
    }

    @Test
    fun `live words stay where they are when more follow`() {
        val words = listOf("And", "And so", "And so my fellow Americans", "And so my fellow Americans ask not")
        fun places(pace: CaptionPace) = words.map { text ->
            overlay.showSubtitles(CaptionFrame(listOf(CaptionLine(text))), Subtitles(pace = pace))
            layOut()
            placeOf(lines().single())
        }
        val live = places(CaptionPace.LIVE)
        assertEquals(1, live.map { it.left }.distinct().size)
        assertEquals(1, live.map { it.bottom }.distinct().size)
        val middle = windows().single().width / 2f
        places(CaptionPace.CALM).forEach { assertEquals(middle, it.exactCenterX(), 1f) }
    }

    @Test
    fun `a notice stays for as long as it takes to read it`() {
        fun secondsShown(text: String): Int {
            overlay.showNotice(text)
            return generateSequence(0) { it + 1 }.first { second ->
                if (second > 0) ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                windows().isEmpty()
            }
        }
        assertEquals(8, secondsShown("Subtitles need your permission again. Open accessibiliTV to give it."))
        val long = GuardStatus(coverage = Coverage.BYPASSED, isInput = true, volumeLowered = true, isLoweringDoubtful = true).warning("")
        // Most people read subtitles with 15 letters in a second.
        assertTrue("$long", secondsShown(long) in 2 + long.length / 15..5 + long.length / 15)
    }

    @Test
    fun `every answer of the sound check can be read`() {
        overlay.showCheck(CheckStep.ASK, "Netflix")
        layOut()
        val answers = lines().filterIsInstance<Button>()
        assertEquals(3, answers.size)
        answers.forEach {
            assertEquals(it.text.toString(), 1, it.lineCount)
            assertTrue(it.text.toString(), placeOf(it).right <= windows().single().width)
        }
    }

    private fun windows(): List<View> = (shadowOf(service.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl).views
    private fun params() = windows().single().layoutParams as WindowManager.LayoutParams
    private fun lines(): List<TextView> = textsIn(windows().single()).filter { it.visibility == View.VISIBLE }
    private fun textsIn(view: View): List<TextView> = if (view is ViewGroup) List(view.childCount) { textsIn(view.getChildAt(it)) }.flatten() else listOf(view as TextView)
    private fun placeOf(view: View) = Rect(0, 0, view.width, view.height).also { (windows().single() as ViewGroup).offsetDescendantRectToMyCoords(view, it) }

    /** Gives the window the size that Android would give it. */
    private fun layOut() {
        val window = windows().single()
        val screen = service.resources.displayMetrics
        val width = params().width.let { if (it == WindowManager.LayoutParams.MATCH_PARENT) screen.widthPixels else it }
        assertTrue("Android would choose a width of its own", width > 0)
        window.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(screen.heightPixels, View.MeasureSpec.AT_MOST))
        window.layout(0, 0, window.measuredWidth, window.measuredHeight)
    }

    /** Subtitles over something like an evening sky. */
    private fun picture(name: String) {
        val window = windows().single()
        val screen = service.resources.displayMetrics
        val width = screen.widthPixels
        val height = screen.heightPixels
        layOut()
        savePicture(name, width, height) { canvas ->
            val sky = LinearGradient(0f, 0f, 0f, height.toFloat(), intArrayOf(0xFF1D2B53.toInt(), 0xFF7E5A83.toInt(), 0xFFE8A87C.toInt(), 0xFF2B2A33.toInt()), floatArrayOf(0f, 0.45f, 0.72f, 0.73f), Shader.TileMode.CLAMP)
            canvas.drawPaint(Paint().apply { shader = sky })
            canvas.translate((width - window.width) / 2f, (height - window.height - params().y).toFloat())
            window.draw(canvas)
        }
    }
}
