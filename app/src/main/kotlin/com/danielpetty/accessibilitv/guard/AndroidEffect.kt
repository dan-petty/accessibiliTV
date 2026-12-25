package com.danielpetty.accessibilitv.guard

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.Band
import com.danielpetty.accessibilitv.core.guard.Effect
import com.danielpetty.accessibilitv.core.guard.EffectSetting
import com.danielpetty.accessibilitv.core.guard.SoundProfile
import kotlin.math.abs

/** The session number that stands for everything a mixer puts out, whichever app it comes from. */
internal const val WHOLE_MIX = 0

/** Android's sound effects report every kind of trouble by throwing. For the guard, all of it means "that did not work". */
internal inline fun <T> orNull(what: String, block: () -> T): T? = try {
    block()
} catch (e: RuntimeException) {
    Log.w("Guard", "$what failed: $e")
    null
}

/**
 * Android's own compressor and limiter, on everything that the TV mixes. Once it is set up it works inside the audio
 * path, without any help from this app.
 */
class AndroidEffect : Effect {
    private var effect: DynamicsProcessing? = null
    private var sent: EffectSetting? = null

    override fun build(setting: EffectSetting): Boolean {
        release()
        val works = orNull("Building the effect") {
            // All values are there from the start, so the first sound is held down as well.
            val fresh = DynamicsProcessing(Int.MAX_VALUE, WHOLE_MIX, configOf(setting))
            effect = fresh
            sent = setting
            fresh.setEnabled(true) == AudioEffect.SUCCESS && answers()
        } == true
        if (!works) release()
        return works
    }

    override fun apply(setting: EffectSetting): Boolean {
        val effect = effect ?: return false
        val before = sent
        if (setting == before) return true
        return orNull("Changing the effect") {
            val limiter = { if (setting.limiterThresholdDb != before?.limiterThresholdDb || setting.trimDb != before.trimDb) effect.setLimiterAllChannelsTo(limiterOf(setting)) }
            // Android can mix the next piece of sound at any moment, so whatever makes it quieter has to be there first.
            val isTurnedDown = before != null && setting.trimDb < before.trimDb
            if (isTurnedDown) limiter()
            if (setting.inputGainDb != before?.inputGainDb) effect.setInputGainAllChannelsTo(setting.inputGainDb.toFloat())
            setting.bands.forEachIndexed { i, band ->
                if (band != before?.bands?.getOrNull(i)) effect.setMbcBandAllChannelsTo(i, band.toAndroid())
            }
            if (!isTurnedDown) limiter()
            sent = setting
        } != null
    }

    override fun answers(): Boolean {
        val effect = effect ?: return false
        val sent = sent ?: return false
        return orNull("Asking the effect") {
            val limiter = effect.getLimiterByChannelIndex(0)
            // Another equalizer app can take the effect over, or switch it off.
            effect.hasControl() && effect.enabled && limiter.threshold.isNear(sent.limiterThresholdDb) && limiter.postGain.isNear(sent.trimDb)
        } == true
    }

    override fun release() {
        orNull("Releasing the effect") { effect?.release() }
        effect = null
        sent = null
    }

    private fun configOf(setting: EffectSetting): DynamicsProcessing.Config {
        val bands = setting.bands
        val compressor = DynamicsProcessing.Mbc(true, true, bands.size)
        bands.forEachIndexed { i, band -> compressor.setBand(i, band.toAndroid()) }
        return DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, CHANNELS,
            false, 0, true, bands.size, false, 0, true,
        )
            .setPreferredFrameDuration(FRAME_MS)
            .setInputGainAllChannelsTo(setting.inputGainDb.toFloat())
            .setMbcAllChannelsTo(compressor)
            .setLimiterAllChannelsTo(limiterOf(setting))
            .build()
    }

    private fun limiterOf(setting: EffectSetting) = DynamicsProcessing.Limiter(
        true, true, 0, SoundProfile.LIMITER_ATTACK_MS.toFloat(), SoundProfile.LIMITER_RELEASE_MS.toFloat(), SoundProfile.LIMITER_RATIO.toFloat(),
        setting.limiterThresholdDb.toFloat(), setting.trimDb.toFloat(),
    )

    private fun Band.toAndroid() = DynamicsProcessing.MbcBand(
        true, upToHz.toFloat(), attackMs.toFloat(), releaseMs.toFloat(), ratio.toFloat(), thresholdDb.toFloat(), kneeDb.toFloat(),
        NO_GATE_DB, NO_EXPANSION, 0f, 0f,
    )

    private fun Float.isNear(value: Double) = abs(this - value) < 0.1

    private companion object {
        /** Android repeats the settings if the TV mixes more channels than these. */
        const val CHANNELS = 2

        /** Shorter blocks would lose sound on TVs that mix in large steps, and longer ones react later. */
        const val FRAME_MS = 10f
        const val NO_GATE_DB = -90f
        const val NO_EXPANSION = 1f
    }
}
