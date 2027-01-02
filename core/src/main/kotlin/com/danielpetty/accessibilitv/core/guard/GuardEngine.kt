package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.ads.AdHintTracker
import com.danielpetty.accessibilitv.core.learn.LearnedResponse
import com.danielpetty.accessibilitv.core.settings.ActiveProtection
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Situation
import com.danielpetty.accessibilitv.core.settings.protectionIn
import kotlin.math.abs
import kotlin.math.floor

/**
 * Runs the guard. It keeps the sound effect in place, tells it what to do, and notices when sound gets past it.
 *
 * Everything that touches the TV sits behind [Effect], [Meter], [Volume], [Tone] and [PathReport], so that lost effects,
 * dead meters and stubborn volumes can be tried out in tests. All calls come from one thread.
 */
class GuardEngine(
    private val effect: Effect,
    private val meter: Meter,
    private val volume: Volume,
    private val tone: Tone,
    report: PathReport,
    memory: GuardMemory = GuardMemory(),
    /** Called after every loud moment, and again when somebody then turns the TV down. Its time is on the clock of [tick]. */
    private val loudMoment: (LoudMoment) -> Unit = {},
    /** Called whenever there is something new to keep. */
    private val remember: (GuardMemory) -> Unit = {},
) {
    var memory = memory
        private set

    /** Knows sounds that come again. Null when the person does not want that. */
    var learned: LearnedResponse? = null

    /** Tell this what the media sessions show. */
    val ads = AdHintTracker(memory.adPatterns) { app, pattern -> keep { it.copy(adPatterns = it.adPatterns + (app to pattern)) } }

    private val gains = memory.gains.toMutableMap()
    private val setByEar = memory.setByEar.toMutableSet()
    private val controller = GuardController(gains, setByEar, UsualLoudness(memory.quietVoices), ::madeUp)
    private val watch = PathWatch()
    private var gainsSavedMs = 0L

    /** When the last step began. */
    private var tickMs = 0L
    private var output: String? = null
    private var device = ""
    private var isSoundbar = false
    private var outputSinceMs = 0L
    private var app: String? = null
    private var appSinceMs = 0L
    private var wasTunnelled = false
    private var wasAwake = false
    private var awakeMs = 0L

    /** Since when a channel or an HDMI input of the TV itself is shown, and whether that counts as playing by now. */
    private var inputSinceMs: Long? = null
    private var inputPlays = false
    private var wasInput = false

    /** For how many steps something was heard here that may be its own sound, see [comesThrough]. */
    private var inputSteps = 0

    /** What plays went past the guard in the step before this one. */
    private var goesPast = false

    /** Since when nothing plays and nothing can be heard, and the same while the TV is awake and no check runs. */
    private var pausedSinceMs: Long? = null
    private var idleSinceMs: Long? = null

    // The effect.
    private var effectWorks = false

    /** The last effect that was built did work. Stays true when it is lost, until the attempt to replace it. */
    private var wasGuarded = false
    private var buildNeeded = true
    private var buildAtMs = 0L
    private var failures = 0
    private var askedMs = 0L

    /** Goes up whenever effect or meter are lost or built, because readings from before and after do not compare. */
    private var generation = 0

    // The way that sound takes.
    private val finder = PathFinder(report) { aheadDb, askedMs -> said = VolumeSaid(aheadDb, askedMs, tickMs) }

    /** For how many steps the guard has heard sound, by app and output. */
    private val heardSteps = mutableMapOf<String, Int>()

    /** App and output for which effect and meter were built again last, because nothing was heard. */
    private var lookedFor: String? = null
    private var lookedAtMs = 0L

    /** The same for sound that Android mixes elsewhere. Once is enough, because it can be meant to be that way. */
    private val movedFor = mutableSetOf<String>()

    // The meter.
    private var meterWorks = false
    private var meterAtMs = 0L
    private var level: Double? = null

    /** How much quieter sound gets on its way to the meter, in dB. */
    private var aheadOfMeterDb = 0.0
    private var nothingSinceMs: Long? = null
    private var meterSinceMs = 0L
    private var meterFailures = 0

    // The volume.
    private var keeper = VolumeKeeper()

    /** What was turned down before this guard has started, as far as it knows. */
    private var notedBefore = memory.loweredVolumes

    /** Outputs on which somebody has set the volume since this guard started. That is newer than any note from before. */
    private val chosenSinceStart = mutableSetOf<String>()

    /** The app that the TV was turned down for last, or is taken to be. */
    private var loweredFor: String? = null

    /** The volume stays as it is until another app plays, because the person or the TV wants it that way. */
    private var settled = false

    /** To which step the TV was turned down before the person wanted it another way. Null when it was the TV. */
    private var settledFrom: Int? = null

    /** How far down the TV may go. At step 1, the key "mute" looks like "volume down", and many mute the advertisements of a channel. */
    private var lowestStep = 1

    /** Apps in which the person has turned the TV back up, and when. That is their wish for today, and not for ever. */
    private val turnedUpMs = mutableMapOf<String?, Long>()

    /** How loud the TV was before it was turned down, and when. Soon going back up to there says nothing about the voices in what plays. */
    private var turnedDownFromDb = Double.NEGATIVE_INFINITY
    private var turnedDownAtMs = 0L

    /**
     * What was held on this output when the guard has started, when sound has moved there, or before the guard has turned the
     * TV down. With the volume somewhere else, that is not the same any more, see [heldAt]. Null once somebody has set it by ear.
     */
    private var heldBefore: HeldVolume? = null

    /** The volume has just gone down to make up for what is held, and it is not certain yet whether the TV leaves it there. */
    private var returned: TurnedDown? = null

    /** Outputs on which it does not. */
    private val keepsVolume = mutableSetOf<String>()

    /** The pause in which it has come back by a single step. That can be the TV or somebody with a remote control, so it stays there. */
    private var leftAloneSinceMs: Long? = null

    /** The note about what the volume makes up for is out of date, see [rememberMadeUp]. */
    private var isMadeUpAnew = false

    /** Extra trim that hides a big jump between two volume steps. It is there before the jump and fades afterwards. */
    private var cushion = 0.0
    private var cushionedAtMs: Long? = null

    /** What the guard has turned down for nothing, before it knew where the volume is applied. Never above 0, and fading. */
    private var needlessDb = 0.0
    private var needlessFadeDb = NEEDLESS_FADE_DB

    /**
     * For how many steps somebody has listened since it was last certain that the guard judges this output rightly, and since
     * the protection was switched on or off.
     */
    private var listenedSteps = 0

    /** For how many steps there has been sound without a break, and when there was any last. The guard's own tone is none. */
    private var soundSteps = 0
    private var heardAtMs = LONG_AGO

    /** When there was last something that somebody listens to, see [isListening]. */
    private var listenedAtMs = LONG_AGO

    /** When that tone was over. */
    private var toneOverMs = LONG_AGO

    /** Whether the protection was on when something was heard last. Otherwise nothing of that was turned down for nothing. */
    private var wasHeldDown = true

    /** Outputs on which Android has no say in the volume, as far as a quick look can tell. */
    private val volumeTaken = mutableMapOf<String, Boolean>()

    /** Outputs whose volume has moved, so Android does have a say in it, even if it does not let apps change it. */
    private val movingVolumes = mutableSetOf<String>()

    /** What the guard has turned the volume down to last. */
    private var turnedDown: TurnedDown? = null

    /** Outputs on which that does not work, because the soundbar puts its own number back, and those that had another chance after that. */
    private val stubborn = mutableSetOf<String>()
    private val triedAgain = mutableSetOf<String>()

    /** Outputs on which the checks do without any change of the volume, because another number came back once. */
    private val leftAlone = mutableSetOf<String>()

    /** The last step that was certain, or the one that the guard has set since. Null until there is one on this output. */
    private var seenStep: Int? = null

    /** The last look at which the step was certain. */
    private var certainMs = 0L

    /** The step at the last look, certain or not, and since when it has been there. */
    private var shownStep: Int? = null
    private var steppedMs = 0L

    /** The lowest one of all steps that have followed each other closely up to that one. */
    private var lowestLately = 0

    /** Whether somebody has set the volume without the keys since it was last certain. */
    private var isSetAtOnce = false

    /** Steps that were there for a moment after a certain one, too short to be certain themselves. */
    private val passingSteps = mutableSetOf<Int>()

    /** Whether Android turns the sound down ahead of the effect, by output, where it has said so itself. */
    private val saidAhead = mutableMapOf<String, Boolean>()

    /** The last word on that came right after the output had connected. It may be different by now, and a check would show that. */
    private var saidEarly = false

    /** What Android has just said about that, until it is certain which output it is about. */
    private var said: VolumeSaid? = null

    /** For how many steps sound was louder than it can be when Android turns it down ahead of the effect, and from when on that counts. */
    private var tooLoudSteps = 0
    private var tooLoudFromMs = 0L

    /** Until then, the meter may show something that is no media, and since when that has been so. */
    private var othersUntilMs = 0L
    private var othersSinceMs: Long? = null

    // Loud moments.
    private val spikes = SpikeDetector()
    private var loud: LoudMoment? = null

    /** Since when the sound has been turned down for something that is about to be loud, or is loud as expected. */
    private var aheadSinceMs: Long? = null
    private var lastLoud: LoudMoment? = null

    // The checks.
    private var soundCheck: SoundCheck? = null
    private var checkStep: CheckStep? = null

    /** The sound went off while the TV showed a channel or an input of its own. */
    private var checksInput = false
    private var checkTrim = 0.0
    private var outputCheck: RunningOutputCheck? = null
    private var outputCheckTries = 0

    /** What the last check of this output has shown. It counts once the next one shows the same. */
    private var shownBefore: OutputTraits? = null

    /**
     * The meter sits behind the effect, so it shows what the limits leave of the tone. They follow the volume, so the tone
     * would seem to do that as well.
     */
    private var hidesTone = false

    /** How many checks have failed on this output because hardly anything of the tone arrived. */
    private var faintChecks = 0

    /** Outputs that need no check until the guard starts again, or until something shows that they may have changed their ways. */
    private val checkedOutputs = mutableSetOf<String>()

    /** Headphones and soundbars that may not do any more what was measured, because they have connected again since then. */
    private val doubtful = mutableSetOf<String>()

    private class RunningOutputCheck(
        val check: OutputCheck,
        val startMs: Long,
        val generation: Int,
        val step: Int,
        /** Where the volume goes at the end of the check. Null when it stays as it is. */
        val lowerStep: Int?,
        /** Android refused to change the volume when the check began. */
        val isVolumeTaken: Boolean,
        /** How loud the tone is where the limits have to let it through, and null where they stay as they are. */
        val letThroughDb: Double?,
        /** Some app had a player for something else than media all along, although nothing came out of it. */
        val hadOthers: Boolean,
    ) {
        /** The step that this class set last. Any other one is the doing of a person or of the TV. */
        var expected = step
        val isLowered get() = expected != step
    }

    private class TurnedDown(val from: Int, val to: Int, val atMs: Long)

    /** How far Android turned the sound down ahead of the effect when it was asked at [askedMs]. */
    private class VolumeSaid(val aheadDb: Double, val askedMs: Long, val cameMs: Long)

    /** Something has started to play. */
    fun playerStarted(nowMs: Long) {
        controller.newSound(nowMs)
        watch.newSound()
        lookedFor = null
    }

    /** Something has started, stopped or changed places. */
    fun playersChanged(nowMs: Long) = finder.playersChanged(nowMs)

    /** Outputs came or went. Android may have moved or closed the effect in the process, so it is built again. */
    fun outputsChanged(nowMs: Long) {
        askedMs = 0
        movedFor.clear()
        if (effectWorks) buildAgain(nowMs + SETTLE_MS)
    }

    /** Finds out with the person's help whether the sound of [app] goes through the guard. */
    fun startSoundCheck(app: String, nowMs: Long) {
        soundCheck = SoundCheck(app, nowMs)
    }

    /** The person says whether the sound went off during the check. */
    fun answerSoundCheck(wentQuiet: Boolean) {
        val key = GuardMemory.checkKey(soundCheck?.app ?: return, output.orEmpty(), checksInput)
        keep { it.copy(soundChecks = it.soundChecks + (key to wentQuiet)) }
        soundCheck = null
        watch.startOver()
    }

    fun cancelSoundCheck() {
        soundCheck = null
    }

    /** Forgets everything about [app], for example after it was updated and behaves differently. */
    fun forgetApp(app: String) {
        gains -= app
        setByEar -= app
        turnedUpMs -= app
        controller.forgetVoices(app)
        ads.forget(app)
        if (app == this.app) {
            settled = false
            watch.startOver()
        }
        heardSteps.keys.removeAll { it.startsWith("$app@") }
        keep { it.without(app) }
    }

    /**
     * The volume was turned down on these outputs while the guard was gone, see [turnDownWithoutGuard]. Somebody may have
     * pressed a key just before that, so this counts for more than what the guard has noted itself. Call it soon after the
     * start. By then the guard may have changed the volume as well, and it may hear the same thing twice. When all of this
     * is newer than whatever any guard has noted ([isNewest]), nothing else counts.
     */
    fun takeOver(lowered: Map<String, LoweredVolume>, isNewest: Boolean = false) {
        val news = lowered.filter { (output, note) -> note != notedBefore[output] && output !in chosenSinceStart }.mapValues { (output, note) ->
            val own = memory.loweredVolumes[output].takeUnless { isNewest }
            val isNewer = own != null && own != notedBefore[output]
            when {
                own == null -> note
                // It has turned the TV further down for the app that plays. Or the one before it had, and nobody has touched it since.
                own.from == note.to && (isNewer || volume.step == own.to) -> own.copy(from = note.from)
                // Somebody had chosen another step before that.
                isNewer -> own
                else -> note
            }
        }
        notedBefore = notedBefore + lowered
        keep { it.copy(loweredVolumes = it.loweredVolumes + news) }
        val note = news[device] ?: return
        keeper = VolumeKeeper(note)
    }

    /** One step. Call it every [GuardController.TICK_MS] while something plays. */
    fun tick(nowMs: Long, state: TvState, settings: Settings): GuardStatus {
        val unseenMs = nowMs - tickMs
        tickMs = nowMs
        val tv = withInput(state, nowMs)
        noticeChanges(tv, nowMs)
        val isAd = ads.hint(nowMs).let { it.isAd && it.app == tv.app }
        val protection = settings.protectionIn(Situation(tv.app, tv.minuteOfDay, isAd))
        val step = volume.look(tv.device, nowMs)
        noticeJump(step, unseenMs)
        noticeStep(step)
        noticeVolume(step, tv, nowMs)
        readMeter(nowMs)
        noticeFullVolume(step, tv, nowMs)
        noticeVolumeAhead(nowMs)
        val traits = traitsOf(tv.output)
        // Where Android has no say in the volume, it does not move. So when it does, the limits must not wait for the reason.
        val volumeDb = if (traits.volumePlace == VolumePlace.ELSEWHERE && seenStep.let { it != null && it != step }) volume.dbOf(step) else volumeAheadDb(step, traits)
        // Nobody chose this one, but to the guard it is the same.
        val aheadDb = volumeDb + if (finder.isHalved) HALF_DB else 0.0
        val path = findPath(tv, nowMs).takeUnless { looksForSound(it, tv, nowMs) }
        val isVolumeCertain = isVolumeCertain(tv.output, traits, volumeDb)
        val isHeard = isHeard(tv)
        soundSteps = if (isHeard) soundSteps + 1 else 0
        val hearsOthers = !comesThrough(tv) && hearsOthers(tv, nowMs)
        if (tv.isInput && !goesPast && isHeard && !hearsOnlyClicks() && !hearsOthers) inputSteps++
        // A voice over an input says as little about it as one over the home screen says about a film.
        val heard = if (comesThrough(tv)) tv else tv.copy(playing = false)
        if (isHeard) heardAtMs = nowMs
        if (isHeard && isListening(heard)) {
            if (protection.enabled != wasHeldDown) listenedSteps = 0
            wasHeldDown = protection.enabled
            listenedSteps++
            listenedAtMs = nowMs
        }
        // The guard may have to start again before it knows better.
        if (!isVolumeCertain && listenedSteps >= LISTENED_STEPS && (tv.output in memory.chosenByEar) != wasHeldDown) {
            keep { it.copy(chosenByEar = if (wasHeldDown) it.chosenByEar + tv.output else it.chosenByEar - tv.output) }
        }
        // A meter behind the effect would hear what the guard does with a sound that it knows, and answer to that. And there
        // is nothing to learn while it is only a guess how loud everything is. What was measured another time is more than that.
        val learned = learned.takeIf { (isVolumeCertain || traits.heard) && !traits.meterAfterEffect }
        returnHeld(tv, nowMs)

        val wanted = controller.tick(
            Moment(
                elapsedMs = nowMs,
                protection = protection,
                app = tv.app,
                isAd = isAd,
                rmsDb = level.takeUnless { checkStep == CheckStep.SILENT || outputCheck != null },
                meterAfterEffect = traits.meterAfterEffect,
                volumeDb = aheadDb,
                speech = tv.speech,
                expectedDb = learned?.expectedDb(nowMs),
                output = tv.output,
                isVolumeCertain = isVolumeCertain,
                playing = heard.playing,
            ),
        )
        aheadSinceMs = if (controller.aheadDb < NOTICEABLE_DB) null else aheadSinceMs ?: nowMs
        noticeLoudness(heard, isAd, learned, nowMs)
        fadeCushion()
        fadeNeedless(tv, nowMs)
        val extraTrim = cushion + needlessDb + runSoundCheck(tv, nowMs) + runOutputCheck(step, tv, nowMs)
        val letThroughDb = outputCheck?.letThroughDb
        // How loud the tone of the check arrives must not depend on anything else.
        val heldDb = if (outputCheck == null) controller.heldDb else 0.0
        val setting = if (letThroughDb != null) {
            wanted.lettingThrough(letThroughDb, extraTrim)
        } else {
            wanted.copy(trimDb = maxOf(GuardController.MUTE_DB, wanted.trimDb - controller.heldDb + heldDb + extraTrim))
        }
        // An app may be heard already in the step after an input, in which nothing plays yet for everything else here.
        val silenced = keepEffect(setting, state, nowMs)
        aheadOfMeterDb = aheadDb + if (traits.meterAfterEffect) setting.inputGainDb + setting.trimDb else 0.0

        val passedCheck = memory.soundChecks[GuardMemory.checkKey(tv.app, tv.output, tv.isInput)]
        val signs = PathSigns(
            effectWorks, tv.playing, meterWorks, level,
            // An input that has come through before is just silent. Any other one goes past the guard, whatever the volume.
            faint = if (tv.isInput) comesThrough(tv) else isFaint(),
            muted = volume.step == 0,
            path = path,
            failedSoundCheck = passedCheck == false,
            onlyClicks = hearsOnlyClicks(),
            others = hearsOthers,
            isInput = tv.isInput,
        )
        val coverage = watch.update(signs, nowMs)
        goesPast = coverage == Coverage.BYPASSED
        // Sound may have moved to another output in a moment of silence, so the volume waits for the next step.
        if (!silenced) keepVolume(coverage, protection, traits, tv, nowMs)
        rememberHeld()
        saveGains(nowMs)
        return GuardStatus(
            enabled = protection.enabled,
            coverage = coverage,
            playing = tv.playing,
            app = tv.app,
            isInput = tv.isInput,
            output = tv.output,
            traits = memory.outputs[tv.output],
            strength = protection.strength,
            isAd = isAd,
            meterWorks = meterWorks,
            loudnessDb = controller.loudnessDb,
            gainDb = setting.inputGainDb + setting.trimDb - heldDb,
            volumeLowered = keeper.isLowered,
            isLoweringDoubtful = isLoweringDoubtful(traits, tv),
            isConfirmed = path == SoundPath.GUARDED || passedCheck == true,
            // Only the silence speaks for it, and an app that came through before may just be silent.
            isDoubtful = coverage == Coverage.BYPASSED && path == null && passedCheck != false && !tv.isInput && cameThrough(tv),
            check = checkStep,
            learned = learned?.status,
        )
    }

    /**
     * What the TV itself shows counts as playing. Nothing of it can be heard here unless it comes through the effect after all, so
     * everything else follows from that. But the volume may still be higher for what was held in the app before it, and it only goes
     * down in a pause, see [returnHeld]. So there is time for that first. Nothing plays for one step after it either, because its
     * silence says nothing about the sound of an app.
     */
    private fun withInput(tv: TvState, nowMs: Long): TvState {
        inputSinceMs = if (tv.isInput && !tv.playing && tv.awake) inputSinceMs ?: nowMs else null
        val hasPlayed = inputPlays
        inputPlays = inputSinceMs.let { it != null && nowMs - it >= INPUT_MS }
        return tv.copy(playing = inputPlays || tv.playing && !hasPlayed)
    }

    /** Whether Android may have a new number for the volume, and the sound is as loud as before. */
    private fun isLoweringDoubtful(traits: OutputTraits, tv: TvState): Boolean {
        // Many TVs only let their own remote control turn that down.
        if (tv.isInput) return true
        // An app may send surround sound just as it is, and many boxes can only mute that.
        if (tv.output != tv.device) return true
        // Android does not say whether a soundbar has followed. Only where Android turns the sound down itself, that is certain.
        return tv.soundbar && !(traits.volumePlace == VolumePlace.BEFORE_EFFECT && (isMeasured(tv.output) || tv.output in saidAhead))
    }

    /** Puts everything back and lets go. The TV sounds as if the guard had never been there. */
    fun stop() {
        endOutputCheck()
        // Otherwise the note stays, for the next time the guard starts: on a TV that is muted, and while sound is moving.
        giveBack()
        rememberLowered()
        // What is held comes back together with everything else, unless the volume goes down for it.
        returned?.let { settle(it, it.to) }
        lowerByHeld()?.let { settle(it, it.to) }
        rememberHeld()
        rememberGains()
        meter.release()
        effect.release()
        effectWorks = false
        meterWorks = false
        wasGuarded = false
        buildAgain(0)
    }

    private fun noticeChanges(tv: TvState, nowMs: Long) {
        val isNew = tv.output != output
        if (isNew) {
            // What the check has lowered is on the old output now. It comes back when that one is in use again.
            if (outputCheck != null) stopTone()
            outputCheck = null
            soundCheck = null
            outputCheckTries = 0
            faintChecks = 0
            turnedDown = null
            turnedDownFromDb = Double.NEGATIVE_INFINITY
            shownBefore = memory.outputs[tv.output]?.takeIf { it.heard }
            hidesTone = traitsOf(tv.output).meterAfterEffect
            seenStep = null
            shownStep = null
            passingSteps.clear()
            isSetAtOnce = false
            listenedSteps = 0
            heardAtMs = LONG_AGO
            returned = null
            said = null
            heldBefore = memory.held[tv.device]
            controller.hold(heldBefore?.db ?: 0.0)
            needlessDb = memory.comesBack[tv.output] ?: 0.0
            needlessFadeDb = SLOW_FADE_DB
            // Android keeps a volume for each device, so one that was left turned down is still turned down.
            keeper = VolumeKeeper(memory.loweredVolumes[tv.device])
            if (tv.device != device) settled = false
            // An app can take another way there.
            watch.startOver()
            if (output != null) outputsChanged(nowMs)
            outputSinceMs = nowMs
            output = tv.output
            device = tv.device
            isSoundbar = tv.soundbar
        }
        if (tv.awake && (isNew || !wasAwake)) doubt(tv, nowMs)
        if (tv.awake && !wasAwake) {
            // Somebody who was quick with the volume keys looks the same as a soundbar that goes its own way. Another evening will
            // tell. But some soundbars are a notch quieter after each try, so there is only one.
            stubborn.removeAll(triedAgain::add)
            if (nowMs - awakeMs > LONG_SLEEP_MS) controller.forgetProgramme()
        }
        if (tv.awake) awakeMs = nowMs
        wasAwake = tv.awake
        // What comes through to headphones may go past the guard to the speakers, and so may the input of another app.
        if (isNew || tv.app != app || !tv.isInput) inputSteps = 0
        if (tv.app != app) {
            app = tv.app
            appSinceMs = nowMs
            settled = false
            turnedDownFromDb = Double.NEGATIVE_INFINITY
            finder.startOver()
            watch.startOver()
        }
        // An app can play channels from the internet itself, and show others that it never gets hold of.
        if (tv.isInput != wasInput) watch.startOver()
        wasInput = tv.isInput
        if (tv.playing) {
            // What the player before this one has said about its sound is over with it.
            if (wasTunnelled && !tv.tunnelled) watch.startOver()
            wasTunnelled = tv.tunnelled
        }
        // Nothing plays while someone walks through the menus either, but the clicks can be heard. And what does not come through
        // is no louder for what is held.
        val quiet = (!tv.playing || !comesThrough(tv)) && (level == null || hearsNothing())
        pausedSinceMs = if (quiet) pausedSinceMs ?: nowMs else null
        idleSinceMs = if (quiet && tv.awake && !tv.isInput) idleSinceMs ?: nowMs else null
    }

    /**
     * Headphones and soundbars can set their volume themselves on one evening, and leave it to Android on the next. So what is
     * known about them has to show again each time they connect, and when the TV wakes up. Those that have changed before start
     * out like new ones. Then the limits may be too low for a while, but never too high. Only the place of the meter stays
     * known, because that is up to the TV.
     */
    private fun doubt(tv: TvState, nowMs: Long) {
        outputSinceMs = nowMs
        val known = memory.outputs[tv.output]
        if (known == null) usualTraits -= tv.output else usualTraits.putIfAbsent(tv.output, known)
        if (!mayTakeVolume(tv)) return
        if (tv.output in memory.changing) keep { it.copy(outputs = it.outputs + (tv.output to OutputTraits(meterAfterEffect = known?.meterAfterEffect == true))) }
        doubtful += tv.output
        checkedOutputs -= tv.output
        outputCheckTries = 0
        // Nobody has heard yet what comes of that when it is wrong now.
        listenedSteps = 0
        saidAhead -= tv.output
        finder.askAgain(nowMs)
    }

    // ---- Effect

    /** Returns true when there was a moment of silence. */
    private fun keepEffect(setting: EffectSetting, tv: TvState, nowMs: Long): Boolean {
        if (effectWorks) {
            val ask = nowMs - askedMs >= ASK_MS
            if (ask) askedMs = nowMs
            if (ask && !effect.answers() || !effect.apply(setting)) {
                effectWorks = false
                generation++
                buildAgain(nowMs)
            }
        }
        if (!buildNeeded || nowMs < buildAtMs) return false
        // While an effect is being replaced, nothing holds sound down. So there is no sound for that moment.
        val silence = wasGuarded && (tv.playing || tv.isInput) && level != PathWatch.ZERO_DB
        // There is none while the volume is just changing. An effect that works can wait for that.
        if (silence) return volume.quietly(canWait = effectWorks, isSoundbar = tv.soundbar) { build(setting, nowMs) }
        build(setting, nowMs)
        return false
    }

    private fun build(setting: EffectSetting, nowMs: Long) {
        generation++
        finder.startOver()
        meter.release()
        effectWorks = effect.build(setting)
        wasGuarded = effectWorks
        buildNeeded = !effectWorks
        failures = if (effectWorks) 0 else failures + 1
        askedMs = nowMs
        buildAtMs = nowMs + RETRY_MS[(failures - 1).coerceIn(RETRY_MS.indices)]
        buildMeter(nowMs)
    }

    private fun buildAgain(atMs: Long) {
        buildNeeded = true
        buildAtMs = atMs
    }

    // ---- Meter

    private fun buildMeter(nowMs: Long) {
        level = null
        nothingSinceMs = null
        val works = meter.build()
        if (works) meterSinceMs = nowMs else loseMeter(nowMs)
        meterWorks = works
    }

    private fun loseMeter(nowMs: Long) {
        if (meterWorks && nowMs - meterSinceMs > METER_LASTED_MS) meterFailures = 0
        generation++
        meterWorks = false
        meterAtMs = nowMs + METER_RETRY_MS[meterFailures.coerceAtMost(METER_RETRY_MS.lastIndex)]
        meterFailures++
    }

    private fun readMeter(nowMs: Long) {
        if (!meterWorks) {
            level = null
            if (buildNeeded || nowMs < meterAtMs) return
            buildMeter(nowMs)
            // A meter that is newer than the effect may sit on another output, and would then vouch for an effect that
            // does nothing. So as soon as Android allows a meter again, both are built again.
            if (meterWorks) buildAgain(nowMs)
            return
        }
        level = meter.levelDb()
        if (level == null) {
            meter.release()
            loseMeter(nowMs)
        }
    }

    /** The meter shows nothing, also when [hiddenDb] of what there is does not reach it. */
    private fun hearsNothing(hiddenDb: Double = 0.0) = level.let { it != null && (it == PathWatch.ZERO_DB || it + hiddenDb <= PathWatch.NOTHING_DB) }

    /** Somebody hears what the guard makes of the sound, as far as it can tell. Clicks in the menus are not enough for that. */
    private fun isHeard(tv: TvState, hiddenDb: Double = 0.0) = effectWorks && (tv.playing || tv.others && !hearsOnlyClicks() && !hearsTone()) && !hearsNothing(hiddenDb)

    /** The meter goes on hearing the tone for half a second. */
    private fun hearsTone() = outputCheck != null || tickMs - toneOverMs < TONE_GONE_MS

    /**
     * Somebody listens to what [isHeard]. Some apps beep in their menus through a player that goes on in silence, so what is
     * no media has to last for a second. Nobody settles for how loud a film is by that.
     */
    private fun isListening(tv: TvState) = !hearsOnlyClicks() && (tv.playing || soundSteps >= LASTING_STEPS)

    /**
     * Whether what can be heard here is what plays. On most TVs, an input never comes through. Then it is a voice, or the clicks
     * of a menu.
     */
    private fun comesThrough(tv: TvState) = !tv.isInput || inputSteps >= KNOWN_STEPS

    private fun hearsOnlyClicks() = level.let { it != null && meter.peakDb > PathWatch.ZERO_DB && meter.peakDb - it > CLICK_DB }

    /** The volume is so low that quiet sound may disappear on its way to the meter, or the TV is muted. */
    private fun isFaint() = volume.step == 0 || aheadOfMeterDb <= FAINT_DB

    /**
     * The meter may hear something that is no media, such as a voice that reads out the screen or an alarm. Some apps have a
     * player for their beeps that goes on in silence. So what has gone on for very long beside one is not that.
     */
    private fun hearsOthers(tv: TvState, nowMs: Long): Boolean {
        val since = othersSinceMs ?: return false
        return nowMs < othersUntilMs && (!tv.others || nowMs - since < LONGEST_VOICE_MS)
    }

    // ---- The way that sound takes

    /** Where the sound goes according to Android, or null when that is not certain. */
    private fun findPath(tv: TvState, nowMs: Long): SoundPath? {
        if (!tv.playing || !effectWorks) {
            finder.startOver()
            return SoundPath.PAST.takeIf { tv.playing && tv.tunnelled }
        }
        val heard = if (level == null || isFaint()) null else !hearsNothing()
        // A player that wants its sound tied to the picture does not always get it. What Android says counts more.
        val path = finder.find(nowMs, heard) ?: SoundPath.PAST.takeIf { tv.tunnelled }
        // What an input does says nothing about the app that shows it.
        if (tv.app != null && !tv.isInput) rememberPath(path, heard == true && !hearsOnlyClicks(), GuardMemory.checkKey(tv.app, tv.output))
        return path
    }

    /** One bad finding is enough. A good one takes a while, because the previews in a menu prove nothing about the films. */
    private fun rememberPath(path: SoundPath?, heard: Boolean, key: String) {
        if (path == SoundPath.PAST || path == SoundPath.OTHER_MIXER) heardSteps -= key else if (heard) heardSteps.merge(key, 1, Int::plus)
        val goesThrough = when (path) {
            SoundPath.GUARDED -> true
            SoundPath.PAST -> false
            // This may well be over once the effect has been built again.
            SoundPath.OTHER_MIXER -> if (key in movedFor) false else return
            null -> return
        }
        if (memory.paths[key] == goesThrough || goesThrough && !isTrusted(key)) return
        keep { it.copy(paths = it.paths + (key to goesThrough)) }
    }

    private fun isTrusted(key: String) = heardSteps.getOrDefault(key, 0) >= TRUSTED_STEPS

    private fun cameThrough(tv: TvState): Boolean {
        val app = tv.app ?: return false
        return memory.goesThrough(app, tv.output) ?: isTrusted(GuardMemory.checkKey(app, tv.output))
    }

    /**
     * When Android closes an output it can leave effect and meter behind on another one, where they look healthy and do
     * nothing. So this builds them again when Android says so, or when it says nothing and an app plays while the meter
     * shows nothing at all. But not at every silence in a film. Returns true when it does, because then nobody knows yet
     * where the sound will go.
     */
    private fun looksForSound(path: SoundPath?, tv: TvState, nowMs: Long): Boolean {
        nothingSinceMs = if (level == PathWatch.ZERO_DB && tv.playing && effectWorks) nothingSinceMs ?: nowMs else null
        if (!tv.playing || !effectWorks || path == SoundPath.GUARDED || path == SoundPath.PAST) return false
        val key = GuardMemory.checkKey(tv.app, tv.output)
        val missing = nothingSinceMs.let { it != null && nowMs - it >= SUSPICIOUS_MS } && (lookedFor != key || nowMs - lookedAtMs >= LOOK_AGAIN_MS)
        val moved = path == SoundPath.OTHER_MIXER && movedFor.add(key)
        if (!missing && !moved) return false
        lookedFor = key
        lookedAtMs = nowMs
        buildAgain(nowMs)
        return true
    }

    // ---- Loud moments

    private fun noticeLoudness(tv: TvState, isAd: Boolean, learned: LearnedResponse?, nowMs: Long) {
        // The test tone and the silence of the checks are no part of any programme.
        val isProgramme = tv.playing && checkTrim == 0.0
        val momentDb = controller.momentDb.takeIf { isProgramme }
        if (momentDb == null) {
            // Whoever stops a film because of a loud sound wants to find that in the list.
            if (!tv.playing) loud?.let { lastLoud = it.copy(durationMs = nowMs - it.at).also(loudMoment) }
            loud = null
            return spikes.reset()
        }
        learned?.hear(nowMs, momentDb, meter)
        val finished = spikes.add(nowMs, momentDb, controller.voicesDb)
        val now = finished ?: spikes.current ?: return
        // What is only noticed now may have begun a while ago. Then turning down since then came too late.
        val expected = aheadSinceMs.let { it != null && nowMs - it >= SpikeDetector.WINDOW_MS }
        val before = loud ?: LoudMoment(now.atMs, tv.app, isAd, now.peakDb, controller.leftDb, 0, expected = expected)
        val moment = before.copy(isAd = before.isAd || isAd, loudDb = now.peakDb, leftDb = maxOf(before.leftDb, controller.leftDb), durationMs = now.durationMs)
        loud = moment.takeIf { finished == null }
        if (finished != null) lastLoud = moment.also(loudMoment)
    }

    /** Somebody has turned the TV down. */
    private fun noticeReaction(nowMs: Long) {
        loud = loud?.copy(turnedDown = true)
        val last = lastLoud?.takeIf { loud == null && !it.turnedDown && nowMs - it.at - it.durationMs < REACTION_MS } ?: return
        lastLoud = last.copy(turnedDown = true).also(loudMoment)
    }

    // ---- Volume

    private fun traitsOf(output: String): OutputTraits =
        memory.outputs[output] ?: OutputTraits(if (volumeTaken[output] == true) VolumePlace.ELSEWHERE else VolumePlace.BEFORE_EFFECT)

    /** The same, but without anything that has only been true for the first seconds. */
    private val usualTraits = mutableMapOf<String, OutputTraits>()

    /** Whether the tone has shown who sets the volume of [output], and nothing has happened since then that could change it. */
    private fun isMeasured(output: String) = traitsOf(output).heard && output !in doubtful

    /** How far Android turns the sound down at [step] before it reaches the effect, as far as that counts. */
    private fun volumeAheadDb(step: Int, traits: OutputTraits) = when (traits.volumePlace) {
        VolumePlace.BEFORE_EFFECT -> maxOf(volume.dbOf(step), GuardController.LOWEST_VOLUME_DB)
        VolumePlace.AFTER_EFFECT -> volume.dbAnyway(step)
        VolumePlace.ELSEWHERE -> 0.0
    }

    /** All that [step] does to the sound in the room. */
    private fun volumeInRoomDb(step: Int) =
        volume.dbOf(step) + if (traitsOf(output.orEmpty()).volumePlace == VolumePlace.AFTER_EFFECT) volume.dbAnyway(step) else 0.0

    /**
     * Whether the [traits] of [output] say more than what is usual, at least about the volume. Only that it comes before the
     * effect is ever a guess. Near full volume, that makes no difference.
     */
    private fun isVolumeCertain(output: String, traits: OutputTraits, volumeDb: Double) =
        traits.volumePlace != VolumePlace.BEFORE_EFFECT || isMeasured(output) || output in saidAhead || volumeDb > -SAME_DB

    /**
     * From now on, sound on [output] is judged by these [traits], with the volume at [step]. What came of a wrong idea of its
     * volume is put right. When the limits go up, the sound follows slowly.
     */
    private fun judgeBy(traits: OutputTraits, output: String, step: Int) {
        val louderDb = volumeAheadDb(step, traits) - volumeAheadDb(step, traitsOf(output))
        if (louderDb != 0.0) controller.correctLoudness(louderDb)
        val isSettled = listenedSteps >= LISTENED_STEPS || output in memory.chosenByEar
        if (hasChanged(traits, output)) keep { it.copy(changing = it.changing + output) }
        keep { it.copy(outputs = it.outputs + (output to traits)) }
        if (isVolumeCertain(output, traits, volumeAheadDb(step, traits))) forgetListener(output)
        if (louderDb <= 0 || !wasHeldDown) return
        needlessDb -= louderDb
        needlessFadeDb = NEEDLESS_FADE_DB
        if (isSettled) keepAsHeard(step)
    }

    /** Whether somebody else sets the volume of [output] now than before. When it has just connected, the last word on that is not spoken yet. */
    private fun hasChanged(traits: OutputTraits, output: String): Boolean {
        if (tickMs - outputSinceMs < NEW_OUTPUT_MS) return false
        val before = usualTraits.put(output, traits) ?: return false
        val wasGuess = before.volumePlace == VolumePlace.BEFORE_EFFECT && !before.heard
        return before.volumePlace != traits.volumePlace && !wasGuess
    }

    /** At this moment, [output] is judged rightly. */
    private fun forgetListener(output: String) {
        listenedSteps = 0
        keep { it.copy(chosenByEar = it.chosenByEar - output) }
    }

    /**
     * What somebody hears is what they have settled for, or have just set by ear, with everything turned down for nothing.
     * So the volume goes from [step] down to the one that sounds the same without that. Otherwise all of it would come back
     * later. Where the volume cannot be changed it does, but so slowly that there is time to turn the TV down. A soundbar
     * may not follow, and Android would not say so.
     */
    private fun keepAsHeard(step: Int) {
        val lower = stepDownTo(volumeInRoomDb(step) + needlessDb, step, ::volumeInRoomDb)
        val isLower = !isSoundbar && !keeper.isLowered && turnDown(output.orEmpty(), step, lower)
        needlessFadeDb = if (isLower) QUICK_FADE_DB else SLOW_FADE_DB
    }

    private fun fadeNeedless(tv: TvState, nowMs: Long) {
        val waits = when (needlessFadeDb) {
            // Whatever is at the other end of a cable first has to show that it follows.
            QUICK_FADE_DB -> !tv.wireless && turnedDown.let { it != null && nowMs - it.atMs < ANSWER_MS }
            // Without any sound, the time to turn the TV down would pass unnoticed. But this may be all that keeps a meter
            // behind the effect from hearing something.
            SLOW_FADE_DB -> !isHeard(tv, traitsOf(tv.output).let { if (it.heard && !it.meterAfterEffect) 0.0 else -needlessDb })
            else -> false
        }
        if (!waits) needlessDb = minOf(0.0, needlessDb + needlessFadeDb)
        // Whole decibels are enough for the next time that this output is in use.
        val left = floor(needlessDb).takeIf { it < 0 && needlessFadeDb == SLOW_FADE_DB }
        if (left != memory.comesBack[tv.output]) keep { it.copy(comesBack = if (left == null) it.comesBack - tv.output else it.comesBack + (tv.output to left)) }
    }

    /**
     * Sets the volume. The next look does not take that for somebody's choice. Returns false when it stays as it is, because
     * sound has just moved to another output or somebody has just pressed a key.
     */
    private fun setVolume(step: Int): Boolean {
        val last = seenStep
        val isSet = volume.set(step)
        noticeStep(volume.step)
        // What else Android may show now is not certain.
        if (volume.isCertain) {
            seenStep = volume.step
            volumeMoved(last, volume.step)
        }
        return isSet
    }

    /** Turns the TV down from [step] to [lower]. False when it has not, as far as that shows at once. */
    private fun turnDown(output: String, step: Int, lower: Int): Boolean {
        if (output in stubborn || !setVolume(lower)) return false
        turnedDown = TurnedDown(step, lower, tickMs)
        return !(volume.isCertain && volume.step == step)
    }

    /** Whether a step that shows now follows the last one closely, and which was the lowest up to that [last] one then. */
    private fun followsStep() = tickMs - steppedMs <= LATE_ANSWER_MS
    private fun lowestUpTo(last: Int) = if (followsStep()) lowestLately else last

    /**
     * Android shows [step] now, and [unseenMs] ago it was another one. Somebody may have named a lower number to an assistant, or
     * set it on a phone. For many soundbars, that is one key press as well, and others never hear of it.
     *
     * The keys leave the steps in between. One that is held down begins with a single step, and then goes on once every [KEY_MS].
     * Android counts faster than a soundbar follows then, so in the end it goes back a little.
     */
    private fun noticeJump(step: Int, unseenMs: Long) {
        val last = shownStep ?: return
        val mostByKeys = if (followsStep()) 1 + unseenMs / KEY_MS else 1
        if (step !in 1 until lowestUpTo(last) || last - step <= mostByKeys) return
        if (volumeInRoomDb(last) - volumeInRoomDb(step) > MOST_BY_KEYS_DB) isSetAtOnce = true
    }

    /** Android shows [step] now, whatever that means. */
    private fun noticeStep(step: Int) {
        val last = shownStep
        if (step == last) return
        lowestLately = minOf(lowestUpTo(last ?: step), step)
        shownStep = step
        steppedMs = tickMs
        // Only sound that is turned down shows where that happens.
        if (output !in saidAhead) finder.askAgain(tickMs)
        if (last == null || last > step) {
            // The meter goes on hearing what was louder, and sound that moves to another output takes its time.
            tooLoudSteps = 0
            tooLoudFromMs = maxOf(tooLoudFromMs, tickMs + if (last == null) MOVED_MS else GONE_MS)
        }
    }

    /**
     * Takes in that the volume has moved from the step [last] to [step], whoever did that. Returns by how many dB the TV is
     * now louder than it was lately.
     */
    private fun volumeMoved(last: Int?, step: Int): Double {
        if (last == null || step == last) return 0.0
        if (tickMs - turnedDownAtMs > SOON_BACK_MS) turnedDownFromDb = Double.NEGATIVE_INFINITY
        if (last > step) {
            turnedDownFromDb = maxOf(turnedDownFromDb, volumeInRoomDb(last))
            turnedDownAtMs = tickMs
            return 0.0
        }
        val louderDb = volumeInRoomDb(step) - maxOf(volumeInRoomDb(last), turnedDownFromDb)
        if (louderDb >= 0) turnedDownFromDb = Double.NEGATIVE_INFINITY
        return maxOf(0.0, louderDb)
    }

    /**
     * Some soundbars and receivers put their own number back a moment after the guard has set another one, or one a little
     * below when they took that for a key press. Nobody with a remote control gets that far at once, unless it is a single
     * step. With a soundbar that can be either, but both times it is right to go back to where the volume was. A number
     * below the one that was asked for is always taken for a person, who finds even that too loud.
     */
    private fun isPutBack(asked: TurnedDown, step: Int, last: Int?, tv: TvState): Boolean {
        if (last != asked.to || step <= last || step > asked.from) return false
        val isClose = step - asked.to >= asked.from - step
        val elapsed = steppedMs - asked.atMs
        return if (tv.soundbar) elapsed < ANSWER_MS || isClose && elapsed < LATE_ANSWER_MS else isClose && step > last + 1 && elapsed < ANSWER_MS
    }

    /**
     * Whether Android refuses to change the volume. That is just a quick look, and [step] is back at once. Somebody who turns
     * the TV up in that very moment makes it look like that once, but not twice.
     */
    private fun refusesChange(step: Int): Boolean {
        val isRefused = (1..2).all { volume.set(step - 1) && volume.step == step }
        volume.set(step)
        return isRefused
    }

    private fun noticeVolume(step: Int, tv: TvState, nowMs: Long) {
        // Sound may just be moving to another output. Then it takes a moment until it shows whose step this is.
        if (!volume.isCertain) {
            if (seenStep != null) passingSteps += step
            return
        }
        val steps = passingSteps + step
        passingSteps.clear()
        // Keys from just before this app say nothing about it.
        val isAboutApp = certainMs >= appSinceMs
        certainMs = nowMs
        val isWithoutKeys = isSetAtOnce
        isSetAtOnce = false
        var last = seenStep
        seenStep = step
        val back = returned
        if (back != null && step != back.to) {
            // The TV may have put its number back just before somebody has pressed a key.
            val first = steps.first()
            val isTvs = last == back.to && (first == back.from || isPutBack(back, first, last, tv))
            settle(back, if (isTvs) first else back.to)
            turnedDown = null
            if (isTvs) {
                // Or somebody was quick, and sees the old number again. It sounds the same as before either way.
                if (back.from - back.to > 1) keepsVolume += tv.output else leftAloneSinceMs = pausedSinceMs
                last = first
            }
        }
        if (step != 0 && (last == null || last == 0)) controller.hold(heldAt(step))
        val asked = turnedDown
        // A TV does that all at once, and keys leave the steps in between.
        if (asked != null && isPutBack(asked, if (tv.soundbar) step else steps.first(), last, tv)) {
            // That was nobody's choice, and it would be the same next time.
            stubborn += tv.output
            turnedDown = null
            volumeMoved(last, step)
            if (needlessDb < 0) needlessFadeDb = SLOW_FADE_DB
            // To such a soundbar it was one key press, whatever the number. One in the other direction takes that back, unless
            // somebody has done that already.
            if (tv.soundbar && steps.none { it >= asked.from }) setVolume(asked.from)
            keeper.forget()
            rememberLowered()
            holdSoftly(heldAt(volume.step))
            return
        }
        if (last != null && last > step) noticeReaction(nowMs)
        // The key "mute" does not say how loud somebody wants it.
        val isChosen = last != null && last != step && last != 0 && step != 0
        // Going up and straight back down is a choice as well.
        if (last != null && last != 0 && steps.any { it != last && it != 0 }) chosenSinceStart += tv.device
        val before = keeper.lowered
        // Turning the TV up has to make it louder by as much. But with the old number, it has to sound as it did.
        if (before != null && step != 0 && step != before.to) holdSoftly(heldAt(if (isChosen && step != before.from) before.to else step))
        val louderDb = volumeMoved(last, step)
        if (isChosen) {
            // Around standby, and while the guard has turned the soundbar down, it can be the number of the soundbar itself that shows.
            if (isWithoutKeys && onlySoundbarKnows(tv) && tv.awake && hasSpoken(tv, nowMs) && !keeper.isLowered) keep { it.withoutNumbers(tv.device) }
            heldBefore = null
            val mostHeldDb = if (staysUp()) 0.0 else GuardController.MOST_HELD_DB
            // Keys pressed for sound that goes past the guard say nothing about its gain, and neither do those without protection.
            val isAboutGain = isAboutApp && tv.playing && wasHeldDown && nowMs - listenedAtMs <= BY_EAR_MS && comesThrough(tv)
            val earnedBefore = controller.earnedDb
            val missingBefore = controller.missingDb
            // Without anything to hear, it is only about the number, and that has been another one while the TV is turned down.
            val from = if (isAboutGain) last else before?.from ?: last
            controller.volumeChosen(volumeInRoomDb(step) - volumeInRoomDb(from), louderDb, isAboutGain, mostHeldDb)
            // At a number that they know, all is as it was there. That can be just what the note says.
            val isKnown = controller.earnedDb != earnedBefore || controller.missingDb != missingBefore
            if (isAboutGain || isKnown && !controller.goesBy(app?.let { madeUp(it, step) })) isMadeUpAnew = true
        }
        // What it is about may have been a short sound just before.
        if (isChosen && nowMs - heardAtMs <= BY_EAR_MS) {
            // That is a choice by ear.
            listenedSteps = maxOf(listenedSteps, LISTENED_STEPS)
            if (needlessDb < 0 && needlessFadeDb != QUICK_FADE_DB) keepAsHeard(step)
        }
        // Otherwise the TV is muted. Which step it has shows when the sound comes back.
        if (step != 0) noticeWhoSetsVolume(step, last, tv)
        val chosen = before?.let { steps.find(keeper::changedByPerson) }
        if (before != null && chosen != null) {
            if (saysNothing(before, chosen, tv)) keep { it.withoutNumbers(tv.device) }
            rememberLowered()
            // What was turned down for nobody says nothing about the next film, whoever has turned it up again.
            if (!tv.playing && before.forNobody) return
            settled = true
            settledFrom = before.to
            // Somewhere else, for example on the home screen, the TV was about to go back up anyway.
            if (step > before.to && (tv.app == loweredFor || tv.isInput)) turnedUpMs[tv.app] = nowMs
        } else if (isChosen && settled && tv.isInput && settledFrom.let { it != null && step >= it }) {
            // Many turn the advertisements of a channel further down and then go back up. Otherwise each visit would end a little lower.
            turnedUpMs[tv.app] = nowMs
        }
    }

    /** Where Android has turned the sound down itself so far, the number says how far, whatever a soundbar makes of a new one. */
    private fun onlySoundbarKnows(tv: TvState) = tv.soundbar && !traitsOf(tv.output).let { it.heard && it.volumePlace == VolumePlace.BEFORE_EFFECT }

    /**
     * For many soundbars, whatever the guard sets is one key press. Most of them soon show their own number again. But when the
     * first press of a person goes on from the number that the guard has set, to [step], nobody knows any more how loud any number is.
     */
    private fun saysNothing(lowered: LoweredVolume, step: Int, tv: TvState) =
        onlySoundbarKnows(tv) && lowered.from - lowered.to > 1 && step - lowered.to <= lowered.from - step

    /** Finds out whether Android has any say in the volume, which had the step [last] a moment ago. */
    private fun noticeWhoSetsVolume(step: Int, last: Int?, tv: TvState) {
        val output = tv.output
        if (last != null && last != step && last != 0) {
            movingVolumes += output
            volumeTaken[output] = false
            // So far, the tone could not tell much here.
            if (!isMeasured(output)) checkedOutputs -= output
            if (traitsOf(output).volumePlace == VolumePlace.ELSEWHERE) {
                // The volume moves after all. Believing otherwise would leave the limits too high.
                checkedOutputs -= output
                shownBefore = null
                outputCheckTries = 0
                keep { it.copy(outputs = it.outputs - output) }
            }
        }
        // The full check has to wait for a quiet moment.
        if (step > 1 && canRefuse(tv) && output !in memory.outputs && output !in volumeTaken) volumeTaken[output] = refusesChange(step)
    }

    /**
     * Whether it makes sense to look if Android refuses to change the volume. Soundbars would take that for a key press, and
     * headphones always follow.
     */
    private fun canRefuse(tv: TvState) = !mayTakeVolume(tv) && tv.output !in leftAlone

    /** Headphones and soundbars may set their volume themselves. It takes them a moment to say so. */
    private fun mayTakeVolume(tv: TvState) = tv.wireless || tv.soundbar
    private fun hasSpoken(tv: TvState, nowMs: Long) = !mayTakeVolume(tv) || nowMs - outputSinceMs >= NEW_OUTPUT_MS

    /**
     * No film is louder than full scale. So what reaches the effect louder than that can be at this [step] was not turned down
     * before. That is how the guard finds out about new headphones within seconds, also from a voice that reads out the screen.
     *
     * But some apps boost their sound, and Android does that after it has turned them down. So this only counts where the
     * sound goes over the air, because hardly any headphones leave the volume to Android.
     */
    private fun noticeFullVolume(step: Int, tv: TvState, nowMs: Long) {
        val now = level ?: return
        val traits = traitsOf(tv.output)
        if (tv.others) {
            if (nowMs >= othersUntilMs || nowMs - heardAtMs > PathWatch.MISSING_MS) othersSinceMs = nowMs
            othersUntilMs = nowMs + GONE_MS
        }
        val hasOthers = nowMs < othersUntilMs
        if (!tv.wireless || traits.volumePlace != VolumePlace.BEFORE_EFFECT || !tv.playing && !hasOthers || step == 0 || nowMs < tooLoudFromMs) return
        val loudestDb = volumeAheadDb(step, traits)
        // Near full volume there is little to put right, and nothing that could tell when this is wrong.
        if (loudestDb > -OutputCheck.CLEAR_DB || now <= loudestDb + SAME_DB || hearsOnlyClicks()) return
        // Android lets some sounds be louder than any film.
        if (hasOthers && now <= volume.othersDb() + SAME_DB || ++tooLoudSteps < TOO_LOUD_STEPS) return
        tooLoudSteps = 0
        when {
            // It was different when Android was asked.
            tv.output in saidAhead -> finder.askAgain(nowMs)
            // Or when it was measured. Only another check can tell.
            traits.heard -> {
                doubtful += tv.output
                checkedOutputs -= tv.output
            }
            else -> judgeBy(traits.copy(volumePlace = VolumePlace.AFTER_EFFECT), tv.output, step)
        }
    }

    /**
     * Android has [said] how far it turns the sound down ahead of the effect. That is more certain than anything the meter
     * hears, and it comes with the first film on a new output. Sound can be there already while the old one still counts as
     * the one in use. So this waits until that must be over.
     */
    private fun noticeVolumeAhead(nowMs: Long) {
        val said = said?.takeIf { nowMs - it.cameMs >= NAMED_MS && !volume.hasMoved } ?: return
        this.said = null
        val aheadDb = said.aheadDb
        val askedMs = said.askedMs
        val output = output ?: return
        val step = volume.step
        // Right after a change the answer can belong to either step, and a TV that is muted says nothing about its step.
        if (step == 0 || step != seenStep || askedMs - steppedMs < CHANGED_MS) return finder.askAgain(askedMs)
        val volumeDb = volume.dbOf(step)
        val isAhead = when {
            volumeDb > -OutputCheck.CLEAR_DB -> return
            abs(aheadDb - volumeDb) <= SAME_DB -> true
            abs(aheadDb) <= SAME_DB || abs(aheadDb - volume.dbAnyway(step)) <= SAME_DB -> false
            else -> return
        }
        saidAhead[output] = isAhead
        if (isAhead && traitsOf(output).volumePlace == VolumePlace.BEFORE_EFFECT) forgetListener(output)
        // Headphones that have just connected may tell Android a little later that they set the volume themselves.
        saidEarly = askedMs - outputSinceMs < NEW_OUTPUT_MS
        if (saidEarly) finder.askAgain(askedMs)
        val traits = traitsOf(output)
        val corrected = traits.where(isAhead)
        if (corrected == traits) return
        checkedOutputs -= output
        judgeBy(corrected, output, step)
    }

    private fun OutputTraits.where(isAhead: Boolean?) = when {
        isAhead == null || isAhead == (volumePlace == VolumePlace.BEFORE_EFFECT) -> this
        else -> copy(volumePlace = if (isAhead) VolumePlace.BEFORE_EFFECT else VolumePlace.AFTER_EFFECT)
    }

    /** Lowers the volume of the TV itself while an app cannot be protected, and brings it back afterwards. */
    private fun keepVolume(coverage: Coverage, protection: ActiveProtection, traits: OutputTraits, tv: TvState, nowMs: Long) {
        // Whether somebody has just changed the volume, or sound is just moving to another output, will show in a moment.
        if (traits.volumePlace == VolumePlace.ELSEWHERE || !volume.isCertain || returned != null) return
        // After a restart nobody knows for which app the TV was turned down. Most likely it is the one that plays.
        if (keeper.isLowered && loweredFor == null && tv.playing) loweredFor = tv.app
        val unprotected = tv.playing && (coverage == Coverage.BYPASSED || coverage == Coverage.NOT_WORKING)
        val leaveAlone = settled || turnedUpMs[tv.app]?.let { nowMs - it < TODAY_MS } == true
        val allowed = protection.enabled && protection.lowerUnprotectedDb > 0 && !leaveAlone
        val protected = tv.playing && (coverage == Coverage.PROTECTED || coverage == Coverage.LIMITER_ONLY)
        // When the guard has just started, it takes Android a moment to say that the TV shows an input.
        val isCertain = loweredFor != null || nowMs - outputSinceMs >= LISTED_MS
        // A pause is no reason to go back up, because the same programme will go on. Neither is an input, because most go past the guard.
        val isOver = isCertain && !tv.isInput && (tv.app != loweredFor || !tv.playing && keeper.lowered?.forNobody == true)
        // The effect has made room for that already. A meter behind it may hear nothing now.
        val isOnItsWay = cushionedAtMs != null
        if (allowed && unprotected) {
            // An input may just lie behind an app that goes past the guard as well, and that one may go on.
            if (!tv.isInput || !keeper.isLowered) loweredFor = tv.app
            val now = volume.step
            val before = keeper.lowered
            // To some soundbars, each new number is one key press, whatever it says. So a film after an input goes no further down,
            // and those that are at step 1 for a film do not come back up for an input.
            if (tv.isInput && !(tv.soundbar && now == 1)) lowestStep = 2 else if (before == null) lowestStep = 1
            // Nothing of this sound is held either.
            val lower = keeper.lower(now, protection.lowerUnprotectedDb - controller.heldDb, ::volumeInRoomDb, lowestStep)
            if (lower != null) {
                // The note comes first, in case this guard dies in the middle of it.
                rememberLowered()
                if (turnDown(tv.output, now, lower)) {
                    heldBefore = heldBefore ?: HeldVolume(now, controller.heldDb)
                    holdSoftly(heldAt(lower))
                } else if (volume.isCertain) {
                    // The soundbar may have heard a key press all the same, so once is enough.
                    if (tv.soundbar) stubborn += tv.output
                    keeper.forget()
                    settled = true
                    settledFrom = null
                } else {
                    // Nothing has happened yet. The next steps will tell what there is to do.
                    keeper = VolumeKeeper(before)
                }
            }
            rememberLowered()
        } else if (keeper.isLowered && (!allowed || protected || isOver || isOnItsWay)) {
            raiseVolume(volume.step, nowMs)
            rememberLowered()
        }
    }

    /**
     * The volume goes back the way it came: at once. To some soundbars, each change is one key press, so with many small ones
     * they would end up louder than before. The effect hides the jump.
     */
    private fun raiseVolume(step: Int, nowMs: Long) {
        val goal = keeper.lowered?.from ?: return
        if (step == 0) return
        // What has no end would never come back.
        val rise = minOf(volumeInRoomDb(goal) - volumeInRoomDb(step), -GuardController.LOWEST_VOLUME_DB)
        val since = cushionedAtMs
        if (since == null && effectWorks && rise > 0) {
            cushion -= rise
            cushionedAtMs = nowMs
        } else if (since == null || nowMs - since >= ARRIVE_MS) {
            giveBack()
            cushionedAtMs = null
        }
    }

    /** The volume goes back to where the person had it. When it cannot do that right now, the note of that stays. */
    private fun giveBack() {
        if (!setVolume(keeper.goBackTo(volume.step) ?: return)) return
        keeper.forget()
        holdSoftly(heldAt(volume.step))
    }

    /** What has to be held with the volume at [step]. Where the guard, or somebody while it was gone, has turned the TV down, that is less than before. */
    private fun heldAt(step: Int): Double {
        val before = heldBefore ?: return controller.heldDb
        // A soundbar may not have followed the guard.
        val now = keeper.lowered?.takeIf { isSoundbar && it.to == step }?.from ?: step
        return before.at(now, ::volumeInRoomDb)
    }

    /** From now on, [db] is held. If that makes something louder, it comes back softly. */
    private fun holdSoftly(db: Double) {
        val before = controller.heldDb
        controller.hold(db)
        val lessDb = controller.heldDb - before
        cushion = minOf(0.0, cushion - lessDb)
        // By as much, the volume alone says less about how loud the TV was.
        turnedDownFromDb -= lessDb
    }

    /**
     * Whoever has made up with the volume for what was turned down gets it back at once, see [GuardController.volumeChosen]. But
     * then the volume is higher than it has to be, and the TV would be that much louder whenever the guard is gone. So in the
     * next pause it goes down to where all sounds the same without the trim that makes up for it.
     */
    private fun returnHeld(tv: TvState, nowMs: Long) {
        val back = returned
        if (back != null) {
            // If the TV puts its number back, that is still held which it takes. Without any sound there is time to wait for that.
            val waitMs = if (tv.playing) ANSWER_MS else LATE_ANSWER_MS
            if (nowMs - back.atMs >= waitMs && volume.isCertain) settle(back, back.to)
            return
        }
        val isPause = pausedSinceMs.let { it != null && nowMs - it >= PAUSE_MS }
        // Whoever has opened a channel or an input since then is done with the number, and the pause before it counts is short.
        val isSeen = isSeen(nowMs) && !inputSinceMs.let { it != null && steppedMs <= it }
        // Whoever has turned the TV down for a phone call or an advertisement goes back to the number that they know.
        if (isPause && !isSeen && pausedSinceMs != leftAloneSinceMs && !controller.isDownForNow && hasSpoken(tv, nowMs)) returned = lowerByHeld()
    }

    /** Whoever has just pressed a key still sees the number. They would wonder where it goes, and may not be done with it. */
    private fun isSeen(nowMs: Long) = nowMs - steppedMs < SEEN_MS

    /** Whether the volume cannot go back down by itself. To some soundbars, each change would be one key press, whatever the number. */
    private fun staysUp() = isSoundbar || output in keepsVolume

    /** Turns the TV down as far as nothing gets quieter by that. Null when it is as low as that already, or when it does not follow. */
    private fun lowerByHeld(): TurnedDown? {
        if (controller.heldDb >= 0 || staysUp()) return null
        val step = volume.step
        val wantedDb = (volumeInRoomDb(step) + controller.heldDb).takeIf { it.isFinite() } ?: return null
        // What is held is a sum of several steps, which can be off by a hair.
        val lower = (step downTo 1).takeWhile { volumeInRoomDb(it) > wantedDb - Leveller.TINY }.lastOrNull() ?: return null
        if (lower == step) return null
        if (turnDown(output.orEmpty(), step, lower)) return turnedDown
        if (volume.isCertain) keepsVolume += output.orEmpty()
        return null
    }

    /** The volume has gone down with [back] and stays at [step]. By as much, less has to be held. */
    private fun settle(back: TurnedDown, step: Int) {
        returned = null
        heldBefore = null
        holdSoftly(controller.heldDb + volumeInRoomDb(back.from) - volumeInRoomDb(step))
        // For what it makes up for besides, nothing has changed.
        isMadeUpAnew = true
    }

    private fun fadeCushion() {
        if (!keeper.isLowered) cushionedAtMs = null
        if (cushionedAtMs == null) cushion = minOf(0.0, cushion + CUSHION_FADE_DB)
    }

    // ---- Checks

    /** Runs the sound check that the person asked for. Returns the trim that it needs right now. */
    private fun runSoundCheck(tv: TvState, nowMs: Long): Double {
        val asked = soundCheck
        checkStep = asked?.step(tv.playing && tv.app == asked.app, nowMs)
        if (checkStep == CheckStep.SILENT) checksInput = tv.isInput
        if (checkStep == null) soundCheck = null
        checkTrim = when {
            checkStep == CheckStep.SILENT -> GuardController.MUTE_DB
            checkTrim < 0 -> minOf(0.0, maxOf(checkTrim, RETURN_FROM_DB) + RETURN_DB)
            else -> 0.0
        }
        return checkTrim
    }

    /** Runs the output check in a moment when nothing plays. Returns the trim that it needs right now. */
    private fun runOutputCheck(step: Int, tv: TvState, nowMs: Long): Double {
        val running = outputCheck
        if (running == null) {
            // Clicks can spoil every try. After the next film there is another chance.
            if (tv.playing) outputCheckTries = 0
            val idle = idleSinceMs?.let { nowMs - it >= IDLE_MS } == true
            // Below step 1 there is only silence, and for the lowest steps of some outputs Android knows no level. A tone tells nothing there.
            val hasRoom = volume.dbOf(step).isFinite() && if (canRefuse(tv)) step > 1 && !keeper.isLowered else step > 0
            // During the check nothing is held, and the next sound may come before it is over. What is known already can wait.
            val canWait = controller.isDownForNow && controller.heldDb < 0 && isMeasured(tv.output)
            val ready = effectWorks && meterWorks && !buildNeeded && soundCheck == null && returned == null && !isSeen(nowMs) && !canWait && hasRoom && hasSpoken(tv, nowMs) && volume.isCertain
            if (idle && ready && tv.output !in checkedOutputs && outputCheckTries < OUTPUT_CHECK_TRIES) startOutputCheck(step, tv, nowMs)
            return 0.0
        }
        val elapsed = nowMs - running.startMs
        val part = running.check.step(elapsed)
        val wantsLower = part == OutputCheck.Step.VOLUME_LOWERED && !running.isLowered
        // Someone who starts a film, presses a key or has the screen read out comes first. The check can wait, and does not lose a try.
        val interrupted = tv.playing || tv.isInput || tv.others && !running.hadOthers || !tv.awake || step != running.expected
        if (interrupted) outputCheckTries--
        // It may just as well be the answer to the quick look at the start or to the lower volume at the end.
        if (step != running.expected && (elapsed < ANSWER_MS || running.isLowered) && canRefuse(tv)) leftAlone += tv.output
        val isOver = part == null || wantsLower && tellsNothingNew(running, tv.output)
        val disturbed = interrupted || generation != running.generation || isOver && !effect.answers()
        if (disturbed || isOver) {
            endOutputCheck()
            if (!tv.playing) idleSinceMs = nowMs
            if (!disturbed) finding(running, tv.output, nowMs)?.let { judgeBy(it, tv.output, running.step) }
            return 0.0
        }
        if (wantsLower) lowerFor(running)
        level?.let { running.check.add(elapsed, it, meter.peakDb) }
        return part.trimDb
    }

    /** What the [check] has shown so far about [output], or null when that does not fit together. */
    private fun shownBy(check: RunningOutputCheck, output: String): OutputTraits? =
        check.check.result()?.let { traitsOf(output).with(it, check.isVolumeTaken && output !in movingVolumes).where(saidAhead[output].takeUnless { saidEarly }) }

    /** Then there is no need to change the volume as well. */
    private fun tellsNothingNew(check: RunningOutputCheck, output: String) = shownBy(check, output).let { it != null && it.heard && (it == shownBefore || output in saidAhead) }

    /** For the last part of the [check]. The note is for the next guard, in case this one dies in the middle of it. */
    private fun lowerFor(check: RunningOutputCheck) {
        val lower = check.lowerStep ?: return
        rememberLowered(LoweredVolume(check.step, lower, forNobody = true))
        if (setVolume(lower)) check.expected = lower else rememberLowered()
    }

    /** What a complete check has brought to light, or null when it takes another one to be sure. */
    private fun finding(done: RunningOutputCheck, output: String, nowMs: Long): OutputTraits? {
        val found = shownBy(done, output)
        if (found == null) {
            if (done.check.isFaint) faintChecks++
            // Effect and meter may sit on the wrong output, and this is the best moment to build them again: nothing plays.
            buildAgain(nowMs)
            return null
        }
        hidesTone = found.meterAfterEffect
        val isSure = found == shownBefore
        shownBefore = found
        if (isSure) {
            checkedOutputs += output
            // Near full volume, it does not show who sets it.
            if (done.check.result()?.volumePlace != null) doubtful -= output
        }
        return found.takeIf { isSure }
    }

    private fun OutputTraits.with(shown: OutputCheck.Shown, isTaken: Boolean): OutputTraits {
        val place = when {
            shown.volumePlace == VolumePlace.BEFORE_EFFECT -> VolumePlace.BEFORE_EFFECT
            isTaken -> VolumePlace.ELSEWHERE
            // Android has a say in it now.
            shown.volumePlace == null && volumePlace == VolumePlace.ELSEWHERE -> VolumePlace.BEFORE_EFFECT
            else -> shown.volumePlace ?: volumePlace
        }
        return OutputTraits(place, shown.meterAfterEffect, heard = isTaken || shown.volumePlace != null || heard && place == volumePlace)
    }

    private fun startOutputCheck(step: Int, tv: TvState, nowMs: Long) {
        outputCheckTries++
        val volumeDb = volume.dbOf(step)
        val isTaken = canRefuse(tv) && refusesChange(step)
        // Android's own number does not say how loud the tone is in the room there, so it starts out as quiet as it can.
        val isElsewhere = isTaken || tv.soundbar || tv.output in leftAlone
        val toneDb = OutputCheck.toneFor(if (isElsewhere) 0.0 else volumeDb, louder = !isTaken && faintChecks >= SURELY_FAINT)
        val lower = lowerStep(step).takeIf { canRefuse(tv) && !isTaken }
        val check = OutputCheck(toneDb, volumeDb, volume.dbAnyway(step), isLetThrough = hidesTone, dropDb = lower?.let { volumeDb - volume.dbOf(it) })
        outputCheck = RunningOutputCheck(check, nowMs, generation, step, lower, isTaken, toneDb.takeIf { hidesTone }, tv.others)
        tone.start(toneDb)
    }

    /** The next step below [step] that makes a clear difference. Null when that is too low to tell, or Android helps only there. */
    private fun lowerStep(step: Int): Int? =
        (step - 1 downTo 1).firstOrNull { volume.dbOf(step) - volume.dbOf(it) >= OutputCheck.CLEAR_DB }
            ?.takeIf { volume.dbOf(it).isFinite() && volume.dbAnyway(it) == volume.dbAnyway(step) }

    /** The volume goes back to what it was, unless somebody has changed it in the meantime. Until that is certain, it waits. */
    private fun endOutputCheck() {
        val running = outputCheck ?: return
        outputCheck = null
        stopTone()
        if (!running.isLowered) return
        keeper = VolumeKeeper(memory.loweredVolumes[device])
        giveBack()
        rememberLowered()
    }

    private fun stopTone() {
        tone.stop()
        toneOverMs = tickMs
    }

    // ---- Memory

    private fun saveGains(nowMs: Long) {
        val isTime = nowMs - gainsSavedMs >= SAVE_GAINS_MS
        // The next guard may start in the middle of a quiet film, and it must not be too loud then. Everything else can wait.
        if (isTime || controller.quietVoices.db < memory.quietVoices.db) keep { it.copy(quietVoices = controller.quietVoices) }
        if (!isTime) return
        gainsSavedMs = nowMs
        if (gains.any { (app, gain) -> abs(gain - (memory.gains[app] ?: 0.0)) >= 0.5 }) rememberGains()
    }

    private fun rememberGains() = keep { it.copy(gains = gains.toMap(), setByEar = setByEar.toSet()) }

    /** Gain and volume belong together from the moment that somebody has set one to make up for the other. */
    private fun rememberHeld() {
        // Until it is certain that the volume has gone down, the note from before is right either way. On a TV that is muted, it stays right.
        if (returned != null || !volume.isCertain || volume.step == 0) return
        rememberMadeUp()
        // The guard may only hear later that somebody else has turned the TV down, see [takeOver].
        val before = heldBefore.takeIf { keeper.isLowered || tickMs - outputSinceMs < LATE_NOTE_MS }
        val held = (before ?: HeldVolume(volume.step, controller.heldDb)).takeIf { it.db < 0 }
        if (held == memory.held[device]) return
        keep { it.copy(held = if (held == null) it.held - device else it.held + (device to held), gains = gains.toMap(), setByEar = setByEar.toSet()) }
    }

    /**
     * Where that much cannot be held, the app keeps its gain instead. So the guard has to know the next time that this was no
     * accident. Only somebody who hears the app can change that. Until then, the note stays as it is and says what each number
     * makes up for, whatever happens to the volume, to the guard or to the gain in the meantime.
     */
    private fun rememberMadeUp() {
        val app = app ?: return
        if (!isMadeUpAnew) return controller.volumeMakesUpFor(madeUp(app))
        isMadeUpAnew = false
        val key = GuardMemory.checkKey(app, device)
        val madeUp = if (controller.missingDb > 0 || controller.isOnlyHere) HeldVolume(chosenStep, -controller.missingDb, controller.earnedDb) else null
        if (madeUp == memory.madeUp[key]) return
        keep { it.copy(madeUp = if (madeUp == null) it.madeUp - key else it.madeUp + (key to madeUp), gains = gains.toMap(), setByEar = setByEar.toSet()) }
    }

    /** How somebody has set [app] by ear here, if they have, and what that means at [step]. Until it is certain, it counts as the same as then. */
    private fun madeUp(app: String, step: Int = chosenStep): MadeUp? {
        val note = memory.madeUp[GuardMemory.checkKey(app, device)] ?: return null
        val now = if (volume.isCertain && volume.step != 0) step else note.step
        // Elsewhere, the number may be lower only because as much less is held.
        if (!staysUp()) return MadeUp(note.gain, -note.at(now, ::volumeInRoomDb), isOnlyHere = false)
        // Android may not know how loud a step is.
        val lowerDb = (volumeInRoomDb(note.step) - volumeInRoomDb(now)).takeIf { it > 0 } ?: 0.0
        return MadeUp(note.gain, -note.db, isOnlyHere = true, lowerDb)
    }

    /** The step that the person has chosen, also while the guard has turned the TV down. */
    private val chosenStep get() = keeper.lowered?.from ?: volume.step

    private fun rememberLowered(lowered: LoweredVolume? = keeper.lowered) =
        keep { it.copy(loweredVolumes = if (lowered == null) it.loweredVolumes - device else it.loweredVolumes + (device to lowered)) }

    private fun keep(change: (GuardMemory) -> GuardMemory) {
        val changed = change(memory)
        if (changed == memory) return
        memory = changed
        remember(changed)
    }

    private companion object {
        /** Android reports several changes in a row when an output comes or goes. */
        const val SETTLE_MS = 700L
        const val ASK_MS = 1_000L
        val RETRY_MS = longArrayOf(1_000, 2_000, 5_000, 10_000, 30_000)
        val METER_RETRY_MS = longArrayOf(250, 5_000, 30_000, 60_000)
        const val FAINT_DB = -40.0

        /** The peak of speech, music and films lies less far above the average. */
        const val CLICK_DB = 20.0
        const val METER_LASTED_MS = 60_000L
        const val SUSPICIOUS_MS = 1_500L
        const val LOOK_AGAIN_MS = 60_000L
        const val TRUSTED_STEPS = (120_000 / GuardController.TICK_MS).toInt()

        /** An input that was heard for this long comes through the guard. */
        const val KNOWN_STEPS = (PathWatch.INPUT_PROOF_MS / GuardController.TICK_MS).toInt()
        const val LONGEST_VOICE_MS = 300_000L
        const val TODAY_MS = 12 * 3_600_000L

        /** After that, something else plays. */
        const val LONG_SLEEP_MS = 3_600_000L
        const val IDLE_MS = 5_000L
        const val OUTPUT_CHECK_TRIES = 5

        /** After a check that fails, effect and meter are built again. If the next one hears no more than that, it was not their fault. */
        const val SURELY_FAINT = 2
        const val NOTICEABLE_DB = 1.0

        /** After this long, a new volume has reached the sound for certain. */
        const val CHANGED_MS = 500L

        /** After this long, Android has told which output is in use now, on most TVs long before that. */
        const val NAMED_MS = 250L

        /** After this long, the meter does not hear any more what was louder before. */
        const val GONE_MS = 1_000L

        /** After this long, sound that has moved to another output has arrived there. */
        const val MOVED_MS = 3_000L

        const val TOO_LOUD_STEPS = (2_000 / GuardController.TICK_MS).toInt()

        /** By then, somebody has settled in, and what they hear has to stay as it is. Android has been asked again before that. */
        const val LISTENED_STEPS = (15_000 / GuardController.TICK_MS).toInt()

        /** Shorter ones are just the sounds of a menu. */
        const val LASTING_STEPS = (1_000 / GuardController.TICK_MS).toInt()

        /** After this long, the meter does not hear the tone any more. */
        const val TONE_GONE_MS = 700L

        /** Whoever presses a volume key means what they have heard within this time. */
        const val BY_EAR_MS = 2_000L

        /** Between two looks, few people turn the TV down further than this with the keys, unless a single step is that large. */
        const val MOST_BY_KEYS_DB = 7.0

        /** Android counts a key that is held down once in this time. */
        const val KEY_MS = 50L
        const val LONG_AGO = -1_000_000L

        /** By then, everything that connects has said what it can do. */
        const val NEW_OUTPUT_MS = 10_000L

        /** Android rounds what it says. */
        const val SAME_DB = 1.5

        /** What Android takes away from surround sound that it mixes down to two speakers. */
        const val HALF_DB = -6.02

        /** Long enough to find the remote control. */
        const val REACTION_MS = 10_000L

        /** A loud scene is over by then. Whoever has not turned the TV back up is used to it. */
        const val SOON_BACK_MS = 180_000L

        /** A new setting has reached the ears after this long. Wireless headphones hear a new volume sooner than new sound. */
        const val ARRIVE_MS = 400L
        const val CUSHION_FADE_DB = 0.3
        const val NEEDLESS_FADE_DB = 0.3

        /** Only until a new volume has reached the headphones. */
        const val QUICK_FADE_DB = 1.0

        /** A soundbar has put its own number back by then if it does that at all, and the slowest ones a little later. */
        const val ANSWER_MS = 1_000L
        const val LATE_ANSWER_MS = 3_000L

        /** After this long without any sound, nobody hears it when the volume and the trim change places. */
        const val PAUSE_MS = 1_000L

        /** Long enough for that. */
        const val INPUT_MS = 2_000L

        /** After this long, Android has said for the first time whether the TV shows a channel or an input of its own. */
        const val LISTED_MS = 1_000L

        /** Android shows the volume for about three seconds after a key press. */
        const val SEEN_MS = 4_000L

        /** The rest of the app waits for up to this long before it tries again to reach the guard. */
        const val LATE_NOTE_MS = 600_000L

        /** One decibel a second. */
        const val SLOW_FADE_DB = 0.05
        const val RETURN_FROM_DB = -30.0
        const val RETURN_DB = 3.0
        const val SAVE_GAINS_MS = 60_000L
    }
}
