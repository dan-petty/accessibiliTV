package com.danielpetty.accessibilitv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.home.Guard
import com.danielpetty.accessibilitv.home.Home

enum class Place(val title: String) {
    PROTECTION("Protection"),
    APPS("Apps"),
    SETUP("Set-up"),
    ABOUT("What to expect"),
}

/** The places on the left, and the one that has been chosen on the right. */
@Composable
fun MainScreen(home: Home) {
    val setup by home.setupState.collectAsStateWithLifecycle()
    var place by rememberSaveable { mutableStateOf(Place.PROTECTION) }
    var insidePage by remember { mutableStateOf(false) }
    val chosen = remember { FocusRequester() }

    // Back leads from a page to the list, and from there out of the app.
    BackHandler(enabled = insidePage) { chosen.requestFocus() }
    LaunchedEffect(Unit) { chosen.requestFocus() }

    Row(Modifier.fillMaxSize()) {
        Places(place, chosen, needsCare = if (setup.isComplete) null else Place.SETUP, onChoose = { place = it })
        Box(Modifier.weight(1f).fillMaxHeight().onFocusChanged { insidePage = it.hasFocus }) {
            when (place) {
                Place.PROTECTION -> ProtectionPlace(home)
                Place.APPS -> AppsPlace(home)
                Place.SETUP -> SetupPage(setup, home.setup, onChange = home::look, onCheckApps = { place = Place.APPS })
                Place.ABOUT -> AboutPage()
            }
        }
    }
}

@Composable
private fun Places(place: Place, chosen: FocusRequester, needsCare: Place?, onChoose: (Place) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.width(232.dp).fillMaxHeight().padding(start = 40.dp, top = 28.dp).focusRestorer(chosen),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "accessibiliTV",
            Modifier.padding(start = 16.dp, bottom = 16.dp),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = colors.primary,
        )
        Place.entries.forEach {
            Surface(
                selected = it == place,
                onClick = { onChoose(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (it == place) Modifier.focusRequester(chosen) else Modifier)
                    // Moving through the list is enough to see each page.
                    .onFocusChanged { focus -> if (focus.isFocused) onChoose(it) },
                shape = SelectableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                colors = SelectableSurfaceDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = colors.onSurfaceVariant,
                    focusedContainerColor = colors.inverseSurface,
                    focusedContentColor = colors.inverseOnSurface,
                    selectedContainerColor = colors.surfaceVariant,
                    selectedContentColor = colors.onSurface,
                    focusedSelectedContainerColor = colors.inverseSurface,
                    focusedSelectedContentColor = colors.inverseOnSurface,
                ),
                scale = SelectableSurfaceDefaults.scale(focusedScale = 1f, focusedSelectedScale = 1f),
            ) {
                val title = if (it == needsCare) "${it.title} \u2022" else it.title
                Text(title, Modifier.padding(horizontal = 16.dp, vertical = 11.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun ProtectionPlace(home: Home) {
    val status by Guard.status.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val setup by home.setupState.collectAsStateWithLifecycle()
    ProtectionPage(status, switchedOn = setup.guard, app = home.label(status?.app), settings = settings, change = home::change)
}

@Composable
private fun AppsPlace(home: Home) {
    val apps by home.apps.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val findings by home.findings.collectAsStateWithLifecycle()
    val status by Guard.status.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val app = apps.firstOrNull { it.packageName == open }
    if (app == null) {
        AppsPage(apps, settings, findings, output = status?.output, onOpen = { open = it.packageName })
    } else {
        BackHandler { open = null }
        AppPage(
            app = app,
            rule = settings.apps[app.packageName],
            findings = findings,
            output = status?.output,
            canCheck = status != null,
            onRule = { rule -> home.change { it.copy(apps = if (rule == null) it.apps - app.packageName else it.apps + (app.packageName to rule)) } },
            onCheck = { if (Guard.tell(ToGuard.CheckSound(app.packageName))) home.open(app.packageName) },
            onAdBreaks = {
                Guard.tell(ToGuard.HasAdBreaks(app.packageName, it))
                home.lookSoon()
            },
            onForget = {
                Guard.tell(ToGuard.ForgetApp(app.packageName))
                home.lookSoon()
            },
        )
    }
}
