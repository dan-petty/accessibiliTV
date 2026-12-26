package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.SILENCE_DB
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import com.danielpetty.accessibilitv.core.settings.ActiveProtection
import com.danielpetty.accessibilitv.core.settings.MAX_REDUCTION_DB
import kotlin.math.max
import kotlin.math.min

/** One moment as the guard sees it. */
data class Moment(
    val elapsedMs: Long,
    val protection: ActiveProtection,
    /** Package name of the app that is playing, or null when it is unknown. */
    val app: String? = null,
    val isAd: Boolean = false,
    /** Root mean square level at the meter, over all channels, in dB relative to full scale. Null when there is no fresh reading. */
    val rmsDb: Double? = null,
    /** On some devices the meter hears the sound after the effect and not before it. */
    val meterAfterEffect: Boolean = false,
    val channels: Int = 2,
    /** How far Android has turned the sound down before it reaches the effect, in dB. Never above 0. */
    val volumeDb: Double = 0.0,
    /** Someone has spoken in the last few seconds. */
    val speech: Boolean = false,
    /** Loudness of a sound that is recognised and about to come, relative to normal speech. Null when there is none. */
    val expectedDb: Double? = null,
    /** Where the sound goes, see [TvState.output]. */
    val output: String = "",
    /** It is more than a guess where the volume is applied. Otherwise everything may be quieter than it seems, and that is nothing to level by. */
    val isVolumeCertain: Boolean = true,
    /** Some app plays media. Clicks in the menus and the tone of the checks say nothing about how loud speech is. */
    val playing: Boolean = true,
)

/**
 * Decides, twenty times a second, what the TV's sound effect should do.
 *
 * It is never part of the reaction to a sudden sound. The effect holds that down by itself, inside the audio path, even
 * when this class is late or has stopped. What happens here is slower: following the volume, levelling programmes and
 * advertisements, and turning down for things that are known in advance.
 *
 * Three rules keep it safe. More protection takes effect at once and less protection only gradually. Nothing here can
 * raise the loudness limit above that of the chosen strength. And the gain only goes above 0 to lift quiet speech, by no
 * more than the person allows and with the limiter still behind it.
 */
