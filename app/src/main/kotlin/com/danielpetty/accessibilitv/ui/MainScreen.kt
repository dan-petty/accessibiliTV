package com.danielpetty.accessibilitv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.danielpetty.accessibilitv.connect.Helpers
import com.danielpetty.accessibilitv.connect.Keys
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.home.Guard
import com.danielpetty.accessibilitv.home.Home
import com.danielpetty.accessibilitv.listening.Listening

enum class Place(val title: String) {
    PROTECTION("Protection"),
    LOUD("Loud moments"),
    APPS("Apps"),
    SUBTITLES("Subtitles"),
    SETUP("Set-up"),
    ABOUT("What to expect"),
}

/** No package has this name, because those have a dot in them. */
private const val NOTICES = "notices"

/** The places on the left, and the one that has been chosen on the right. */
@Composable
fun MainScreen(home: Home) {
    val setup by home.setupState.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val listening by Listening.status.collectAsStateWithLifecycle()
    var place by rememberSaveable { mutableStateOf(Place.PROTECTION) }
    /** A page that belongs to a row of another one: that of the app with this package name, or [NOTICES]. */
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var insidePage by remember { mutableStateOf(false) }
    val chosen = remember { FocusRequester() }
    val page = remember { FocusRequester() }
    val pages = rememberSaveableStateHolder()

    fun open(page: String?) {
        // The focus waits outside while one page takes the place of another.
        chosen.requestFocus()
        detail = page
    }

    // Back leads from a page to the list, and from there out of the app.
    BackHandler(enabled = insidePage) { chosen.requestFocus() }
    LaunchedEffect(Unit) { chosen.requestFocus() }

    Row(Modifier.fillMaxSize()) {
        val needCare = setOfNotNull(Place.SETUP.takeUnless { setup.isComplete }, Place.SUBTITLES.takeIf { settings.subtitles.enabled && !listening.isRunning })
        Places(place, chosen, needCare) {
            if (it != place && detail != null) {
                // Whoever walks away from an app does not want to land on its row later.
                pages.removeState(place)
                detail = null
            }
            place = it
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .onFocusChanged { insidePage = it.hasFocus }
                .focusRequester(page)
                // A page begins at the top or where it was left, and not at the row that happens to be next to the list.
                .focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Right) page.requestFocus() } }
                .focusGroup(),
        ) {
            val opened = detail
            if (opened != null) {
                if (opened == NOTICES) NoticesPage() else AppPlace(home, opened)
                BackHandler { open(null) }
            } else {
                pages.SaveableStateProvider(place) {
                    when (place) {
                        Place.PROTECTION -> ProtectionPlace(home)
                        Place.LOUD -> LoudPlace(home, ::open)
                        Place.APPS -> AppsPlace(home, ::open)
                        Place.SUBTITLES -> SubtitlesPlace(home)
                        Place.SETUP -> SetupPage(setup, home.setup, onChange = home::look, onCheckApps = { chosen.requestFocus(); place = Place.APPS })
                        Place.ABOUT -> AboutPage(home.version, onNotices = { open(NOTICES) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Places(place: Place, chosen: FocusRequester, needCare: Set<Place>, onChoose: (Place) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.width(232.dp).fillMaxHeight().padding(start = 40.dp, top = 28.dp).focusRestorer(chosen).focusGroup(),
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
                val title = if (it in needCare) "${it.title} \u2022" else it.title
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
private fun LoudPlace(home: Home, onOpen: (String) -> Unit) {
    val log by home.loudLog.collectAsStateWithLifecycle()
    LoudPage(log, home::label, onOpen, onForget = home::forgetLoud)
}

@Composable
private fun AppsPlace(home: Home, onOpen: (String) -> Unit) {
    val apps by home.apps.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val findings by home.findings.collectAsStateWithLifecycle()
    val status by Guard.status.collectAsStateWithLifecycle()
    AppsPage(apps, settings, findings, output = status?.output) { onOpen(it.packageName) }
}

@Composable
private fun SubtitlesPlace(home: Home) {
    val status by Listening.status.collectAsStateWithLifecycle()
    val guard by Guard.status.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val keys by home.keys.collectAsStateWithLifecycle()
    val hasAssistant = remember(settings.assistant, settings.hub, keys) { Helpers(settings, keys ?: Keys()).hasAssistant }
    val context = LocalContext.current
    SubtitlesPage(status, guardRuns = guard != null, hasAssistant, settings, home::label, onAsk = { Listening.ask(context) }, home::change)
}

@Composable
private fun AppPlace(home: Home, app: String) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val findings by home.findings.collectAsStateWithLifecycle()
    val status by Guard.status.collectAsStateWithLifecycle()
    AppPage(
        app = KnownApp(home.label(app), app),
        rule = settings.apps[app],
        findings = findings,
        output = status?.output,
        canCheck = status != null,
        onRule = { rule -> home.change { it.copy(apps = if (rule == null) it.apps - app else it.apps + (app to rule)) } },
        onCheck = { if (Guard.tell(ToGuard.CheckSound(app))) home.open(app) },
        onAdBreaks = {
            Guard.tell(ToGuard.HasAdBreaks(app, it))
            home.lookSoon()
        },
        onForget = {
            Guard.tell(ToGuard.ForgetApp(app))
            home.lookSoon()
        },
    )
}
