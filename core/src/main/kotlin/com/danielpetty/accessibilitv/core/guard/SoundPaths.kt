package com.danielpetty.accessibilitv.core.guard

import kotlin.math.abs

/** Where the sound goes that plays now. */
enum class SoundPath {
    /** Through the effect of the guard. */
    GUARDED,

    /** Android mixes it, but on another output than the one where the effect sits. */
    OTHER_MIXER,

    /** Straight to the hardware, where no app can hold it down. */
    PAST,
}

/**
 * The ways that sound takes through this TV right now, from the report that Android's sound system writes about itself.
 * It is meant for developers, but nothing else says for sure whether an app goes past the protection.
 */
data class SoundPaths(val ways: List<Way>) {
    data class Way(
        /** What Android calls this kind of output: "MIXER", "DIRECT", "OFFLOAD" and so on. */
        val kind: String,
        /** The effect of the guard sits here, is switched on, and Android has not set it aside. */
        val guarded: Boolean,
        /** How many films, songs and games play here. */
        val playing: Int,
        /** How far the volume of the TV turns them down before Android mixes them, in dB. Null when that is not clear. */
        val volumeDb: Double? = null,
        /** Android mixes surround sound down to two speakers here, and halves it on the way. */
        val isHalved: Boolean = false,
    )

    private val guarded get() = ways.singleOrNull { it.guarded && it.playing > 0 }

    /** How far the volume of the TV turns the sound down before it reaches the effect, in dB, or null when that is not clear. */
    val volumeDb: Double? get() = guarded?.volumeDb

    /** Android has halved what reaches the effect, on top of that. */
    val isHalved: Boolean get() = guarded?.isHalved == true

    /** Null when the report leaves it open, most of all because nothing plays. */
    val path: SoundPath?
        get() {
            val busy = ways.filter { it.playing > 0 }
            val open = busy.filter { !it.guarded }
            return when {
                busy.isEmpty() -> null
                open.isEmpty() -> SoundPath.GUARDED
                open.any { it.kind != MIXER && it.kind != DUPLICATING } -> SoundPath.PAST
                // Sound for two outputs at once is mixed one more time, and where it ends up after that is hard to tell.
                open.any { it.kind == DUPLICATING } -> null
                // The effect surely is somewhere. A report that does not show it is one that this code cannot read.
                ways.none { it.guarded } -> null
                else -> SoundPath.OTHER_MIXER
            }
        }
}

/**
 * Reads the output of "dumpsys media.audio_flinger". [guardPid] is the process that holds the effect. Before version 12L,
 * Android [halvesSurround] sound when it has to mix it down to two speakers.
 */
fun soundPaths(report: String, guardPid: Int, halvesSurround: Boolean = false) =
    SoundPaths(report.split(NEXT).flatMap { waysOf(it, guardPid, halvesSurround) })

private fun waysOf(part: String, guardPid: Int, halvesSurround: Boolean): List<SoundPaths.Way> {
    val kind = OUTPUT.matchAt(part, 0)?.groupValues?.get(1) ?: return emptyList()
    // After that comes history, with sounds that are long gone.
    val now = part.substringBefore("\n  Local log:")
    // A copy for an app that writes subtitles or records the screen. Nobody hears it.
    if (COPY in now) return emptyList()
    val guarded = now.split(EFFECT).drop(1).any { isGuard(it, guardPid) }
    if (kind.startsWith("MMAP")) return listOf(SoundPaths.Way(kind, guarded, MMAP_SOUND.findAll(now).count { it.destructured.let { (usage, content) -> isMedia(usage, content) } }))
    val sounds = SOUND.findAll(now).filter { row -> row.destructured.let { (_, _, stream, usage, content) -> stream == MUSIC && isMedia(usage, content) } }
    // Android adds sound that is in a hurry after the effect, even where it mixes both.
    val (fast, mixed) = sounds.toList().partition { it.groupValues[1].isNotEmpty() }
    val volumes = mixed.mapNotNull { volumeDb(now.substring(it.range.last + 1).lineSequence().first()) }
    val volumeDb = if (volumes.isEmpty() || volumes.max() - volumes.min() > 1) null else volumes.average()
    val isHalved = halvesSurround && TWO_SPEAKERS in now && mixed.any { isSurround(it.groupValues[2]) }
    return listOf(SoundPaths.Way(kind, guarded, mixed.size, volumeDb, isHalved), SoundPaths.Way("FAST", false, fast.size)).filter { it.kind != "FAST" || it.playing > 0 }
}

