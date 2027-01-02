package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.amplitudeToDb
import com.danielpetty.accessibilitv.core.audio.dbToAmplitude
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import com.danielpetty.accessibilitv.core.settings.Settings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.test.assertTrue

private class GuardDied : RuntimeException()

/** Android's own curve for media: how far it turns the sound down at this share of the highest step. */
fun mediaDb(percent: Double): Double {
    val points = listOf(1.0 to -58.0, 20.0 to -40.0, 60.0 to -17.0, 100.0 to 0.0)
    val at = percent.coerceIn(1.0, 100.0)
    val (low, high) = points.zipWithNext().first { (_, high) -> at <= high.first }
    return low.second + (at - low.first) * (high.second - low.second) / (high.first - low.first)
}

/** The average that Android's meter shows for this power. */
fun shownDb(power: Double) = if (power == 0.0) PathWatch.ZERO_DB else powerToDb(power)

/** What it shows for a peak of this level. It counts peaks in 16 bits, but not the average. */
fun shownPeakDb(db: Double) = floor(dbToAmplitude(db) * 32_768).let { if (it < 1) PathWatch.ZERO_DB else amplitudeToDb(it / 32_768) }

/** What becomes of a new volume that an app sets for a soundbar which only knows the keys of a remote control. */
enum class Soundbar {
    /** Android presses "volume up" or "volume down" once, and then shows the number of the soundbar again. So it is up to Android 12L. */
    GETS_A_KEY,

    /** The same, but this one never says how loud it is, and Android does not ask. So the number stays as it was set. */
    GETS_A_KEY_AND_SAYS_NOTHING,

    /** The soundbar hears nothing of it, and Android does not notice. So it is on Android 14. */
    HEARS_NOTHING,

    /** The soundbar hears nothing of it, but Android shows its number again. So it is from Android 15 on. */
    SHOWS_ITS_NUMBER,
}

/** A TV for tests. One app plays sound of a steady level through a mixer, on which the effect and the meter sit. */
class FakeTv(memory: GuardMemory = GuardMemory(), chosenStep: Int = 15, private val loudestStep: Int = LOUDEST_STEP) {
    // What goes on.
    var nowMs = 0L
    var app: String? = "film"
    var output = "HDMI"
        set(value) {
            if (value == field) return
            before = field
            movedAtMs = nowMs + sleptMs
            field = value
            onMove(value)
        }

    /** What else is different each time that sound moves to another output. */
    var onMove: (String) -> Unit = {}

    /** Where the sound came out before it moved to [output], and when it moved. */
    private var before = output
    private var movedAtMs = -1_000_000L

    /**
     * For this long after a move, apps still find the name of the old output, or still get and set the volume of that one.
     * According to Android's source, the second lasts a few microseconds at most. The guard copes with more, except when it
     * has to end a silence just then.
     */
    var nameLateMs = 0L
    var volumeLateMs = 0L

    /** Android lets the guard notice that the name is late. It does not do that for every output. */
    var showsMoves = true
    private val name get() = if (nowMs + sleptMs - movedAtMs < nameLateMs) before else output
    private val deviceForVolume get() = if (nowMs + sleptMs - movedAtMs < volumeLateMs) before.removeSuffix(SURROUND) else device

    /** Android keeps a volume for each device, and does not care how that device takes surround sound. */
    private val device get() = output.removeSuffix(SURROUND)

    /** Level of the app's sound at full volume. Null when nothing plays. */
    var soundDb: Double? = null
    var bypasses = false

    /** The TV shows a channel or an HDMI input of its own. No app plays that. On most TVs, its sound also [bypasses] everything. */
    var isInput = false
    var inputName = "HDMI 1"
    var tunnelled = false

    /** The subtitles have shown a line in the last few seconds. */
    var speech = false

    /** The app plays surround sound, and Android halves it while it mixes it down to two speakers. */
    var isHalved = false

    /** False in standby. */
    var awake = true

    /** The app wants its sound tied to the picture, but does not get that. */
    var wantsTunnel = false

