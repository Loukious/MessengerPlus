package io.github.loukious.messengerplus.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.loukious.messengerplus.BuildConfig
import io.github.loukious.messengerplus.R
import io.github.loukious.messengerplus.core.Settings

/** Everything the screens read; owned by MainActivity. */
interface SettingsModel {
    val moduleState: ModuleState
    val frameworkDetail: String?
    val bound: Boolean
    val launcherVisible: Boolean
    val messengerVersion: InstalledMessengerVersion
    fun isOn(spec: ToggleSpec): Boolean
    fun setOn(spec: ToggleSpec, on: Boolean)
    val statusMode: String
    fun updateStatusMode(mode: String)
    fun sendStatusNow()
    val cooldownMinutes: Int
    fun updateCooldownMinutes(minutes: Int)
    fun openInternalMenu()
    fun updateLauncherVisible(visible: Boolean)
    fun openUrl(url: String)

    /** Not when the settings are shown inside Messenger. */
    val canPrepareApk: Boolean
    val prepareMessage: String?
    fun prepareApk()
}

private sealed interface Screen {
    data object Home : Screen
    data class Section(val title: String) : Screen
    data object About : Screen

    val route: String
        get() = when (this) {
            Home -> "home"
            is Section -> "section:$title"
            About -> "about"
        }

    companion object {
        fun fromRoute(route: String): Screen = when {
            route == "about" -> About
            route.startsWith("section:") ->
                route.removePrefix("section:").let { t ->
                    if (TOGGLE_SECTIONS.any { it.title == t }) Section(t) else Home
                }
            else -> Home
        }
    }
}

private const val REPO = "https://github.com/Loukious/MessengerPlus"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsApp(model: SettingsModel) {
    // Saved as route strings so rotation or a theme switch keeps the page.
    val stack = rememberSaveable(
        saver = listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<Screen>, String>(
            save = { list -> list.map { it.route } },
            restore = { routes -> mutableStateListOf(*routes.map(Screen::fromRoute).toTypedArray()) },
        ),
    ) { mutableStateListOf<Screen>(Screen.Home) }
    // Home's scroll position survives a visit to a section page.
    val homeList = rememberLazyListState()
    BackHandler(enabled = stack.size > 1) {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    val slide = with(LocalDensity.current) { 24.dp.roundToPx() }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    var depth by remember { mutableStateOf(1) }
    AnimatedContent(
        targetState = stack.last(),
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            // Forward slides in from the right, back from the left.
            val sign = if (stack.size >= depth) 1 else -1
            depth = stack.size
            (slideInHorizontally(spatial) { sign * slide } + fadeIn(effects)) togetherWith
                (slideOutHorizontally(spatial) { -sign * slide } + fadeOut(effects))
        },
        label = "screen",
    ) { screen ->
        val back: (() -> Unit)? = if (screen == Screen.Home) null else ({
            // AnimatedContent keeps the outgoing page clickable during exit.
            if (stack.size > 1 && stack.last() == screen) stack.removeAt(stack.lastIndex)
        })
        when (screen) {
            Screen.Home -> HomeScreen(model, homeList) { stack.add(it) }
            is Screen.Section -> SectionScreen(model, screen.title, back!!)
            Screen.About -> AboutScreen(model, back!!)
        }
    }
}

