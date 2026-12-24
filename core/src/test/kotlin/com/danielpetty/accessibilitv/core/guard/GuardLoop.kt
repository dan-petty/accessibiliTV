package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToAmplitude
import com.danielpetty.accessibilitv.core.audio.powerToDb
import com.danielpetty.accessibilitv.core.settings.ActiveProtection
import com.danielpetty.accessibilitv.core.settings.Strength

fun protection(strength: Strength = Strength.STANDARD, extraCareDb: Double = 0.0, softenDb: Double = 0.0, liftDb: Double = 0.0, enabled: Boolean = true, mute: Boolean = false) =
    ActiveProtection(enabled, strength, extraCareDb, softenDb, liftDb, mute)

/** What is going on at one moment of a test, apart from the sound itself. */
data class Scene(val protection: ActiveProtection, val app: String? = "app", val isAd: Boolean = false, val speech: Boolean = false, val volumeDb: Double = 0.0, val learnedDuckDb: Double = 0.0)

class GuardRun(val before: LoudnessTrack, val after: LoudnessTrack, val settings: List<EffectSetting>)

/**
 * The whole chain as it runs on a TV: sound goes through Android's volume, past Android's meter and through Android's
 * effect, while the controller reads the meter twenty times a second and answers a tenth of a second late.
 */
fun runGuard(
    sound: Sound,
    controller: GuardController? = GuardController(),
    fixed: ActiveProtection = protection(),
    meterAfterEffect: Boolean = false,
    onTick: (GuardController, Long) -> Unit = { _, _ -> },
    scene: (Double) -> Scene = { Scene(fixed) },
): GuardRun {
    val effect = AndroidEffectModel(RATE, 2)
    val hop = effect.hop
    val hopsPerBuffer = BUFFER_FRAMES / hop
    val meter = ArrayDeque<Double>()
    val outLeft = DoubleArray(sound.frames)
    val outRight = DoubleArray(sound.frames)
    val inLeft = DoubleArray(sound.frames)
    val inRight = DoubleArray(sound.frames)
    val settings = mutableListOf<EffectSetting>()
    val onTheWay = ArrayDeque<Pair<Long, EffectSetting>>()
    val still = GuardController().tick(Moment(0, scene(0.0).protection, volumeDb = scene(0.0).volumeDb))
    effect.setting = still
    var nextTick = 0L
    var buffer = 0
    while ((buffer + 1) * BUFFER_FRAMES <= sound.frames) {
        val start = buffer * BUFFER_FRAMES
        val nowMs = start * 1000L / RATE
        val at = scene(nowMs / 1000.0)
        val volume = dbToAmplitude(at.volumeDb)
        var energy = 0.0
        for (i in start until start + BUFFER_FRAMES) {
            inLeft[i] = sound.left[i] * volume
            inRight[i] = sound.right[i] * volume
            energy += inLeft[i] * inLeft[i] + inRight[i] * inRight[i]
        }
        while (onTheWay.isNotEmpty() && onTheWay.first().first <= nowMs) effect.setting = onTheWay.removeFirst().second
        for (h in 0 until hopsPerBuffer) {
            val from = start + h * hop
            if (meterAfterEffect) energy = 0.0.takeIf { h == 0 } ?: energy
            val out = effect.process(arrayOf(inLeft.copyOfRange(from, from + hop), inRight.copyOfRange(from, from + hop)))
            if (meterAfterEffect) energy += out.sumOf { channel -> channel.sumOf { it * it } }
            // The effect gives back the block before, so the result is put where it belongs in time.
            if (from >= hop) {
                out[0].copyInto(outLeft, from - hop)
                out[1].copyInto(outRight, from - hop)
            }
        }
        meter += energy / (2 * BUFFER_FRAMES)
        if (meter.size > METER_BUFFERS) meter.removeFirst()
        while (nextTick <= nowMs) {
            if (controller != null) {
                onTick(controller, nextTick)
                val setting = controller.tick(
                    Moment(nextTick, at.protection, at.app, at.isAd, powerToDb(meter.average()), meterAfterEffect, 2, at.volumeDb, at.speech, at.learnedDuckDb),
                )
                settings += setting
                onTheWay += nextTick + ANSWER_DELAY_MS to setting
            }
            nextTick += GuardController.TICK_MS
        }
        buffer++
    }
    return GuardRun(LoudnessTrack.of(inLeft, inRight), LoudnessTrack.of(outLeft, outRight), settings)
}

private const val BUFFER_FRAMES = 1024
private const val METER_BUFFERS = 25
private const val ANSWER_DELAY_MS = 100L