    /** When the menus of the TV click. That goes through the mixer, whatever the app does with its own sound. */
    val clicksMs = mutableListOf<Long>()
    var clickDb = -46.0

    /** How far the peak of a click lies above the average of half a second, and how long it goes on. Some controls beep instead. */
    var clickPeakDb = 28.0
    var clickLastsMs = 0L

    /** The level of clicks at each step of the volume. They have a curve of their own. */
    var clickDbOfStep: (Int) -> Double = { dbOfStep(it) }

    /** Level at full volume of something that is no media, such as an alarm or a voice that reads out the screen. */
    var otherDb: Double? = null

    /** How far Android turns that down at each step, where it does so at all. */
    var othersDbOfStep: (Int) -> Double = { dbOfStep(it) }

    // How this TV behaves.
    var refusesEffect = false
    var refusesMeter = false

    /** The latest snapshot of the sound that the meter has. */
    var snapshot = ByteArray(Meter.SNAPSHOT) { 128.toByte() }

    /** The effect accepts changes after it has died, as it does on Android. */
    var diesQuietly = false
    var volumePlace = VolumePlace.BEFORE_EFFECT
    var meterAfterEffect = false
    var dbOfStep: (Int) -> Double = { if (it == 0) Double.NEGATIVE_INFINITY else 2.0 * (it - LOUDEST_STEP) }

    /** What Android turns down at each step although the headphones set the volume themselves. */
    var dbAnyway: (Int) -> Double = { 0.0 }

    /** What the TV itself adds to sound that has this level when it gets to the effects. Some lift quiet sound, or take away the bass. */
    var addsDb: (Double) -> Double = { 0.0 }

    /** How far the volume turns the sound down ahead of the effect, and how far behind it. */
    private fun aheadDb(step: Int) = when (volumePlace) {
        VolumePlace.BEFORE_EFFECT -> dbOfStep(step)
        VolumePlace.AFTER_EFFECT -> dbAnyway(step)
        VolumePlace.ELSEWHERE -> 0.0
    }
    private fun behindDb(step: Int) = when {
        soundbar != null -> dbOfStep(soundbarStep)
        volumePlace == VolumePlace.BEFORE_EFFECT -> 0.0
        else -> dbOfStep(step)
    }

    /** The soundbar at the other end of the cable, if there is one that goes its own way, and its own volume in the steps of the TV. */
    var soundbar: Soundbar? = null
        set(value) {
            field = value
            soundbarStep = step
            chosenOnSoundbar = step
            settledOnSoundbar = step
        }
    var soundbarStep = chosenStep
        private set

    /** Where the soundbar would be if there was no guard. Android's own number does not always tell. */
    var chosenOnSoundbar = chosenStep
        private set

    /** Where the soundbar was when the person let go of the remote. */
    var settledOnSoundbar = chosenStep
        private set

    /** How far one key press takes the soundbar, in the steps of the TV, and how long it takes to show its number. */
    var soundbarNotch = 1
    var soundbarMs = 300L
    private var showsNumberAtMs: Long? = null

    /** Android shows the number of the soundbar. That also ends a silence that is not the wish of a person. */
    private fun showNumber(atMs: Long) {
        if (showsNumberAtMs.let { it == null || atMs < it }) return
        showsNumberAtMs = null
        if (volumePlace == VolumePlace.ELSEWHERE) return
        steps[device] = soundbarStep
        if (!mutedByPerson) muted = false
    }

    /** How often the guard has set the volume, and when it did so last. */
    var timesSet = 0
        private set
    var setAtMs = -1_000_000L
        private set

    /** What becomes of the sound at this step when there is no guard. */
    fun volumeDb(step: Int) = aheadDb(step) + behindDb(step)

    /** Android can move sound to another mixer without a word. Effect and meter stay behind and look healthy. */
    var mixer = 0

    /** The guard dies while it replaces the effect. It starts again a moment later. */
    var diesWhileBuilding = false

    /** Android says where the sound goes when the guard asks. */
    var reports = false