class GuardController(
    /** The gain that suited each app last time, by package name. The caller may keep it between runs. */
    private val knownGains: MutableMap<String, Double> = mutableMapOf(),
    /** Apps for which that gain comes from somebody who has set the volume by ear, see [Leveller.isByEar]. */
    private val setByEar: MutableSet<String> = mutableSetOf(),
    private val usual: UsualLoudness = UsualLoudness(),
    /** What the volume still makes up for in an app that comes into use. */
    private val madeUp: (String) -> MadeUp? = { null },
) {
    private val leveller = Leveller()

    /** The gains that were known when the output came into use. */
    private var gainsBefore = emptyMap<String, Double>()
    private var windows = LoudnessWindows(TICK_MS)
    private var loudness: Loudness? = null
    private var app: String? = null
    private var output: String? = null
    private var lastMs: Long? = null
    private var freshUntilMs = Long.MIN_VALUE
    private var freshDb = 0.0

    /** Thresholds and gains in use, before the volume is added. */
    private var bandThresholds: DoubleArray? = null
    private var limiterThreshold = 0.0
    private var inputGain = 0.0
    private var trim = 0.0

    /**
     * How far everything is turned down because the volume is that much too high: somebody has made up with it for a gain that
     * is not there any more. It counts as part of the volume, and nothing else here knows about it. Never above 0.
     */
    var heldDb = 0.0
        private set

    /** The gain that the app in use has earned, how far the volume makes up for that, and whether this only counts for this output, see [Leveller]. */
    val earnedDb get() = leveller.earned
    val missingDb get() = leveller.missingDb
    val isOnlyHere get() = leveller.isOnlyHere

    /** See [UsualLoudness.quietVoices] and [UsualLoudness.forget]. */
    val quietVoices get() = usual.quietVoices
    fun forgetVoices(app: String) = usual.forget(app)

    /** What [usual] was before somebody has pressed the volume keys. */
    private var usualBeforeDb = 0.0

    /** What the effect was told in the last ticks, newest last, as far back as a meter behind it can still hear. */
    private val told = ArrayDeque<EffectSetting>()

    /** The volume in the last ticks, as far back as the meter may still hold what was heard at it. */
    private val volumes = ArrayDeque<Double>()

    /** Loudness of the last three seconds ahead of the guard, relative to normal speech. Null without a reading. */
    val loudnessDb: Double? get() = loudness?.lastThreeSeconds?.minus(SPEECH_LUFS)

    /** The last half second ahead of the guard, relative to normal speech. Null without a fresh reading. */
    var momentDb: Double? = null
        private set

    /** About how loud the voices are in this programme right now, relative to normal speech. Never above 0. */
    var voicesDb = 0.0
        private set

    /** About what the guard left of the last half second, relative to these voices. */
    var leftDb = 0.0
        private set

    /** How far the sound is turned down because something loud is about to come, or has come as expected. Not below 0. */
    var aheadDb = 0.0
        private set

    /** Something has started to play. Until its loudness is known, it starts a little quieter. */
    fun newSound(nowMs: Long) {
        freshUntilMs = nowMs + FRESH_MS
        freshDb = FRESH_SOUND_DB
    }

    /** The volume is applied elsewhere, so all sound so far was [byDb] quieter than it seemed, or louder when that is below 0. */
    fun correctLoudness(byDb: Double) {
        leveller.correct(byDb, app?.let(gainsBefore::get))
        usual.startOver()
    }

    /**
     * Somebody has changed the volume by [byDb]. That is [louderDb] more than it was lately, or 0 when it is not more. No more
     * than [mostHeldDb] can be held to make up for that, see [heldDb].
     */
    fun volumeChosen(byDb: Double, louderDb: Double, isPlaying: Boolean, mostHeldDb: Double = MOST_HELD_DB) {
        if (!leveller.isBeingSet) usualBeforeDb = usual.db
        val gainBeforeDb = leveller.gainDb
        val changeDb = leveller.volumeChosen(byDb, isPlaying, max(0.0, mostHeldDb + heldDb), isOnlyHere = mostHeldDb <= 0)
        heldDb = min(0.0, heldDb - changeDb)
        inputGain += changeDb
        if (isPlaying || changeDb != 0.0) noteGain()
        // At a number that they know, more can be held although the gain is the same.
        val backDb = leveller.gainDb - gainBeforeDb
        if (backDb < 0) usual.takenBack(-backDb, usualBeforeDb)
        val quietDb = louderDb - max(0.0, backDb)
        if (quietDb > 0) usual.turnedUp(quietDb)
    }

    /** See [Leveller.isDownForNow]. */
    val isDownForNow get() = leveller.isDownForNow

    /** The volume makes up for that in the app in use now, although nobody has just set it by ear. */
    fun volumeMakesUpFor(madeUp: MadeUp?) = leveller.volumeMakesUpFor(madeUp)

    /** Whether the gain at this number goes by that already. */
    fun goesBy(madeUp: MadeUp?) = leveller.madeUp == madeUp

    /** See [Leveller.forgetProgramme]. */
    fun forgetProgramme() = leveller.forgetProgramme()

    /** From now on, everything is turned down by [db] to make up for the volume, see [heldDb]. */
    fun hold(db: Double) {
        val before = heldDb
        heldDb = if (db.isFinite()) min(0.0, db) else 0.0
        if (heldDb == before) leveller.keysAreDone() else leveller.volumeReturned()
    }

    fun tick(moment: Moment): EffectSetting {
        val isFirst = lastMs == null
        val seconds = ((moment.elapsedMs - (lastMs ?: moment.elapsedMs)) / 1000.0).coerceIn(0.0, LONGEST_TICK_S)
        lastMs = moment.elapsedMs
        if (moment.app != app || moment.output != output) {
            val isNewOutput = moment.output != output
            app = moment.app
            output = moment.output
            if (isNewOutput) gainsBefore = knownGains.toMap()
            leveller.startOver(app?.let(knownGains::get), app in setByEar, isNewOutput, app?.let(madeUp))
            usual.newProgramme(app)
            windows.reset()
            loudness = null
        }
        val volumeDb = if (moment.volumeDb.isNaN()) 0.0 else moment.volumeDb.coerceIn(LOWEST_VOLUME_DB, 0.0)
        volumes.addLast(volumeDb)
        if (volumes.size > VOLUME_TICKS) volumes.removeFirst()
        // Loudness is judged as if the volume were at its maximum, so that a change of volume does not look like a change
        // in the programme.
        val rmsDb = levelAheadOfEffect(moment)
        if (rmsDb != null) {
            loudness = windows.add(if (rmsDb <= PathWatch.NOTHING_DB) SILENCE_DB else rmsDb - volumeDb, moment.channels)
        }
        val heard = loudness.takeIf { rmsDb != null }
        val nowDb = heard?.now?.minus(SPEECH_LUFS)
        val speechDb = speechDb(moment, heard)
        val limitedDb = (nowDb ?: 0.0) - speechDb + (if (rmsDb == null) 0.0 else told.lastOrNull()?.run { levelBehindLimiter(rmsDb) - rmsDb } ?: 0.0)
        val protection = moment.protection
        describe(nowDb, limitedDb, speechDb, volumeDb, protection)

        val profile = SoundProfile.of(protection.strength)
        val levelled = if (protection.enabled) {
            if (heard == null) {
                leveller.tickBlind(seconds)
            } else {
                // Without the trim, because that is where the leveller's answer to a loud event goes.
                leveller.tick(seconds, SPEECH_LUFS, speechDb, heard, limitedDb, profile, protection.liftDb, moment.speech, moment.isAd, moment.isVolumeCertain)
            }
        } else {
            leveller.rest()
            0.0
        }
        if (protection.enabled && moment.isVolumeCertain && !leveller.isOnlyHere) noteGain()
        inputGain = if (isFirst) levelled else moveTo(inputGain, levelled, down = GAIN_DOWN_PER_SECOND * seconds, up = GAIN_UP_PER_SECOND * seconds)
        trim = moveTrim(moment, speechDb, volumeDb, seconds)

        // Channels share their power in stereo. In surround, speech comes from the centre alone and is that much stronger there.
        val base = SPEECH_LUFS + speechDb + (if (moment.channels > 2) CENTRE_ONLY_DB else 0.0) - protection.extraCareDb
        val open = OPEN_THRESHOLD_DB.takeIf { !protection.enabled }
        val relax = RELAX_PER_SECOND * seconds
        val wantedBands = DoubleArray(profile.bands.size) { open ?: (base + profile.bands[it].thresholdDb) }
        val bands = bandThresholds
        bandThresholds = if (bands == null) wantedBands else DoubleArray(wantedBands.size) { min(wantedBands[it], bands[it] + relax) }
        limiterThreshold = (open ?: (base + profile.limiterDb)).let { if (bands == null) it else min(it, limiterThreshold + relax) }

        return EffectSetting(
            bands = profile.bands.mapIndexed { i, band -> band.copy(thresholdDb = bandThresholds!![i] + volumeDb) },
            limiterThresholdDb = limiterThreshold + volumeDb,
            inputGainDb = inputGain,
            trimDb = max(MUTE_DB, trim + heldDb),
        ).also {
            told.addLast(it)
            if (told.size > METER_TICKS + ANSWER_TICKS) told.removeFirst()
        }
    }

    private fun noteGain() {
        val app = app ?: return
        // Where somebody has set it by ear as well, it stays like that. Anywhere else, it starts out as loud as here.
        if (leveller.isOnlyHere && app in setByEar) return
        knownGains[app] = min(0.0, leveller.earnedElsewhere)
        if (leveller.isByEar && !leveller.isOnlyHere) setByEar += app else setByEar -= app
    }

    /** Puts the last half second in relation to speech, for the list of loud moments. The protection does not depend on it. */
    private fun describe(nowDb: Double?, limitedDb: Double, speechDb: Double, volumeDb: Double, protection: ActiveProtection) {
        // When the TV is turned down or muted, the meter goes on hearing for a while what was louder before.
        val beforeDb = volumes.max() - volumeDb
        // The limits take minutes to come back up after something quiet. The list does not have to wait for that.
        val lateDb = min(usual.latelyDb - usual.db, -speechDb)
        // Until the protection is switched on again, the voices are louder than the limits expect.
        val moreDb = inputGain - usualGainDb
        // What turns the voices down as well brings nothing closer to them.
        val withVoicesDb = max(trim, -protection.softenVoicesDb)
        momentDb = nowDb?.minus(beforeDb)
        voicesDb = min(0.0, speechDb + lateDb + moreDb - inputGain)
        leftDb = limitedDb - beforeDb - lateDb - moreDb + trim - withVoicesDb
    }

    /** The gain ahead of the limits. While the protection is switched off, this is the one that will be back after that. */
    private val usualGainDb get() = min(inputGain, leveller.gainDb)

    /** About how loud speech in this programme goes into the compressor, relative to normal speech and never above that. */
    private fun speechDb(moment: Moment, heard: Loudness?): Double {
        if (heard != null && moment.playing && !moment.isAd) usual.hear(moment.elapsedMs, heard.lastThreeSeconds - SPEECH_LUFS, min(0.0, usualGainDb), leveller.missingDb)
        // To a meter behind the effect, everything that is held down a lot looks quiet. So the limits could get stuck down there.
        val limiterDb = SoundProfile.of(moment.protection.strength).limiterDb - moment.protection.extraCareDb
        val lowest = if (moment.meterAfterEffect) LOWEST_LIMITER_BEFORE_METER_DB - limiterDb else UsualLoudness.LOWEST_DB
        return min(0.0, max(usual.db, lowest) + max(0.0, inputGain))
    }

    private fun levelAheadOfEffect(moment: Moment): Double? {
        val reading = moment.rmsDb?.takeUnless { it.isNaN() } ?: return null
        val effect = told.lastOrNull()
        return when {
            // At a low volume, the effect alone can turn speech down to where it looks like silence.
            !moment.meterAfterEffect || effect == null || reading == PathWatch.ZERO_DB -> reading
            // Behind a muted effect there is nothing left to judge by.
            effect.trimDb < heldDb - MAX_REDUCTION_DB -> null
            else -> effect.copy(inputGainDb = heard { it.inputGainDb }, trimDb = heard { it.trimDb }).levelAhead(reading)
        }
    }

    /**
     * A gain as the meter has heard it over the last half second. Judged by the newest gain alone, whatever is being turned
     * down would look louder and louder, and would be turned down even more.
     */
    private fun heard(gainDb: (EffectSetting) -> Double): Double =
        powerToDb(told.dropLast(ANSWER_TICKS).ifEmpty { told }.map { dbToPower(gainDb(it)) }.average())

    private fun moveTrim(moment: Moment, speechDb: Double, volumeDb: Double, seconds: Double): Double {
        if (moment.elapsedMs >= freshUntilMs) freshDb = 0.0
        val protection = moment.protection
        aheadDb = if (protection.enabled) aheadDb(moment, speechDb, volumeDb) else 0.0
        if (!protection.enabled) return moveTo(trim, 0.0, down = 0.0, up = TRIM_UP_PER_SECOND * seconds)
        if (protection.mute) return moveTo(trim, MUTE_DB, down = MUTE_PER_SECOND * seconds, up = 0.0)
        // What was turned down in advance does not have to be turned down again when it comes.
        val wanted = -min(MAX_REDUCTION_DB, protection.softenDb + maxOf(freshDb, aheadDb, -leveller.eventDb))
        // Coming back from silence starts at a level that can just be heard, so there is no long gap.
        val from = if (wanted > trim) max(trim, -MAX_REDUCTION_DB) else trim
        return moveTo(from, wanted, down = TRIM_DOWN_PER_SECOND * seconds, up = TRIM_UP_PER_SECOND * seconds)
    }

    /**
     * How far to turn down for a sound that is about to come: by what the limiter would leave of it above speech. With a gentle
     * protection, loud sounds may stay a little above that.
     */
    private fun aheadDb(moment: Moment, speechDb: Double, volumeDb: Double): Double {
        val expected = moment.expectedDb?.takeUnless { it.isNaN() } ?: return 0.0
        val effect = told.lastOrNull() ?: return 0.0
        val normalDb = SPEECH_LUFS - LoudnessWindows.aboveMeterDb(moment.channels) + volumeDb
        val allowedDb = max(0.0, SoundProfile.of(moment.protection.strength).landDb)
        return (effect.levelBehindLimiter(normalDb + expected) - normalDb - speechDb - allowedDb).coerceIn(0.0, MOST_AHEAD_DB)
    }

    private fun moveTo(from: Double, to: Double, down: Double, up: Double): Double = to.coerceIn(from - down, from + up)

    companion object {
        const val TICK_MS = 50L

        /** The loudness at which speech is kept, in LUFS. Streaming services mix speech at about this level. */
        const val SPEECH_LUFS = -27.0

        /** Thresholds that no sound can reach. The effect stays in place when protection is off, but does nothing. */
        const val OPEN_THRESHOLD_DB = 20.0
        const val MUTE_DB = -90.0

        /** Whatever goes past the guard before the volume is back is louder by as much. */
        const val MOST_HELD_DB = 12.0

        /** The meter's half second. */
        private const val METER_TICKS = 11

        /** A new setting reaches the effect about a tenth of a second after the reading it answers. */
        private const val ANSWER_TICKS = 2

        /** The meter hears the last 25 pieces of sound. On TVs that mix long ones, that is a second and a quarter. */
        private const val VOLUME_TICKS = 26

        /** Relative to normal speech, which still looks louder than quiet speech behind a limiter at this level. */
        private const val LOWEST_LIMITER_BEFORE_METER_DB = -3.0

        private const val CENTRE_ONLY_DB = 3.0

        /** For the lowest steps of some outputs, Android knows no level at all. So the volume counts for no more than this. */
        const val LOWEST_VOLUME_DB = -60.0
        private const val LONGEST_TICK_S = 0.25
        private const val FRESH_MS = 1_500L
        private const val FRESH_SOUND_DB = 6.0
        private const val GAIN_DOWN_PER_SECOND = 200.0
        private const val GAIN_UP_PER_SECOND = 12.0
        private const val TRIM_DOWN_PER_SECOND = 40.0
        private const val TRIM_UP_PER_SECOND = 6.0
        private const val MOST_AHEAD_DB = 15.0
        private const val MUTE_PER_SECOND = 300.0
        private const val RELAX_PER_SECOND = 6.0
    }
}
