package com.danielpetty.accessibilitv.core.guard

/**
 * A source of TV that an app shows right now. That can be a channel or an HDMI input of the TV itself. Then the sound goes from
 * the hardware straight to the speakers, no app plays it, and nothing but Android's list of these says that there is any.
 */
data class OpenInput(
    /** Android's name for it, such as "com.example.tv/.HdmiInputService/HW5". */
    val id: String,
    /** Package name of the app that shows it. */
    val app: String,
) {
    /** Whether it is a part of the TV. Anything else comes from the internet, and an app plays it like any film. */
    val isPartOfTv get() = HARDWARE.containsMatchIn(id)

    private companion object {
        /** Android puts this at the end: the number of a piece of hardware, or the address of what is at the other end of an HDMI cable. */
        val HARDWARE = Regex("/(HW-?\\d+|HDMI\\p{XDigit}+)$")
    }
}

/**
 * Reads the output of "dumpsys tv_input". Android has given every app a number, and [appOf] knows which one has it. It does not
 * for the parts of the TV that share one. Then the app that the input comes from has to do.
 */
fun openInputs(report: String, appOf: (Int) -> String?): List<OpenInput> = report.split(NEXT_INPUT).drop(1).mapNotNull { about ->
    fun value(name: String) = Regex("(?m)^ *$name: (.*)$").find(about)?.groupValues?.get(1)
    val id = about.substringBefore('\n')
    // One that is just being opened or closed shows nothing.
    val number = value("callingUid")?.toIntOrNull()?.takeUnless { value("session") == "null" }
    number?.let { OpenInput(id, appOf(it) ?: id.substringBefore('/')) }
}

private val NEXT_INPUT = Regex("(?m)^ *inputId: ")

/** Android's own word on what the TV shows. */
interface InputReport {
    /** Asks which inputs are open. The answer follows a moment later on the same thread, null when Android does not say. */
    fun ask(answer: (List<OpenInput>?) -> Unit)
}

/**
 * Knows whether somebody watches a channel or an HDMI input of the TV itself. Android does not say when that begins or ends. So
 * this asks several times after everything that may have to do with it, and every few seconds in between.
 */
class InputFinder(private val report: InputReport) {
    private var shown: OpenInput? = null

    /** The last answer did not have it any more. That can just be the moment between two inputs, so it takes another one. */
    private var isDoubtful = false
    private var wasAwake = false
    private var wokeMs = LONG_AGO
    private var askedMs = LONG_AGO
    private var isWaiting = false

    /** Questions since something has happened. */
    private var questions = 0

    /** Goes up when everything asked so far is about something else. */
    private var round = 0

    /** Another app is in front, or something else has happened that can come with another input. */
    fun askAgain() {
        questions = 0
    }

    /**
     * The input of the TV that is shown, or null. Call this again and again. While an app [plays], that is what somebody listens to.
     * In standby nothing changes, and nobody is asked.
     */
    fun find(nowMs: Long, plays: Boolean, awake: Boolean): OpenInput? {
        if (plays) {
            shown = null
            isDoubtful = false
            isWaiting = false
            round++
            askAgain()
            return null
        }
        if (awake && !wasAwake) {
            askAgain()
            wokeMs = nowMs
        }
        wasAwake = awake
        if (nowMs - askedMs >= PATIENCE_MS) isWaiting = false
        // A TV can take a while after that until it shows what it has shown last, and it does not always say so.
        val last = if (nowMs - wokeMs < WAKING_MS) GAPS_MS.lastIndex - 1 else GAPS_MS.lastIndex
        if (awake && !isWaiting && nowMs - askedMs >= GAPS_MS[questions.coerceAtMost(last)]) ask(nowMs)
        return shown
    }

    private fun ask(nowMs: Long) {
        askedMs = nowMs
        isWaiting = true
        questions++
        val asked = round
        report.ask { open ->
            if (asked == round) {
                isWaiting = false
                open?.let(::hear)
            }
        }
    }

    private fun hear(open: List<OpenInput>) {
        val ofTv = open.filter { it.isPartOfTv }
        // With several of them, it stays the same one, because much depends on which app shows it.
        val now = shown?.takeIf { it in ofTv } ?: ofTv.firstOrNull()
        isDoubtful = now == null && shown != null && !isDoubtful
        if (isDoubtful) questions = questions.coerceAtMost(1) else shown = now
    }

    companion object {
        /** From one question to the next: soon after something has happened, and after 1, 2 and 5 seconds. Then it goes on with the last one. */
        val GAPS_MS = longArrayOf(500, 1_000, 1_000, 3_000, 10_000)

        /** An answer that takes longer than this does not come any more. */
        const val PATIENCE_MS = 3_000L

        /** For this long after waking up, it does not ask less often than that. */
        private const val WAKING_MS = 30_000L
        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