    /** The effect only ever sits on the first mixer. */
    var keepsEffectOnFirstMixer = false

    /** What happens during the next moment of silence, and whether the new effect is there by then. */
    var duringSilence: () -> Unit = {}
    var happensLate = false

    /** What happens during the next step of the guard, after its first look at the volume and this many other questions to the TV. */
    var duringStep: () -> Unit = {}
    var questionsBefore = 0

    private fun asked() {
        if (questionsBefore-- <= 0) duringStep.also { duringStep = {} }()
    }

    // Android keeps a volume for each output, but it can only mute all of them.
    private val chosenSteps = mutableMapOf<String, Int>().withDefault { chosenStep }
    private val steps = mutableMapOf<String, Int>().withDefault { chosenStep }

    /** Where the person went straight to 0: the step from before, and what they had chosen by then. */
    private val beforeZero = mutableMapOf<String, Pair<Int, Int>>()

    /** The step that the person chose last on this output. */
    val chosen get() = chosenSteps.getValue(device)
    val step get() = steps.getValue(device)
    var muted = false
        private set
    private var mutedByPerson = false

    /** The person has pressed a key in this step of the guard that brought the sound back. */
    private var endedSilence = false

    /** When the person has pressed a key last. */
    var pressedAtMs = -1L
        private set

    // What the guard did.
    var timesMuted = 0
        private set
    var toneDb: Double? = null
        private set
    var setting: EffectSetting? = null
        private set
    var builds = 0
        private set
    var meterBuilds = 0
        private set
    var snapshotsTaken = 0
        private set
    var saved = memory
        private set
    var owed = OwedSound()
        private set
    var questions = 0
        private set
    val loudMoments = mutableListOf<LoudMoment>()
    lateinit var status: GuardStatus
        private set
    private var effectOn: Int? = null
    private var effectDead = false

    /** How long the guard has slept in this step, and when a new effect begins to work. */
    private var sleptMs = 0L
    private var effectWorksMs = 0L
    private var meterOn: Int? = null
    private var meterDead = false

    /** The last level that the meter showed. */
    private var shown = PathWatch.ZERO_DB

    private val mixedDownDb get() = if (isHalved) -6.0 else 0.0
    val effectInPlace get() = effectOn == mixer && !effectDead
    val somethingLeft get() = effectOn != null || meterOn != null || toneDb != null

    private val effect = object : Effect {
        override fun build(setting: EffectSetting): Boolean {
            // While the meter hears nothing at all, the guard cannot know that sound passes through the effect.
            if (effectInPlace && soundDb != null && step > 0 && shown != PathWatch.ZERO_DB) assertTrue(muted || endedSilence, "replaced a working effect while sound was playing")
            release()
            builds++
            if (diesWhileBuilding) throw GuardDied()
            if (refusesEffect) return false
            this@FakeTv.setting = setting
            effectOn = if (keepsEffectOnFirstMixer) 0 else mixer
            effectDead = false
            effectWorksMs = nowMs + sleptMs + MIXED_AT_ONCE_MS
            return true
        }

        override fun apply(setting: EffectSetting): Boolean {
            asked()
            if (effectOn == null || effectDead && !diesQuietly) return false
            this@FakeTv.setting = setting
            return true
        }

        override fun answers() = effectOn != null && !effectDead

        override fun release() {
            effectOn = null
        }
    }

