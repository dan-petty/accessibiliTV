package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext

/** Says plainly what this app cannot do. Each part takes the focus, because a TV only scrolls to things that do. */
@Composable
fun AboutPage(version: String, onNotices: () -> Unit) {
    val leftAt = rememberSaveable { mutableStateOf<Boolean?>(null) }
    Page("What to expect") {
        PARTS.forEach { (title, text) ->
            item { Heading(title) }
            item { Remark(text, Modifier.focusable()) }
        }
        item {
            ActionRow("Licences", "This app is open source, and so is everything in it that others have made.", "Version $version", modifier = Modifier.wayBack(leftAt, true)) {
                leftAt.value = true
                onNotices()
            }
        }
    }
}

/** The licences of everything that others have made. */
@Composable
fun NoticesPage() {
    val context = LocalContext.current
    val parts = remember { plainText(context.assets.open("THIRD_PARTY_NOTICES.md").bufferedReader().use { it.readText() }) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Page("Licences") {
        itemsIndexed(parts) { i, part -> Remark(part, (if (i == 0) Modifier.focusRequester(first) else Modifier).focusable()) }
    }
}

/** Markdown without its marks, in pieces that fit on the screen. */
internal fun plainText(markdown: String): List<String> = markdown.lines()
    .filterNot { line -> listOf("```", "# ", "| What ", "|---").any { line.startsWith(it) } }
    .joinToString("\n") { line ->
        if (!line.startsWith("|")) return@joinToString line.removePrefix("## ")
        val (what, _, who, licence) = line.trim('|', ' ').split(" | ")
        "$what: $who, $licence"
    }
    .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
    .split(Regex("\n\\s*\n"))
    .filter { it.isNotBlank() }
    .flatMap { paragraph -> paragraph.trim('\n').lines().chunked(8) { it.joinToString("\n") } }

private val PARTS = listOf(
    "It holds loud sounds down, but it is no hearing protection" to
        "The first instant of a sudden sound still stands out a little. How loud it is in your room depends on the volume of the TV, and the app cannot measure it. " +
            "When you turn the TV up for a film with quiet voices, its loud sounds come up as well. The app needs a few seconds to notice if you do that during the film, and otherwise some minutes. " +
            "If loud sounds are still too much then, raise \"Extra care\" on the page \"Protection\". " +
            "After such a film, turn the TV back down, even if what comes next sounds right at first.",
    "The volume can go down by itself in a pause" to
        "When a quieter video follows a loud one, it starts out too quiet. If you turn the TV up then, only the quieter one gets louder, and later loud videos stay as loud as they were. " +
            "In the next pause, the app puts the volume back to about the number that it had before, and everything sounds the same. " +
            "That only goes for as much as the app had turned the loud one down. If you turn the TV up further, later loud videos get louder as well, so turn it back down after the quieter one. " +
            "With a soundbar, and on a few TVs, the app cannot put the number back. There, the next loud video is louder once, until you turn it down.",
    "Some sound goes past it" to
        "Android lets apps hand sound straight to the TV or soundbar. Surround sound does that, and some films in Netflix do. The app says so when it notices, and turns the TV itself down for as long. " +
            "To notice it at once, it reads what Android's sound system reports about itself, and for channels and HDMI inputs which of them are open. The permission for that covers reports of all parts of Android, and this app reads only these two.",
    "It cannot hold down the TV's own channels and HDMI inputs" to
        "On most TVs, no app gets hold of their sound. If steps 2 and 7 on the page \"Set-up\" are done, this app usually notices when you watch one. After some seconds it says so and asks the TV to turn down. " +
            "Not every TV does that for channels and HDMI inputs. If it stays loud, turn it down yourself. Without these steps, nothing may warn you. " +
            "Many TVs have an automatic volume of their own in their sound settings, and many soundbars a night mode. They even out what is loud and quiet, but makers do not promise that they catch sudden sounds. " +
            "If the box on an HDMI input runs Android TV or Google TV, install this app there as well.",
    "It does not always run" to
        "Some TVs end the protection in standby, after a restart or after an update. Some apps that clean up do that as well, and so does \"Force stop\" in the settings of the TV. The app keeps looking whether it still runs. " +
            "If step 6 on the page \"Set-up\" is done, it usually brings it back within a minute or two, sometimes only after a quarter of an hour. With Android 10, that may take another restart of the TV. " +
            "Without step 6, it often cannot. Then it turns the TV down a little, and a short message on the screen says that the protection has stopped. " +
            "From Android 13 on, that needs your permission for notifications, so also look in here when the TV is quieter than usual. " +
            "If step 3 is not done, the app cannot even look after \"Force stop\". Then nothing is held down until you open it, and without step 6 you also have to switch the protection on again. " +
            "Setting up another app from a computer can switch the protection off as well. " +
            "And whenever the TV has started, the protection needs a few seconds until it works.",
    "How to switch it off" to
        "Use \"Hold loud sounds down\" on the page \"Protection\". If you do it in the settings of the TV instead, the app may take that for a TV that ends the protection, and switch it on again.",
    "It only works in one profile of the TV" to
        "That is the one in which it was set up. When somebody changes to another one, for example one for a child, nothing is held down there, and nothing warns you.",
    "On some TVs the volume is not Android's business" to
        "When the remote control changes the volume of a soundbar or receiver directly, many of them take no orders from an app. Where sound goes past the protection, this app asks them once to turn down, and says so if it cannot tell whether that helped. " +
            "A box or stick often leaves the volume to the TV that it is connected to. Loud sounds are held down there as well, but the app cannot turn that TV down, and it does not notice when you change its volume. " +
            "So when you have turned it up for a quieter video, turn it back down before the next loud one.",
    "Wireless headphones can start out too quiet" to
        "The app first has to find out who sets their volume, the TV or the headphones themselves. With new ones, that usually takes seconds. If you have turned the TV up by then, its volume may once go down to a lower number, and sounds the same. " +
            "A few headphones do it one way today and the other way tomorrow. The first time that happens, a film that starts right after they have connected is not protected until nothing has played for about 20 seconds. From then on, they can start out too quiet each time. " +
            "If step 7 on the page \"Set-up\" is done, the app is usually sure within two seconds.",
    "Advertisements are recognised by a sign" to
        "Some apps do not let you wind forward during advertisements, and that is what gives them away. Netflix, Pluto TV and Tubi show no such sign.",
    "It gets to know what comes again" to
        "When a loud moment comes a second time, the app remembers what the sound before it is like. From then on it turns the TV down shortly before that moment, once it has been right about this a few times. " +
            "It takes about two seconds of listening, so a sound that is loud from its start still comes as a surprise. " +
            "What it keeps is a rough outline of pitch and loudness, and no recording. This stays on the TV.",
    "Subtitles are not for every app" to
        "Many paid streaming services keep their sound to themselves. Android hands out silence then, and the app says so. What the TV understands by itself gives the gist, and many words are wrong. " +
            "While subtitles are on, or a computer in your home says what loud sounds were, surround sound has to be off. Otherwise films with Dolby or DTS sound may not start. " +
            "From Android 13 on, a small sign at the top of the screen shows that an app hears the others.",
    "What leaves the TV" to
        "Nothing, unless you set up a computer in your home or an assistant. The computer gets the sound of the TV while it makes subtitles, and a few seconds around each loud moment if it says what they were. " +
            "The assistant gets your wishes together with your settings, the names of your apps and the list of loud moments, and the lines of subtitles that it repairs or translates. It never gets any sound. " +
            "Whatever goes to the computer in your home, also its password, is not encrypted in your network.",
)