/**
 * How far the volume of the TV turns a sound down, from the end of its row. That starts with the gain at which Android
 * mixes the sound. What the app has set itself comes next, for left and right, and then any fading. All of it is in dB.
 */
private fun volumeDb(row: String): Double? {
    val numbers = words(row).take(4).mapNotNull { it.removeSuffix("A").toDoubleOrNull() }
    if (numbers.size < 4) return null
    val (gain, left, right, fading) = numbers
    return if (abs(left - right) <= 1) gain - left - fading else null
}

/** [speakers] has one bit for each, unless one of the first two says that it is something else. */
private fun isSurround(speakers: String) = speakers.toLong(16).let { it < OTHER_THAN_SPEAKERS && it.countOneBits() > 2 }

/** The same choice as Android's list of players gets in this app. */
private fun isMedia(usage: String, content: String) = usage in MEDIA && content != SONIFICATION

private fun isGuard(effect: String, guardPid: Int): Boolean {
    if (!effect.contains(DYNAMICS_PROCESSING, ignoreCase = true)) return false
    val lines = effect.lines()
    val names = lines.indexOfFirst { "Session" in it && "Suspended" in it }
    if (names < 0 || names == lines.lastIndex) return false
    // The names of the columns differ between versions of Android.
    val state = words(lines[names].replace(":", "")).zip(words(lines[names + 1])).toMap()
    val clients = lines.dropWhile { "Pid" !in it }.drop(1).map(::words).takeWhile { it.size == CLIENT_COLUMNS }
    return state["Session"]?.toIntOrNull() == EVERYTHING && state["Enabled"] == "y" && state["Suspended"] == "n" && clients.any { it[0] == "$guardPid" }
}

private fun words(line: String) = line.trim().split(SPACES)

private const val MIXER = "MIXER"
private const val DUPLICATING = "DUPLICATING"

private val SPACES = Regex("\\s+")
private val NEXT = Regex("\n(?=(?:Output|Input) thread )")
private val OUTPUT = Regex("Output thread \\S+, name .+, tid -?\\d+, type \\d+ \\((\\w+)\\):")
private val COPY = Regex("\n  Output devices?: .*REMOTE_SUBMIX")
private val EFFECT = Regex("\n\\s*Effect ID \\d+:")
private const val TWO_SPEAKERS = "\n  Channel count: 2\n"
private const val OTHER_THAN_SPEAKERS = 1L shl 30

/** Process and on newer versions its owner, session and port. */
private const val WHO = "\\d+(?:/ *\\d+)? +\\d+ +\\d+"

/** A sound that plays now: whether it is in a hurry, who plays it, its state and format, its speakers, and then stream, usage and content. */
private val SOUND = Regex("(?m)^ *(F\\d+)? *[A-Z?]? +\\d+ +yes +$WHO +\\S+ +0x\\p{XDigit}+ +\\p{XDigit}{8} +(\\p{XDigit}{8}) +\\d+ +(\\d+) +(\\p{XDigit}+) +(\\p{XDigit}+) ")

/** The same where an app writes into the memory of the hardware. */
private val MMAP_SOUND = Regex("(?m)^ *$WHO +\\p{XDigit}{8} +\\p{XDigit}{8} +\\d+ +0x\\p{XDigit}+ +(\\p{XDigit}+) +(\\p{XDigit}+)\\b")

/** The kind of effect, the same in every version and for every maker. */
private const val DYNAMICS_PROCESSING = "7261676f-6d75-7369-6364-28e2fd3ac39e"
private const val CLIENT_COLUMNS = 6

/** Session of effects that apply to all sound of an output. */
private const val EVERYTHING = 0
private const val MUSIC = "3"

/** Unknown, media and game, in hexadecimal. */
private val MEDIA = setOf("0", "1", "e")

/** Beeps and clicks, and the quiet tone of the guard itself. */
private const val SONIFICATION = "4"