    private val meter = object : Meter {
        override var peakDb = PathWatch.ZERO_DB
            private set

        /** What has reached the meter in each step of the last half second: its power, and its peak in dB. */
        private val heard = ArrayDeque<Pair<Double, Double>>()

        override fun build(): Boolean {
            meterBuilds++
            heard.clear()
            meterOn = (if (keepsEffectOnFirstMixer) 0 else mixer).takeUnless { refusesMeter }
            meterDead = false
            return meterOn != null
        }

        override fun levelDb(): Double? = read().also { shown = it ?: PathWatch.ZERO_DB }.also { asked() }

        override fun snapshot(samples: ByteArray): Double {
            snapshotsTaken++
            snapshot.copyInto(samples)
            return RATE.toDouble()
        }

        private fun read(): Double? {
            peakDb = PathWatch.ZERO_DB
            if (meterDead || meterOn == null) return null
            // No peak goes beyond full scale.
            val sound = soundDb?.takeUnless { bypasses || tunnelled || it <= NOTHING_DB }?.let { it + mixedDownDb to min(14.0, -it) }
            val other = otherDb?.takeIf { step > 0 && it > NOTHING_DB }?.let { it + (if (volumePlace == VolumePlace.BEFORE_EFFECT) othersDbOfStep(step) - dbOfStep(step) else 0.0) to min(10.0, -it) }
            heard.addLast(atMeter(listOfNotNull(sound, toneDb?.let { it to 3.0 }, other)))
            if (heard.size > AVERAGED_STEPS) heard.removeFirst()
            // The level of a click is that of the half second around it, which is far longer than the click.
            val click = atMeter(clicksMs.filter { nowMs - it in 0 until 500 + clickLastsMs }.map { clickDb + clickDbOfStep(step) - dbOfStep(step) to clickPeakDb })
            peakDb = max(click.second, heard.maxOf { it.second })
            return shownDb(click.first + heard.map { it.first }.average())
        }

        /** Power and peak of these sounds at the meter. Each comes with its level and with how far its peak lies above that. */
        private fun atMeter(sounds: List<Pair<Double, Double>>): Pair<Double, Double> {
            // Android mutes in its mixer, also where the volume is applied later.
            if (sounds.isEmpty() || meterOn != mixer || muted && volumePlace != VolumePlace.ELSEWHERE) return 0.0 to PathWatch.ZERO_DB
            val average = powerToDb(sounds.sumOf { dbToPower(it.first) })
            var level = arrivesDb(average, this@FakeTv.step)
            val held = setting
            if (meterAfterEffect && effectInPlace && held != null) level = min(level + held.inputGainDb, held.limiterThresholdDb) + held.trimDb
            return dbToPower(level) to shownPeakDb(level + sounds.maxOf { (db, peak) -> db + peak } - average)
        }

        override fun release() {
            meterOn = null
        }
    }

    private inner class AndroidVolume : MediaVolume {
        /** A guard that has died does nothing any more. */
        var alive = true
        override val output get() = name.removeSuffix(SURROUND)
        override val isMoving get() = showsMoves && name != this@FakeTv.output
        override val step get() = if (muted) 0 else steps.getValue(deviceForVolume)
        override fun dbOf(step: Int) = dbOfStep(step.coerceIn(0, loudestStep)).also { asked() }
        override fun dbAnyway(step: Int) = this@FakeTv.dbAnyway(step).also { asked() }
        override fun othersDb() = othersDbOfStep(step).also { asked() }
        override fun set(step: Int) {
            if (!alive) return
            if (step > 0 && muted && effectInPlace) assertTrue(nowMs + sleptMs >= effectWorksMs, "sound came back before the new effect was at work")
            timesSet++
            setAtMs = nowMs
            tellSoundbar(step - this.step)
            if (volumePlace != VolumePlace.ELSEWHERE) steps[deviceForVolume] = step
            if (step == 0) timesMuted++
            muted = step == 0
            mutedByPerson = false
            asked()
        }

    }

    private fun tellSoundbar(change: Int) {
        if (change == 0) return
        if (soundbar == Soundbar.GETS_A_KEY || soundbar == Soundbar.GETS_A_KEY_AND_SAYS_NOTHING) moveSoundbar(change.sign)
        if (soundbar == Soundbar.GETS_A_KEY || soundbar == Soundbar.SHOWS_ITS_NUMBER) showsNumberAtMs = nowMs + sleptMs + soundbarMs
    }

    private lateinit var media: AndroidVolume
    private lateinit var volume: CarefulVolume

    private val tone = object : Tone {
        override fun start(levelDb: Double) {
            toneDb = levelDb
        }

        override fun stop() {
            toneDb = null
        }
    }

