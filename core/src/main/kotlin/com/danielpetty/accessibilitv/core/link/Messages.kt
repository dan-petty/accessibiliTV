package com.danielpetty.accessibilitv.core.link

import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The guard runs in a process of its own, so that nothing that goes wrong in the rest of the app can take it down. These
 * are the messages between the two. Both come from the same version of the app, so no other version has to be understood.
 */
@Serializable
sealed interface ToGuard {
    fun encode(): String = Json.encodeToString(serializer(), this)

    /** Find out with the person's help whether the sound of [app] goes through the guard. */
    @Serializable
    data class CheckSound(val app: String) : ToGuard

    /** Draw this over whatever is on the screen, until the next one or for a few seconds. */
    @Serializable
    data class ShowSubtitles(val frame: CaptionFrame, val style: Subtitles) : ToGuard

    /** Show this in a corner of the screen for a few seconds. */
    @Serializable
    data class ShowNotice(val text: String) : ToGuard

    /** The person says whether [app] shows advertisements that cannot be skipped by seeking. Null means "not sure". */
    @Serializable
    data class HasAdBreaks(val app: String, val answer: Boolean?) : ToGuard

    /** Forget everything that was found out about [app] on this TV, and start over. */
    @Serializable
    data class ForgetApp(val app: String) : ToGuard

    /** The volume was turned down on these outputs while the guard was gone. The guard brings it back, see [FromGuard.TookOver]. */
    @Serializable
    data class TakeOver(val lowered: Map<String, LoweredVolume>) : ToGuard

    companion object {
        fun decode(text: String): ToGuard = Json.decodeFromString(serializer(), text)
    }
}

@Serializable
sealed interface FromGuard {
    fun encode(): String = Json.encodeToString(serializer(), this)

    /** Comes at least once every few seconds. When it stops coming, the guard is gone. */
    @Serializable
    data class Status(val status: GuardStatus) : FromGuard

    /** Something was loud and is over now. */
    @Serializable
    data class Loud(val moment: LoudMoment) : FromGuard

    /** The guard has a note of its own now on what it was told with [ToGuard.TakeOver]. */
    @Serializable
    data object TookOver : FromGuard

    /** The person has switched the guard off, so nobody needs to bring it back. */
    @Serializable
    data object Goodbye : FromGuard

    companion object {
        fun decode(text: String): FromGuard = Json.decodeFromString(serializer(), text)
    }
}