/** Large flexible app bar that collapses on scroll, over a lazy list. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsScaffold(
    title: String,
    onBack: (() -> Unit)?,
    listState: LazyListState = rememberLazyListState(),
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = bottom + 24.dp),
            content = content,
        )
    }
}

private fun summaryFor(model: SettingsModel, section: ToggleSection): String {
    if (section.extra == SectionExtra.LAUNCHER) {
        return if (model.launcherVisible) "Launcher icon shown" else "Launcher icon hidden"
    }
    if (section.extra == SectionExtra.INTERNAL) return "Messenger's hidden settings"
    val on = section.toggles.count { model.isOn(it) }
    return when {
        on == 0 -> "Off"
        section.toggles.size == 1 -> "On"
        else -> "$on of ${section.toggles.size} on"
    }
}

@Composable
private fun HomeScreen(model: SettingsModel, list: LazyListState, open: (Screen) -> Unit) {
    var showVersions by remember { mutableStateOf(false) }
    SettingsScaffold("Messenger Plus", onBack = null, listState = list) {
        item("status") { StatusCard(model.moduleState, model.frameworkDetail) }
        item("fb_version") {
            MessengerVersionCard(model.messengerVersion) { showVersions = true }
        }
        item("sections") {
            SectionHeader("Settings")
            val rows: List<@Composable (androidx.compose.ui.graphics.Shape) -> Unit> =
                TOGGLE_SECTIONS.map<ToggleSection, @Composable (androidx.compose.ui.graphics.Shape) -> Unit> { s ->
                    { shape ->
                        NavigationRow(shape, s.icon, s.title, summaryFor(model, s)) {
                            open(Screen.Section(s.title))
                        }
                    }
                } + { shape ->
                    NavigationRow(shape, R.drawable.ic_info, "About", "Version and links") {
                        open(Screen.About)
                    }
                }
            RowGroup(rows)
        }
        if (model.canPrepareApk) {
            item("lspatch") {
                SectionHeader("LSPatch and NPatch")
                RowGroup(listOf({ shape ->
                    NavigationRow(
                        shape, R.drawable.ic_layers, "Install beside Facebook",
                        model.prepareMessage ?: "Choose an original Messenger APK before you patch it", Trailing.None, model::prepareApk,
                    )
                }))
                Footnote(
                    "A patched Messenger can't be installed while Facebook or Instagram from Meta is. This saves a copy of the APK " +
                        "without that conflict. Patch the copy instead, with this module. For a bundle, choose its base.apk.",
                )
            }
        }
    }
    if (showVersions) {
        TestedVersionsDialog(model.messengerVersion) { showVersions = false }
    }
}

@Composable
private fun TestedVersionsDialog(installed: InstalledMessengerVersion, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Messenger version") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Installed: ${installed.versionName ?: "none"}", style = MaterialTheme.typography.bodyMedium)
                if (installed.packageName != MessengerVersions.MESSENGER_PACKAGE) {
                    Text("Package: ${installed.packageName}", style = MaterialTheme.typography.bodyMedium)
                }
                Text("Tested: ${MessengerVersions.TESTED.joinToString()}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Hooks are searched for again after every Messenger update, so other versions often work too. " +
                        "A switch whose target is missing from your version does nothing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SectionScreen(model: SettingsModel, title: String, back: () -> Unit) {
    val section = TOGGLE_SECTIONS.first { it.title == title }
    var confirmHide by remember { mutableStateOf(false) }
    var chooseCooldown by remember { mutableStateOf(false) }
    SettingsScaffold(title, back) {
        item("intro") { Footnote(section.intro, Modifier.padding(bottom = 4.dp)) }
        item("rows") {
            val rows = ArrayList<@Composable (androidx.compose.ui.graphics.Shape) -> Unit>()
            for (spec in section.toggles) {
                rows += { shape ->
                    SwitchRow(
                        shape, spec.icon, spec.title, spec.subtitle,
                        checked = model.isOn(spec), enabled = model.bound,
                    ) { model.setOn(spec, it) }
                }
            }
            if (section.extra == SectionExtra.LAUNCHER) {
                rows += { shape ->
                    SwitchRow(
                        shape, R.drawable.ic_apps, "Show launcher icon",
                        "Hide this app from the app drawer. You can still open it by holding the messenger title in Messenger, or from LSPosed/Vector",
                        checked = model.launcherVisible, enabled = true,
                    ) { if (it) model.updateLauncherVisible(true) else confirmHide = true }
                }
            }
            if (section.extra == SectionExtra.INTERNAL) {
                rows += { shape ->
                    NavigationRow(
                        shape, R.drawable.ic_open_in_new, "Open internal menu",
                        if (model.bound) "Opens Messenger and downloads the menu if it's missing" else "The module isn't active",
                    ) { model.openInternalMenu() }
                }
            }
            RowGroup(rows)
        }
        val hidesStatus = section.toggles.any { it.key == Settings.HIDE_ONLINE && model.isOn(it) }
        if (section.extra == SectionExtra.STATUS && hidesStatus && model.bound) {
            item("status") {
                SectionHeader("Online status")
                val choices = listOf(
                    Triple(Settings.STATUS_IDLE, "Idle", "As if Messenger was open in the background"),
                    Triple(Settings.STATUS_OFFLINE, "Offline", "As if you weren't there at all"),
                )
                RowGroup(
                    choices.map<Triple<String, String, String>, @Composable (androidx.compose.ui.graphics.Shape) -> Unit> { (mode, name, detail) ->
                        { shape ->
                            SwitchRow(
                                shape, if (mode == Settings.STATUS_IDLE) R.drawable.ic_hourglass else R.drawable.ic_visibility_off,
                                name, detail, checked = model.statusMode == mode, enabled = true,
                            ) { if (it) model.updateStatusMode(mode) }
                        }
                    } + { shape ->
                        NavigationRow(shape, R.drawable.ic_history, "Send status now", "Messenger has to be running") {
                            model.sendStatusNow()
                        }
                    },
                )
                Footnote("Changes here are sent right away, without a restart.")
            }
        }
        val coolsDown = section.toggles.any { it.key == Settings.CHAT_HEAD_COOLDOWN && model.isOn(it) }
        if (section.extra == SectionExtra.COOLDOWN && coolsDown && model.bound) {
            item("cooldown") {
                SectionHeader("Cooldown")
                RowGroup(listOf({ shape ->
                    NavigationRow(shape, R.drawable.ic_history, "Keep it away for", minutesText(model.cooldownMinutes)) { chooseCooldown = true }
                }))
                Footnote(
                    "Counts for each chat separately, from when you drag its chat head to the X. Opening the chat as a chat head " +
                        "yourself ends it early. A new time applies right away, without a restart. Android bubbles aren't affected.",
                )
            }
        }
        if (section.toggles.isNotEmpty()) {
            item("note") { Footnote("Messenger asks to restart the next time you open it.") }
        }
    }
    if (chooseCooldown) {
        CooldownDialog(model.cooldownMinutes, { chooseCooldown = false }) { chooseCooldown = false; model.updateCooldownMinutes(it) }
    }
    if (confirmHide) {
        AlertDialog(
            onDismissRequest = { confirmHide = false },
            title = { Text("Hide the launcher icon?") },
            text = {
                Text(
                    "The icon disappears from your app drawer. Messenger keeps working, and so do its hooks.\n\n" +
                        "To open this screen again: hold the messenger title at the top of your chats, " +
                        "or LSPosed / Vector → Modules → Messenger Plus → settings.",
                )
            },
            confirmButton = {
                TextButton({ confirmHide = false; model.updateLauncherVisible(false) }) { Text("Hide") }
            },
            dismissButton = { TextButton({ confirmHide = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CooldownDialog(current: Int, dismiss: () -> Unit, choose: (Int) -> Unit) {
    var typed by remember { mutableStateOf(current.toString()) }
    val minutes = typed.toIntOrNull()?.takeIf { it in 1..Settings.MOST_COOLDOWN_MINUTES }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Keep it away for") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (choice in COOLDOWN_CHOICES) {
                    Row(
                        Modifier.fillMaxWidth().selectable(minutes == choice, role = Role.RadioButton) { typed = choice.toString() },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(minutes == choice, onClick = null, Modifier.padding(12.dp))
                        Text(minutesText(choice))
                    }
                }
                OutlinedTextField(
                    typed, { text -> typed = text.filter(Char::isDigit).take(4) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Minutes") },
                    supportingText = { Text(if (minutes != null) minutesText(minutes) else "1 to ${Settings.MOST_COOLDOWN_MINUTES}") },
                    isError = minutes == null, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton({ minutes?.let(choose) }, enabled = minutes != null) { Text("Save") } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AboutScreen(model: SettingsModel, back: () -> Unit) {
    SettingsScaffold("About", back) {
        item("identity") {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Tokens.ScreenMargin),
                shape = RoundedCornerShape(Tokens.HeaderCardCorner),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MorphingBadge(Modifier.size(96.dp)) {
                        // The launcher icon's own background layer under its foreground.
                        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
                        Image(
                            painterResource(R.drawable.ic_launcher_foreground), null,
                            Modifier.fillMaxSize(),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Messenger Plus", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Removes ads and promotions from Messenger.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_tag), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Button({ model.openUrl(REPO) }, Modifier.fillMaxWidth().height(56.dp)) {
                        Icon(painterResource(R.drawable.ic_star), null)
                        Spacer(Modifier.width(8.dp))
                        Text("Star on GitHub")
                    }
                }
            }
        }
        item("links") {
            Spacer(Modifier.height(8.dp))
            RowGroup(listOf(
                { s -> NavigationRow(s, R.drawable.ic_history, "Changelog", "Release notes for every version", Trailing.External) { model.openUrl("$REPO/releases") } },
                { s -> NavigationRow(s, R.drawable.ic_terminal, "Source code", "Loukious/MessengerPlus", Trailing.External) { model.openUrl(REPO) } },
                { s -> NavigationRow(s, R.drawable.ic_bug, "Report a problem or suggest a feature", "Opens an issue on GitHub", Trailing.External) { model.openUrl("$REPO/issues") } },
            ))
        }
        item("credits") {
            Footnote(
                "Original design by hxreborn",
                Modifier.clickable { model.openUrl("https://github.com/hxreborn") },
            )
        }
    }
}
