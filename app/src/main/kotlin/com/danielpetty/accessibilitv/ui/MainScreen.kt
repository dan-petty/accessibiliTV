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
import com.danielpetty.accessibilitv.core.guard.source
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.subtitle.homeSpeech
import com.danielpetty.accessibilitv.home.Guard
import com.danielpetty.accessibilitv.home.Home
import com.danielpetty.accessibilitv.listening.Listening
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Place(val title: String) {
    PROTECTION("Protection"),
    LOUD("Loud moments"),
    APPS("Apps"),
    SUBTITLES("Subtitles"),
    ASSISTANT("Assistant"),
    COMPUTER("Home computer"),
    SETUP("Set-up"),
    ABOUT("What to expect"),
}

/**
 * Pages that belong to a row of another one. The package name of an app stands for the page of that app, and no package has
 * one of these names, because those have a dot in them.
 */
object Extra {
    const val NOTICES = "notices"
    const val WRITE_WISH = "write-wish"
    const val PHONE_WISH = "phone-wish"
    const val WISH = "wish"
    const val HELPER = "helper"
    const val PHONE_KEY = "phone-key"
    const val PHONE_MODEL = "phone-model"
    const val PHONE_COMPUTER = "phone-computer"
}

/** The places on the left, and the one that has been chosen on the right. */
@Composable
fun MainScreen(home: Home) {
    val setup by home.setupState.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val listening by Listening.status.collectAsStateWithLifecycle()
    val wish by home.wishes.state.collectAsStateWithLifecycle()
    val isUnsaved by home.isUnsaved.collectAsStateWithLifecycle()
    var place by rememberSaveable { mutableStateOf(Place.PROTECTION) }
    /** The pages that lead from there to the one on the screen: package names, or names from [Extra]. */
    var path by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var insidePage by remember { mutableStateOf(false) }
    val chosen = remember { FocusRequester() }
    val page = remember { FocusRequester() }
    val pages = rememberSaveableStateHolder()

    fun go(to: List<String>) {
        // The focus waits outside while one page takes the place of another.
        chosen.requestFocus()
        (path - to.toSet()).forEach(pages::removeState)
        path = to
    }
    fun open(page: String) = go(path + page)
    fun back() = go(path.dropLast(1))
    fun make(text: String) {
        home.wish(text)
        go(listOf(Extra.WISH))
    }

    // Back leads from a page to the list, and from there out of the app.
    BackHandler(enabled = insidePage) { chosen.requestFocus() }
    LaunchedEffect(Unit) { chosen.requestFocus() }

    Row(Modifier.fillMaxSize()) {
        val needCare = setOfNotNull(
            Place.PROTECTION.takeIf { isUnsaved },
            Place.SETUP.takeUnless { setup.isComplete },
            Place.SUBTITLES.takeIf { settings.subtitles.enabled && !listening.isRunning },
            Place.ASSISTANT.takeIf { wish?.needAgreement.orEmpty().isNotEmpty() },
        )
        Places(place, chosen, needCare) {
            if (it != place && path.isNotEmpty()) {
                // Whoever walks away from an app does not want to land on its row later.
                (path + place).forEach(pages::removeState)
                path = emptyList()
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
            val opened = path.lastOrNull()
            if (opened != null) BackHandler { back() }
            pages.SaveableStateProvider(opened ?: place) {
                when (opened) {
                    null -> when (place) {
                        Place.PROTECTION -> ProtectionPlace(home)
                        Place.LOUD -> LoudPlace(home, ::open)
                        Place.APPS -> AppsPlace(home, ::open)
                        Place.SUBTITLES -> SubtitlesPlace(home)
                        Place.ASSISTANT -> AssistantPlace(home, ::make, ::open)
                        Place.COMPUTER -> ComputerPlace(home, ::open)
                        Place.SETUP -> SetupPage(setup, home, onCheckApps = { chosen.requestFocus(); place = Place.APPS })
                        Place.ABOUT -> AboutPage(home.version, onNotices = { open(Extra.NOTICES) })
                    }
                    Extra.NOTICES -> NoticesPage()
                    Extra.WRITE_WISH -> WritePage("What should be different?", "Advertisements are too loud", ::make)
                    Extra.PHONE_WISH -> PhoneWish(home, ::make)
                    Extra.WISH -> WishPlace(home, ::back)
                    Extra.HELPER -> HelperPlace(home, ::open)
                    Extra.PHONE_KEY -> PhoneKey(home, ::back)
                    Extra.PHONE_MODEL -> PhoneModelPlace(home, ::back)
                    Extra.PHONE_COMPUTER -> PhoneComputer(home, ::back)
                    else -> AppPlace(home, opened)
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
    val isUnsaved by home.isUnsaved.collectAsStateWithLifecycle()
    val apps by home.apps.collectAsStateWithLifecycle()
    val trouble = remember(status, setup, isUnsaved) { home.trouble() }
    ProtectionPage(status, switchedOn = setup.guard, app = status.source(home::label), settings, trouble, isSaved = !isUnsaved, apps, change = home::change)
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
    val setup by home.setupState.collectAsStateWithLifecycle()
    AppsPage(apps, settings, findings, output = status?.output, asksAndroid = setup.paths) { onOpen(it.packageName) }
}

@Composable
private fun SubtitlesPlace(home: Home) {
    val status by Listening.status.collectAsStateWithLifecycle()
    val guard by Guard.status.collectAsStateWithLifecycle()
    val settings by home.settings.collectAsStateWithLifecycle()
    val keys by home.keys.collectAsStateWithLifecycle()
    val setup by home.setupState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SubtitlesPage(
        status,
        guardRuns = guard != null,
        helpers(settings, keys).hasAssistant,
        setup.surroundOff,
        settings,
        onAsk = { Listening.ask(context) },
        onSurround = home::changeSurround,
        change = home::change,
    )
}

@Composable
private fun AssistantPlace(home: Home, onWish: (String) -> Unit, onOpen: (String) -> Unit) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val keys by home.keys.collectAsStateWithLifecycle()
    val check by home.assistantCheck.collectAsStateWithLifecycle()
    val wish by home.wishes.state.collectAsStateWithLifecycle()
    CheckAssistant(home, settings, keys)
    AssistantPage(settings, helpers(settings, keys), check, wish, home::label, onWish, onOpen, home::change)
}

@Composable
private fun HelperPlace(home: Home, onOpen: (String) -> Unit) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val keys by home.keys.collectAsStateWithLifecycle()
    val check by home.assistantCheck.collectAsStateWithLifecycle()
    var keyStays by remember { mutableStateOf(false) }
    CheckAssistant(home, settings, keys)
    HelperPage(
        settings,
        helpers(settings, keys),
        check,
        hasClaudeKey = keys?.claude.orEmpty().isNotBlank(),
        keyStays,
        onOpen = onOpen,
        onForgetKey = { home.scope.launch { keyStays = !home.changeKeys { it.with(claude = "") } } },
        onCheck = { home.scope.launch { home.checkAssistant(isInDoubt = true) } },
        change = home::change,
    )
}

@Composable
private fun helpers(settings: Settings, keys: Keys?) = remember(settings, keys) { Helpers(settings, keys ?: Keys()) }

/** Asks once for everybody that is chosen, but not while somebody only walks past this page. */
@Composable
private fun CheckAssistant(home: Home, settings: Settings, keys: Keys?) = LaunchedEffect(settings.assistant.provider, settings.hub, keys) {
    delay(300)
    home.checkAssistant()
}

@Composable
private fun ComputerPlace(home: Home, onOpen: (String) -> Unit) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val keys by home.keys.collectAsStateWithLifecycle()
    val status by Listening.status.collectAsStateWithLifecycle()
    val speech by home.speechCheck.collectAsStateWithLifecycle()
    val sounds by home.soundCheck.collectAsStateWithLifecycle()
    val setup by home.setupState.collectAsStateWithLifecycle()
    var keyStays by remember { mutableStateOf(false) }
    LaunchedEffect(settings.hub, keys, status.homeSpeech == null) {
        delay(300)
        home.checkComputer()
    }
    ComputerPage(
        settings,
        isPaired = keys?.listening.orEmpty().isNotBlank(),
        now = status.homeSpeech,
        speech,
        sounds,
        setup.surroundOff,
        keyStays,
        onOpen,
        onSurround = home::changeSurround,
        onCheck = { home.scope.launch { home.checkComputer(isInDoubt = true) } },
        onForget = { home.scope.launch { keyStays = !home.forgetComputer() } },
        change = home::change,
    )
}

@Composable
private fun WishPlace(home: Home, onBack: () -> Unit) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val wish by home.wishes.state.collectAsStateWithLifecycle()
    val guard by Guard.status.collectAsStateWithLifecycle()
    val isUnsaved by home.isUnsaved.collectAsStateWithLifecycle()
    // It is gone after it was taken back, and after Android has ended the app in the meantime.
    val state = wish ?: return LaunchedEffect(Unit) { onBack() }
    val atHome = settings.assistant.provider == AssistantProvider.HOME_SERVER
    val trouble = remember(state, guard, isUnsaved) { home.trouble() }
    WishPage(state, atHome, settings, trouble, onAgree = home.wishes::agree, onUndo = home.wishes::undo, onRepeat = { home.wish(state.wish, again = true) })
}

@Composable
private fun AppPlace(home: Home, app: String) {
    val settings by home.settings.collectAsStateWithLifecycle()
    val findings by home.findings.collectAsStateWithLifecycle()
    val status by Guard.status.collectAsStateWithLifecycle()
    AppPage(
        app = KnownApp(home.label(app), app),
        rule = settings.apps[app],
        ads = settings.ads,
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
