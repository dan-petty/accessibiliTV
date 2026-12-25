package com.danielpetty.accessibilitv.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.danielpetty.accessibilitv.home.Setup
import com.danielpetty.accessibilitv.home.SetupState

@Composable
fun SetupPage(state: SetupState, setup: Setup, onChange: () -> Unit, onCheckApps: () -> Unit) {
    val askForLoudness = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChange() }
    SetupSteps(
        state = state,
        onGuard = { if (setup.switchGuardOn()) onChange() else setup.openAccessibility() },
        onLoudness = { askForLoudness.launch(Manifest.permission.RECORD_AUDIO) },
        onSessions = setup::openSessions,
        onSurround = {
            setup.changeSurround()
            onChange()
        },
        onCheckApps = onCheckApps,
    )
}

@Composable
fun SetupSteps(state: SetupState, onGuard: () -> Unit, onLoudness: () -> Unit, onSessions: () -> Unit, onSurround: () -> Unit, onCheckApps: () -> Unit) {
    Page("Set-up") {
        item { Remark("A computer can do all of this except step 5: run scripts/setup-tv.sh from the project page. Or go through it here.") }
        item {
            Step(
                "1. Switch the protection on",
                "In the accessibility settings of the TV, choose \"accessibiliTV sound protection\" and switch it on. If only the first page of the settings opens, look for them under \"System\" or \"Device Preferences\".",
                state.guard,
                onGuard,
            )
        }
        item {
            Step(
                "2. Let it see how loud the TV is",
                "Android calls this \"record audio\", but the app never listens to the room. Without it, the app may not notice when sound goes past the protection. If the TV gives you a choice, take \"While using the app\", " +
                    "because \"Only this time\" does not last. If it no longer asks, allow it in the settings of the TV, under Apps.",
                state.loudness,
                onLoudness,
            )
        }
        item {
            Step(
                "3. Let it recognise advertisements",
                "Allow access to notifications. On older TVs, this is under \"Apps\", \"Special app access\", \"Notification access\". Only then does Android show what other apps say about the thing that they are playing. " +
                    "The app does not look at the notifications themselves.",
                state.sessions,
                onSessions,
            )
        }
        item { Step("4. Turn surround sound off", "Surround sound goes past the protection. In the sound settings of the TV, set surround sound to \"None\" or \"Never\".", state.surroundOff, onSurround) }
        item { ActionRow("5. Check your apps", "Finds out which apps the protection reaches on this TV.", onClick = onCheckApps) }
        item {
            Step(
                "6. Let it switch itself back on",
                "Some TVs drop the protection after a restart or an update. Only a computer can allow this. The script does it, and so does\n" +
                    "adb shell pm grant ${LocalContext.current.packageName} android.permission.WRITE_SECURE_SETTINGS",
                state.revival,
            ) {}
        }
        item {
            Step(
                "7. Let it find out where sound goes",
                "It then notices within a second when an app goes past the protection, and there is no need to check each app. Only a computer can allow this. The script does it, and so does\n" +
                    "adb shell pm grant ${LocalContext.current.packageName} android.permission.DUMP",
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

/** Step 4, for the pages of whatever takes the sound of other apps. */
@Composable
fun SurroundRow(onClick: () -> Unit) {
    val focus = LocalFocusManager.current
    ActionRow(
        "Turn surround sound off",
        "While this app takes the sound of the others, Android refuses Dolby and DTS sound from them. A film that has it may then not start.",
        "To do",
    ) {
        // This row is about to go away.
        focus.moveFocus(FocusDirection.Up)
        onClick()
    }
}

@Composable
private fun Step(title: String, detail: String, done: Boolean, onClick: () -> Unit) = ActionRow(title, detail, if (done) "Done" else "To do", done, onClick = onClick)
