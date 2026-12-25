package com.danielpetty.accessibilitv.core.guard

/**
 * What the rest of the app does when the guard has died. Its effect is gone, so nothing holds sudden sound down until it
 * is back. Turning the volume down by [byDb] is the best that is left.
 *
 * [lowered] and [owed] say what is turned down or silent already. Returns what the guard has to undo later, see
 * [GuardEngine.takeOver], or null when that is nothing new.
 */
fun turnDownWithoutGuard(volume: MediaVolume, byDb: Double, lowered: Map<String, LoweredVolume>, owed: OwedSound): LoweredVolume? {
    val output = volume.output
    val now = volume.step
    // The guard may have died in a moment of silence. The sound comes back, but not as loud as it was.
    val step = if (now > 0) now else owed.on(output) ?: return null
    val alreadyLow = lowered[output]?.to == step
    val lower = if (alreadyLow || byDb <= 0) null else VolumeKeeper().lower(step, byDb, volume::dbOf)
    if (now > 0 && lower == null) return null
    volume.set(lower ?: step)
    return lower?.takeIf { volume.step == it }?.let { LoweredVolume(from = step, to = it, forNobody = true) }
}
