package com.danielpetty.accessibilitv.ui

import android.Manifest
import android.os.Build
import android.os.Process
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.danielpetty.accessibilitv.home.Home
import com.danielpetty.accessibilitv.home.SetupState

@Composable
fun SetupPage(state: SetupState, home: Home, onCheckApps: () -> Unit) {
    val askForLoudness = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { home.look() }
    SetupSteps(
        state = state,
        onGuard = home::switchGuardOn,
        onLoudness = { askForLoudness.launch(LOUDNESS) },
        onSessions = home.setup::openSessions,
        onSurround = home::changeSurround,
        onCheckApps = onCheckApps,
    )
}

/** The second one lets the app say on the screen that the protection has stopped. Before Android 13, nobody had to allow that. */
private val LOUDNESS = listOfNotNull(
    Manifest.permission.RECORD_AUDIO,
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null,
).toTypedArray()

@Composable
fun SetupSteps(state: SetupState, onGuard: () -> Unit, onLoudness: () -> Unit, onSessions: () -> Unit, onSurround: () -> Unit, onCheckApps: () -> Unit) {
    Page("Set-up") {
        item { Remark("A computer can do all of this except step 5, with a script that github.com/dan-petty/accessibiliTV explains. Or go through it here.") }
        item {
            Step(
                "1. Switch the protection on",
                "In the accessibility settings of the TV, go down to \"Services\", choose \"accessibiliTV sound protection\" and switch it on. If it is on already, switch it off and on again. " +
                    "If only the first page of the settings opens, look for \"Accessibility\" under \"System\" or \"Device Preferences\"." + if (state.guard) "" else refusal(),
                state.guard,
                onGuard,
            )
        }
        item {
            Step(
                "2. Let it see how loud the TV is",
                "Android calls this \"record audio\", but the app never listens to the room. Without it, the app may not notice when sound goes past the protection. If the TV gives you a choice, take \"While using the app\", " +
                    "because \"Only this time\" does not last. Some TVs also ask about notifications. The app uses them to say that the protection has stopped. " +
                    "If the TV no longer asks, allow it in its settings, under Apps." +
                    if (state.loudness && !state.messages) "\nOnly its notifications are not allowed yet, so the screen cannot say when the protection has stopped." else "",
                state.loudness && state.messages,
                onLoudness,
            )
        }
        item {
            Step(
                "3. Let it recognise advertisements",
                "Allow access to notifications. On older TVs, this is under \"Apps\", \"Special app access\", \"Notification access\". Only then does Android show what other apps say about the thing that they are playing. " +
                    "The app does not look at the notifications themselves. This also lets it come back after something has ended all of it, such as \"Force stop\".",
                state.sessions,
                onSessions,
            )
        }
        item {
            Step(
                "4. Turn surround sound off",
                "Surround sound goes past the protection. In the sound settings of the TV, set surround sound to \"None\" or \"Never\". If you do not see it, open \"Advanced sound settings\" first. " +
                    "If only the first page of the settings opens, look for \"Sound\" there or under \"Device Preferences\".",
                state.surroundOff,
                onSurround,
            )
        }
        item { ActionRow("5. Check your apps", "Finds out which apps the protection reaches on this TV.", onClick = onCheckApps) }
        item {
            Step(
                "6. Let it switch itself back on",
                "Some TVs end the protection in standby, after a restart or after an update. Only a computer can allow this. The script does it, and so does\n" +
                    "adb shell pm grant $PROFILE${LocalContext.current.packageName} android.permission.WRITE_SECURE_SETTINGS",
                state.revival,
            ) {}
        }
        item {
            Step(
                "7. Let it find out where sound goes",
                "It then notices within a second when an app goes past the protection, and there is no need to check each app. Together with step 2, it usually also notices when the TV shows one of its own channels or HDMI inputs, which no app can hold down on most TVs. Only a computer can allow this. The script does it, and so does\n" +
                    "adb shell pm grant $PROFILE${LocalContext.current.packageName} android.permission.DUMP",
                state.paths,
            ) {}
        }
        item {
            Step(
                "8. Keep subtitles allowed",
                "Otherwise Android asks again after every restart of the TV. Only a computer can allow this for good. The script does it, and so does\n" +
                    "adb shell appops set ${LocalContext.current.packageName} PROJECT_MEDIA allow",
                state.sound,
            ) {}
        }
    }
}

/** In any profile of the TV but the first, "pm grant" has to know which one is meant. Each has 100,000 numbers for its apps. */
private val PROFILE = (Process.myUid() / 100_000).let { if (it == 0) "" else "--user $it " }

/** Android 14 refuses the guard if the app was first installed from a file on the TV, and does not say so. */
@Composable
private fun refusal() = if (Build.VERSION.SDK_INT != Build.VERSION_CODES.UPSIDE_DOWN_CAKE) "" else {
    "\nIf the TV switches it off again at once, only a computer can allow it. The script does it, and so does\n" +
        "adb shell appops set ${LocalContext.current.packageName} ACCESS_RESTRICTED_SETTINGS allow"
}

/** Step 4, for the pages of whatever takes the sound of other apps. */
@Composable
fun SurroundRow(onClick: () -> Unit) {
    val focus = LocalFocusManager.current
    ActionRow(
        "Turn surround sound off",
        "While this app takes the sound of the others, Android refuses Dolby and DTS sound from them. A film that has it may then not start. " +
            "If the sound settings of the TV open, set it to \"None\" or \"Never\" there, maybe under \"Advanced sound settings\".",
        "To do",
    ) {
        // This row is about to go away.
        focus.moveFocus(FocusDirection.Up)
        onClick()
    }
}

@Composable
private fun Step(title: String, detail: String, done: Boolean, onClick: () -> Unit) = ActionRow(title, detail, if (done) "Done" else "To do", done, onClick = onClick)