    /** Answers that are on their way, and when they arrive. */
    private val answers = mutableListOf<Pair<Long, () -> Unit>>()

    private val report = object : PathReport {
        override fun ask(answer: (SoundPaths?) -> Unit) {
            questions++
            val says = whereSoundGoes().takeIf { reports }
            answers += nowMs + ANSWER_MS to { answer(says) }
        }
    }

    /** The step that Android's mixer knows, and null while it is muted. A new one reaches it a little later than those who ask for the step. */
    private var mixedStep: Int? = null

    private fun whereSoundGoes(): SoundPaths? {
        val holds = effectInPlace
        val volumeDb = (if (volumePlace == VolumePlace.BEFORE_EFFECT) mixedStep?.let(dbOfStep) else aheadDb(mixedStep ?: step))?.takeIf { it.isFinite() }?.let { "%.2g".format(Locale.ROOT, it).toDouble() }
        return when {
            soundDb == null || isInput -> null
            bypasses || tunnelled -> SoundPaths(listOf(SoundPaths.Way("MIXER", holds, 0), SoundPaths.Way("DIRECT", false, 1)))
            holds -> SoundPaths(listOf(SoundPaths.Way("MIXER", true, 1, volumeDb, isHalved)))
            else -> SoundPaths(listOf(SoundPaths.Way("MIXER", !effectDead && effectOn != null, 0), SoundPaths.Way("MIXER", false, 1, volumeDb)))
        }
    }

    lateinit var engine: GuardEngine
        private set
    var settings = Settings()

    init {
        startGuard()
    }

    private fun startGuard() {
        val media = AndroidVolume().also { media = it }
        val silence = { ms: Long ->
            sleptMs += ms
            showNumber(nowMs + sleptMs)
            // Whatever happens can come before the effect is replaced or after that.
            if (sleptMs > ms || !happensLate) duringSilence.also { duringSilence = {} }()
        }
        volume = CarefulVolume(media, owed, { if (media.alive) owed = it }, silence)
        engine = GuardEngine(effect, meter, volume, tone, report, saved, { loudMoments += it }) { if (media.alive) saved = it.also(::assertWritable) }
    }

    /** JSON knows no numbers without an end, so the file would stay as it is. */
    private fun assertWritable(memory: GuardMemory) {
        val levels = memory.gains.values + memory.comesBack.values + (memory.held.values + memory.madeUp.values).flatMap { listOfNotNull(it.db, it.gain) }
        assertTrue((levels + memory.quietVoices.db + memory.quietVoices.ownDb).all { it.isFinite() }, "nobody could write this down: $memory")
    }

    /** What the rest of the app has turned down. A new guard hears of it that much later, and then it has a note of its own. */
    private var turnedDown = emptyMap<String, LoweredVolume>()
    var tellsLateMs = 0L

    /** The guard dies, and everything of it that was in the audio path goes with it. The volume stays as it is. */
    fun restartGuard(whileGone: () -> Map<String, LoweredVolume> = { emptyMap() }) {
        media.alive = false
        effect.release()
        meter.release()
        tone.stop()
        turnedDown = turnedDown + whileGone()
        startGuard()
        val guard = engine
        val tell = {
            if (engine === guard) {
                guard.takeOver(turnedDown)
                turnedDown = emptyMap()
            }
        }
        if (tellsLateMs == 0L) tell() else answers += nowMs + tellsLateMs to tell
    }

    /** What the rest of the app does while the guard is gone. */
    fun turnDownWithoutGuard(before: Map<String, LoweredVolume> = turnedDown, keep: (Map<String, LoweredVolume>) -> Unit = {}): Map<String, LoweredVolume> {
        return before + turnDownWithoutGuard(AndroidVolume(), 6.0, before + saved.loweredVolumes, owed, saved.held, keep) { nowMs += it }
    }

    /** What it does once a minute after that. */
    fun leaveAsChosen(before: Map<String, LoweredVolume>) = leaveAsChosen(AndroidVolume(), before, saved.loweredVolumes)

