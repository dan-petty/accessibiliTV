package com.danielpetty.accessibilitv.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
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
            when {
                setup.turnSurroundOff() -> onChange()
                setup.mayChangeSettings -> setup.openSound()
                else -> setup.openWriteSettings()
            }
        },
        onCheckApps = onCheckApps,
    )
}

@Composable
fun SetupSteps(state: SetupState, onGuard: () -> Unit, onLoudness: () -> Unit, onSessions: () -> Unit, onSurround: () -> Unit, onCheckApps: () -> Unit) {
    Page("Set-up") {
        item { Remark("A computer can do steps 1 to 4 for you: run scripts/setup-tv.sh from the project page. Or go through them here.") }
        item {
            ActionRow("1. Switch the protection on", "In the accessibility settings of the TV, choose \"accessibiliTV sound protection\" and switch it on.", done(state.guard), onClick = onGuard)
        }
        item {
            ActionRow("2. Let it see how loud the TV is", "Android calls this \"record audio\". The app never listens to the room.", done(state.loudness), onClick = onLoudness)
        }
        item {
            ActionRow(
                "3. Let it recognise advertisements",
                "Allow access to notifications. Only then does Android show what other apps say about the thing that they are playing. The notifications themselves are turned away.",
                done(state.sessions),
                onClick = onSessions,
            )
        }
        item {
            ActionRow("4. Turn surround sound off", "Surround sound goes past the protection. In the sound settings of the TV, set surround sound to \"None\" or \"Never\".", done(state.surroundOff), onClick = onSurround)
        }
        item { ActionRow("5. Check your apps", "Finds out which apps the protection reaches on this TV.", onClick = onCheckApps) }
        item {
            Remark(
                if (state.revival) {
                    "This app can switch the protection back on by itself if the TV ever drops it."
                } else {
                    "Some TVs drop the protection after a restart or an update. The app can switch it back on by itself, but only a computer can allow that. The script does it."
                },
            )
        }
    }
}

private fun done(yes: Boolean) = if (yes) "\u2713 Done" else "To do"
