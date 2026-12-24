package com.danielpetty.accessibilitv.guard

import android.accessibilityservice.AccessibilityService
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import com.danielpetty.accessibilitv.core.subtitle.CaptionLine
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

    private fun windows(): List<View> = (shadowOf(service.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl).views
    private fun params() = windows().single().layoutParams as WindowManager.LayoutParams
    private fun lines() = (windows().single() as ViewGroup).let { group -> List(group.childCount) { group.getChildAt(it) as TextView } }.filter { it.visibility == View.VISIBLE }

    /** Subtitles over something like an evening sky. */
    private fun picture(name: String) {
        val window = windows().single()
        val screen = service.resources.displayMetrics
        val width = screen.widthPixels
        val height = screen.heightPixels
        window.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
        window.layout(0, 0, window.measuredWidth, window.measuredHeight)
        savePicture(name, width, height) { canvas ->
            val sky = LinearGradient(0f, 0f, 0f, height.toFloat(), intArrayOf(0xFF1D2B53.toInt(), 0xFF7E5A83.toInt(), 0xFFE8A87C.toInt(), 0xFF2B2A33.toInt()), floatArrayOf(0f, 0.45f, 0.72f, 0.73f), Shader.TileMode.CLAMP)
            canvas.drawPaint(Paint().apply { shader = sky })
            canvas.translate((width - window.width) / 2f, (height - window.height - params().y).toFloat())
            window.draw(canvas)
        }
    }
}