    /** What the rest of the app does each time it looks while the guard is gone. By then it has read the guard's own notes. */
    fun lookWithoutGuard(noted: Map<String, LoweredVolume>) =
        if (device in noted) leaveAsChosen(AndroidVolume(), noted, own = emptyMap()) else turnDownWithoutGuard(noted)

    fun run(seconds: Double, each: () -> Unit = {}) {
        repeat((seconds * 1000 / GuardController.TICK_MS).toInt()) {
            nowMs += GuardController.TICK_MS
            sleptMs = 0
            endedSilence = false
            mixedStep = step.takeUnless { muted }
            val due = answers.filter { it.first <= nowMs }
            answers -= due.toSet()
            due.forEach { it.second() }
            showNumber(nowMs)
            each()
            val tv = TvState(
                soundDb != null && !isInput, tunnelled || wantsTunnel, app, inputName.takeIf { isInput }, name, name.removeSuffix(SURROUND),
                speech = speech, awake = awake, others = otherDb != null, wireless = "Bluetooth" in name, soundbar = soundbar != null,
            )
            try {
                status = engine.tick(nowMs, tv, settings)
            } catch (e: GuardDied) {
                diesWhileBuilding = false
                restartGuard()
            }
            // This has to hold at every moment, whatever happens. An output that the guard sees for the first time while
            // it is muted gets the lowest step. Only what was set before a new name was known can be wrong for a moment.
            if (nowMs - movedAtMs > nameLateMs + volumeLateMs) steps.forEach { (device, step) ->
                val chosen = maxOf(1, chosenSteps.getValue(device))
                assertTrue(step <= chosen, "the guard turned the volume of $device up to $step, but the person chose $chosen")
            }
            if (soundbar != null) assertTrue(soundbarStep <= chosenOnSoundbar, "the guard turned the soundbar up to $soundbarStep, but the person chose $chosenOnSoundbar")
        }
    }

    /**
     * The person uses the remote. A choice that changes nothing cannot be noticed by anyone. One that only ends a silence
     * looks just like the key "mute", and so does going straight to 0 and straight back.
     */
    fun choose(step: Int) {
        val wanted = step.coerceIn(0, loudestStep)
        // The guard has just muted the TV itself.
        if (wanted == 0 && muted && !mutedByPerson) return
        muted = wanted == 0
        mutedByPerson = muted
        if (wanted == this.step) return
        val before = beforeZero.remove(device)
        if (wanted == 0) beforeZero[device] = this.step to chosen
        steps[device] = wanted
        soundbarStep = wanted
        chosenSteps[device] = before?.takeIf { (same) -> same == wanted }?.second ?: wanted
        chosenOnSoundbar = chosen
        settledOnSoundbar = soundbarStep
    }

    /** Somebody names a number to an assistant, or sets it on a phone. To a soundbar, that is the same as when the guard sets it. */
    fun setAtOnce(step: Int) {
        tellSoundbar(step - this.step)
        steps[device] = step
        chosenSteps[device] = if (soundbar == null) step else maxOf(step, soundbarStep)
        chosenOnSoundbar = soundbarStep
        settledOnSoundbar = soundbarStep
    }

    /** The key "mute". Android keeps the step and shows 0 in the meantime. */
    fun pressMute() {
        pressedAtMs = nowMs
        endedSilence = muted
        // A soundbar can put its own number back in the meantime, and nobody sees that.
        when {
            step == 0 -> Unit
            muted -> beforeZero -= device
            else -> beforeZero[device] = step to chosen
        }
        muted = !muted
        mutedByPerson = muted
    }

    /** The key "volume up". Android counts from the step that it has, and ends the silence. */
    fun pressUp() {
        pressedAtMs = nowMs
        endedSilence = muted
        muted = false
        if (volumePlace == VolumePlace.ELSEWHERE) return
        pressOnSoundbar(1)
        // Android counts from its own number, but shows that of the soundbar in the end.
        steps[device] = if (soundbar == null || soundbar == Soundbar.GETS_A_KEY_AND_SAYS_NOTHING) (step + 1).coerceAtMost(loudestStep) else soundbarStep
        chosenSteps[device] = maxOf(step, chosen)
        beforeZero -= device
    }

