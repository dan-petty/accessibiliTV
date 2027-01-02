package com.danielpetty.accessibilitv.core.guard

/**
 * What the rest of the app does when the guard has died. Its effect is gone, so nothing holds sudden sound down until it
 * is back. Turning the volume down by [byDb] is the best that is left, and by what the guard has [held] as well.
 *
 * [lowered] and [owed] say what is turned down or silent already. Returns what the guard has to undo later, see
 * [GuardEngine.takeOver].
 */
fun turnDownWithoutGuard(
    volume: MediaVolume,
    byDb: Double,
    lowered: Map<String, LoweredVolume>,
    owed: OwedSound,
    held: Map<String, HeldVolume> = emptyMap(),
    /** Gets the note right before the volume changes, in case this process dies in the middle of it as well. */
    keep: (Map<String, LoweredVolume>) -> Unit = {},
    sleep: (Long) -> Unit = Thread::sleep,
): Map<String, LoweredVolume> {
    // Headphones that have just connected must not get the volume of the TV. Soon it is known where the sound goes.
    repeat(MOST_LOOKS) { if (volume.isMoving) sleep(GuardController.TICK_MS) }
    val output = volume.output
    val now = volume.step
    // The guard may have died in a moment of silence. The sound comes back, but not as loud as it was.
    val step = if (now > 0) now else owed.on(output) ?: return emptyMap()
    val already = lowered.filter { (name, note) -> name == output && note.to == step }
    val goneDb = byDb - (held[output]?.at(step, volume::dbOf) ?: 0.0)
    val lower = if (already.isNotEmpty() || goneDb <= 0) null else VolumeKeeper().lower(step, goneDb, volume::dbOf)
    if (now > 0 && lower == null) return already
    val note = if (lower == null) already else mapOf(output to LoweredVolume(from = step, to = lower, forNobody = true))
    keep(note)
    // If somebody has just pressed a key, or headphones have just connected, none of this is right any more. Storage can take a while.
    if (volume.step != now || volume.output != output) return turnDownWithoutGuard(volume, byDb, lowered, owed, held, keep, sleep)
    volume.set(lower ?: step)
    return if (lower == null || volume.step == lower) note else emptyMap()
}

/**
 * What the next guard has to undo of [lowered]. Somebody may have turned the TV up again or further down since then. That stands,
 * also when they come back to the very step that it was turned down to. A guard that lived for a moment may have turned it further
 * down as well, but that is in its [own] notes.
 */
fun leaveAsChosen(volume: MediaVolume, lowered: Map<String, LoweredVolume>, own: Map<String, LoweredVolume>): Map<String, LoweredVolume> {
    val output = volume.output
    val step = volume.step
    val note = lowered[output] ?: return lowered
    // Whichever was noted last counts. If that is not the guard's own note, the other one goes on from there.
    val last = own[output]?.takeIf { it.to != note.from } ?: note
    // For step 0, see [VolumeKeeper]. And while headphones connect, the step can already be theirs.
    if (step == 0 && last.to > 1 || step == last.to || volume.isMoving || volume.output != output) return lowered
    val chosen = maxOf(1, step)
    return lowered + (output to LoweredVolume(from = chosen, to = chosen, forNobody = true))
}

/** Together, that is one second. */
private const val MOST_LOOKS = 20
