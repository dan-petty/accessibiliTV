package com.danielpetty.accessibilitv.guard

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.danielpetty.accessibilitv.core.guard.CheckStep
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import com.danielpetty.accessibilitv.core.subtitle.CaptionLine
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Draws over whatever is on the screen: subtitles, short notices and the questions of the sound check. Each has a window
 * that is only there while it shows something, because a TV has to work for every extra window. Main thread only.
 */
class Overlay(private val service: AccessibilityService, private val onAnswer: (wentQuiet: Boolean?) -> Unit) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val screen = service.resources.displayMetrics

    /** Some TVs cut off a little at the edges. */
    private val room = screen.widthPixels * 9 / 10
    private val handler = Handler(Looper.getMainLooper())

    private val subtitleLines = List(MOST_LINES) { TextView(service) }
    private val subtitleBlock = column().apply { subtitleLines.forEach { addView(it, WRAP_CONTENT, WRAP_CONTENT) } }
    private val subtitleArea = column().apply {
        addView(subtitleBlock, WRAP_CONTENT, WRAP_CONTENT)
        setPadding((screen.widthPixels - room) / 2, 0, (screen.widthPixels - room) / 2, 0)
    }

    // A window that always stays the same, so that only the words change while somebody reads.
    private val subtitles = Layer(subtitleArea, takesKeys = false, fillsWidth = true)

    private val noticeText = text(18f)
    private val notice = Layer(card().apply { addView(noticeText) }, takesKeys = false).apply {
        params.gravity = Gravity.TOP or Gravity.END
        params.x = dp(48)
        params.y = dp(27)
    }

    private val checkText = text(24f).apply { gravity = Gravity.CENTER }
    private val check = Layer(card().apply { addView(checkText) }, takesKeys = false)
    private val question = Layer(questionView(), takesKeys = true)
    private var lastStep: CheckStep? = null

    fun showSubtitles(frame: CaptionFrame, style: Subtitles) {
        handler.removeCallbacksAndMessages(subtitles)
        if (frame.isEmpty) return subtitles.hide()
        val size = screen.heightPixels * TEXT_HEIGHT * style.textScale.toFloat()
        val margin = (size * 0.4f).roundToInt()
        subtitleLines.forEachIndexed { i, view ->
            val line = frame.lines.getOrNull(i)
            view.visibility = if (line == null) View.GONE else View.VISIBLE
            if (line == null) return@forEachIndexed
            view.text = styled(line)
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            view.setTextColor(Color.WHITE)
            view.setTypeface(Typeface.DEFAULT, if (line.isSound) Typeface.ITALIC else Typeface.NORMAL)
            view.setBackgroundColor(Color.argb((style.backgroundOpacity * 255).roundToInt(), 0, 0, 0))
            view.setPadding(margin, 0, margin, 0)
        }
        // The next word must not push the ones before it aside, so live lines begin where a full line would.
        val live = style.pace == CaptionPace.LIVE
        subtitleBlock.gravity = if (live) startOf(style.speechLanguage) else Gravity.CENTER_HORIZONTAL
        subtitleBlock.minimumWidth = if (live) minOf(room, (size * FULL_LINE).roundToInt()) else 0
        val edge = if (style.atTop) Gravity.TOP else Gravity.BOTTOM
        subtitleArea.gravity = Gravity.CENTER_HORIZONTAL or edge
        subtitleArea.minimumHeight = MOST_LINES * subtitleLines[0].paint.fontMetricsInt.run { bottom - top }
        subtitles.params.gravity = edge
        subtitles.params.y = (screen.heightPixels * MARGIN).roundToInt()
        subtitles.show()
        // Whoever makes the subtitles may stop without a word.
        handler.postDelayed(subtitles::hide, subtitles, SUBTITLE_MS)
    }

    /** The side on which a line begins in this language. */
    @SuppressLint("RtlHardcoded")
    private fun startOf(language: String) =
        if (TextUtils.getLayoutDirectionFromLocale(Locale.forLanguageTag(language)) == View.LAYOUT_DIRECTION_RTL) Gravity.RIGHT else Gravity.LEFT

    /** Words that may still change are fainter. */
    private fun styled(line: CaptionLine): CharSequence {
        if (line.tentative.isEmpty()) return line.text
        val text = SpannableStringBuilder(line.text)
        if (text.isNotEmpty()) text.append(' ')
        val start = text.length
        return text.append(line.tentative).apply { setSpan(ForegroundColorSpan(FAINT), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    fun showNotice(text: String) {
        noticeText.text = text
        notice.show()
        noticeText.readOut()
        handler.removeCallbacksAndMessages(notice)
        handler.postDelayed(notice::hide, notice, maxOf(NOTICE_MS, LOOK_UP_MS + text.length * LETTER_MS))
    }

    /** Leads through the sound check for the app called [app]. */
    fun showCheck(step: CheckStep?, app: String) {
        checkText.text = when (step) {
            CheckStep.WAIT_FOR_SOUND -> "Sound check: play something with steady sound in $app, such as music or people talking."
            CheckStep.ANNOUNCE -> "Listen closely. The sound is about to go off for three seconds."
            CheckStep.SILENT -> "The sound should be off now."
            else -> ""
        }
        if (step == null || step == CheckStep.ASK) check.hide() else check.show()
        if (step == CheckStep.ASK) question.show() else question.hide()
        if (step != lastStep) checkText.readOut()
        lastStep = step
    }

    /** Screen readers pass over windows that never get the keys, so this is the only way to them. */
    @Suppress("DEPRECATION")
    private fun TextView.readOut() {
        if (text.isNotEmpty()) announceForAccessibility(text)
    }

    fun hideAll() {
        handler.removeCallbacksAndMessages(null)
        listOf(subtitles, notice, check, question).forEach { it.hide() }
    }

    private fun questionView() = card().apply {
        addView(text(24f).apply { text = "Did the sound go off?" })
        addView(
            LinearLayout(service).apply {
                addView(button("Yes, it was silent", true))
                addView(button("No, I still heard it", false))
                addView(button("Not sure", null))
            },
        )
    }

    private fun button(label: String, answer: Boolean?) = Button(service).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        val style = { focused: Boolean ->
            background = rounded(if (focused) Color.WHITE else Color.DKGRAY)
            setTextColor(if (focused) Color.BLACK else Color.WHITE)
        }
        style(false)
        setOnFocusChangeListener { _, focused -> style(focused) }
        setOnClickListener { onAnswer(answer) }
        setOnKeyListener { _, key, event ->
            (key == KeyEvent.KEYCODE_BACK).also { if (it && event.action == KeyEvent.ACTION_UP) onAnswer(null) }
        }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            setMargins(dp(8), dp(16), dp(8), 0)
        }
    }

    private fun column() = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun card() = column().apply {
        background = rounded(CARD)
        setPadding(dp(24), dp(16), dp(24), dp(16))
    }

    private fun text(size: Float) = TextView(service).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(Color.WHITE)
        maxWidth = screen.widthPixels / 2
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    private fun dp(value: Int) = (value * screen.density).roundToInt()

    private inner class Layer(private val view: View, takesKeys: Boolean, private val fillsWidth: Boolean = false) {
        private var isShown = false

        /** What the window looks like now. Moving it is work for the whole TV. */
        private val current = WindowManager.LayoutParams()
        val params = WindowManager.LayoutParams(
            MATCH_PARENT, WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                // The remote belongs to the app underneath, except while there is a question.
                if (takesKeys) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }

        /** Nothing that goes wrong with a window may take the guard down with it. */
        fun show() {
            orNull("Drawing over the screen") {
                if (!fillsWidth) params.width = widthOfContent()
                val isDifferent = current.copyFrom(params) != 0
                if (!isShown) windows.addView(view, params) else if (isDifferent) windows.updateViewLayout(view, params)
                isShown = true
            }
        }

        /** Left to itself, Android folds the content of a window into the width of a small dialog. */
        private fun widthOfContent(): Int {
            view.measure(View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return view.measuredWidth
        }

        fun hide() {
            if (isShown) orNull("Removing a window") { windows.removeViewImmediate(view) }
            isShown = false
        }
    }

    companion object {
        /** Size of the text of subtitles, as a share of the height of the screen, about the same as in most players. */
        const val TEXT_HEIGHT = 0.053f

        /** Width of a line with as much text as fits on it, in sizes of that text. */
        private const val FULL_LINE = 19f

        /** From the edge of the screen, as a share of its height. */
        private const val MARGIN = 0.08f

        /** Two lines of speech and the description of a sound. */
        private const val MOST_LINES = 3
        private const val SUBTITLE_MS = 8_000L

        /** A notice stays at least this long, and a longer one for as long as it takes to look up and read it. */
        private const val NOTICE_MS = 8_000L
        private const val LOOK_UP_MS = 3_000L
        private const val LETTER_MS = 65L
        private const val FAINT = 0xB3FFFFFF.toInt()
        private const val CARD = 0xE6202124.toInt()
    }
}