    /** The key "volume down". At 0 it changes nothing, so nobody can notice it. */
    fun pressDown() {
        pressedAtMs = nowMs
        if (muted || step == 0 || volumePlace == VolumePlace.ELSEWHERE) return
        pressOnSoundbar(-1)
        steps[device] = if (soundbar == null || soundbar == Soundbar.GETS_A_KEY_AND_SAYS_NOTHING) (step - 1).coerceAtLeast(0) else soundbarStep
        // For a soundbar that goes its own way, Android's number does not matter.
        if (soundbar == null) chosenSteps[device] = step
    }

    /**
     * The person holds a key down for that many repeats, up or down. Android's number moves with each of them. A soundbar only
     * takes one press in 0.3 seconds, and shows its own number in the end. The guard looks once in [lookMs].
     */
    fun hold(repeats: Int, lookMs: Long) {
        val by = repeats.sign
        var number = step
        for (n in 0..abs(repeats)) {
            if (n % 6 == 0) if (by > 0) pressUp() else pressDown()
            number = (number + by).coerceIn(1, loudestStep)
            steps[device] = number
            chosenSteps[device] = maxOf(number, chosen)
            if (n == 0) run(0.4) else if (n * GuardController.TICK_MS % lookMs == 0L) {
                nowMs += lookMs - GuardController.TICK_MS
                run(0.05)
            }
        }
        if (soundbar == Soundbar.GETS_A_KEY || soundbar == Soundbar.SHOWS_ITS_NUMBER) showsNumberAtMs = nowMs + soundbarMs
    }

    private fun pressOnSoundbar(presses: Int) {
        moveSoundbar(presses)
        chosenOnSoundbar = notchFrom(chosenOnSoundbar, presses)
        settledOnSoundbar = soundbarStep
    }

    private fun moveSoundbar(presses: Int) {
        soundbarStep = notchFrom(soundbarStep, presses)
    }

    private fun notchFrom(step: Int, presses: Int) = (step + presses * soundbarNotch).coerceIn(0, loudestStep)

    /** An earlier run of the guard ended before it could bring the volume back. */
    fun leaveTurnedDown(step: Int) {
        steps[device] = step
    }

    fun killEffect() {
        effectDead = true
    }

    fun killMeter() {
        meterDead = true
    }

    /** The loudest that a sudden sound can get in the room, in dB relative to full scale at full volume. */
    fun ceilingDb(): Double {
        val held = setting.takeIf { effectInPlace && !bypasses && !tunnelled } ?: return volumeDb(step)
        return min(aheadDb(step) + held.inputGainDb, held.limiterThresholdDb) + held.trimDb + behindDb(step)
    }

    /** What a steady sound becomes in the room, on the same scale. */
    fun roomDb(sound: Double): Double {
        val step = if (muted) 0 else step
        val arrives = arrivesDb(sound, step)
        val held = setting.takeIf { effectInPlace && !bypasses && !tunnelled } ?: return arrives + behindDb(step)
        return min(arrives + mixedDownDb + held.inputGainDb, held.limiterThresholdDb) + held.trimDb + behindDb(step)
    }

    /** How loud a sound still is when it gets to the effects. */
    private fun arrivesDb(sound: Double, step: Int) = (sound + aheadDb(step)).let { it + addsDb(it) }

    companion object {
        const val SURROUND = " with surround sound"
        const val ANSWER_MS = 80L

        /** The longest piece of sound that a TV mixes at once. */
        const val MIXED_AT_ONCE_MS = 50L
        const val LOUDEST_STEP = 20

        /** Stands for a film that is completely silent for a moment. */
        const val NOTHING_DB = -96.0

        /** Android's meter shows the average of the last half second. */
        const val AVERAGED_STEPS = 10
    }
}
