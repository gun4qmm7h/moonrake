package app.moonrake.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import app.moonrake.ui.bed.LevelScreen
import app.moonrake.ui.bed.MeshScreen
import app.moonrake.ui.camera.CameraFull
import app.moonrake.ui.console.ConsoleScreen
import app.moonrake.ui.console.unreadErrors
import app.moonrake.ui.files.FilesScreen
import app.moonrake.ui.gcode.GcodeScreen
import app.moonrake.ui.history.HistoryScreen
import app.moonrake.ui.macros.MacrosScreen
import app.moonrake.ui.move.MoveScreen
import app.moonrake.ui.parts.AskDialog
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.isShort
import app.moonrake.ui.print.PrintScreen
import app.moonrake.ui.print.cancel
import app.moonrake.ui.print.ringColor
import app.moonrake.ui.settings.SettingsScreen
import app.moonrake.ui.setup.AlertsOffer
import app.moonrake.ui.setup.SetupScreen
import app.moonrake.ui.skip.SkipScreen
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.MoonrakeTheme
import app.moonrake.ui.theme.Type
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/** The whole app below the activity. */
@Composable
fun Root(model: AppModel, nav: Nav = rememberNav()) = MoonrakeTheme {
    val ui = remember(model, nav) { Ui(model, nav) }
    val settings by ui.settings()
    val bar = remember { SnackbarHostState() }
    LaunchedEffect(model) {
        model.messages.collectLatest { bar.currentSnackbarData?.dismiss(); bar.showSnackbar(it, duration = SnackbarDuration.Long) }
    }
    Box(Modifier.fillMaxSize().background(Ink.Night).imePadding()) {
        if (settings.endpoint == null) {
            SetupScreen(ui)
        } else {
            BackHandler(nav.canGoBack, nav::back)
            Column(Modifier.fillMaxSize()) {
                val page = nav.page
                // Each screen starts with fresh local state, such as an open sheet.
                Box(Modifier.weight(1f).then(if (page == null) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))) {
                    key(page ?: nav.tab.takeIf { it != Tab.Gcode } ?: Tab.Print) { if (page != null) PageContent(ui, page) else TabContent(ui, nav.tab) }
                }
                // What is being typed on needs the room above the keyboard more than the tabs do.
                if (page == null && !keyboardOpen()) TabBar(ui)
            }
            if (ui.more) MoreSheet(ui)
            AlertsOffer(ui)
        }
        SnackbarHost(bar, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom)).padding(bottom = 76.dp, start = 12.dp, end = 12.dp)) {
            Snackbar(shape = RoundedCornerShape(16.dp), containerColor = Ink.Raised, contentColor = Ink.Text) { Text(it.visuals.message, style = Type.Body) }
        }
    }
    CancelFromNotification(ui)
    AskDialog(ui)
}

/** Puts the usual "Cancel this print?" once the printer is connected, if that print is still the one running. */
@Composable
private fun CancelFromNotification(ui: Ui) {
    val file by ui.model.cancelAsked.collectAsState()
    val state by ui.state()
    LaunchedEffect(file, state.live) {
        val wanted = file ?: return@LaunchedEffect
        val print = state.status?.print ?: return@LaunchedEffect
        if (!state.live) return@LaunchedEffect
        ui.model.cancelAsked.value = null
        if (print.state.active && print.filename.substringAfterLast('/') == wanted.substringAfterLast('/')) ui.ask(cancel(ui, print.filename))
        else ui.say("That print is no longer running.")
    }
}

@Composable
private fun keyboardOpen(): Boolean {
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    val open by remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    return open
}

@Composable
private fun TabContent(ui: Ui, tab: Tab) = when (tab) {
    Tab.Print, Tab.Gcode -> PrintPager(ui)
    Tab.Move -> MoveScreen(ui)
    Tab.Files -> FilesScreen(ui)
    Tab.Macros -> MacrosScreen(ui)
}

/** The two views of Print side by side. The 3D picture and the layer slider keep their own sideways drags. */
@Composable
private fun PrintPager(ui: Ui) {
    val views = listOf(Tab.Print, Tab.Gcode)
    val pager = rememberPagerState(views.indexOf(ui.nav.tab)) { views.size }
    LaunchedEffect(ui.nav.tab) { pager.animateScrollToPage(views.indexOf(ui.nav.tab)) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.drop(1).collect { moving -> if (!moving) ui.nav.show(views[pager.currentPage]) }
    }
    HorizontalPager(pager, Modifier.fillMaxSize()) { if (views[it] == Tab.Gcode) GcodeScreen(ui) else PrintScreen(ui) }
}

@Composable
private fun PageContent(ui: Ui, page: Page) = when (page) {
    Page.Camera -> CameraFull(ui)
    Page.Skip -> SkipScreen(ui)
    Page.Bed -> MeshScreen(ui)
    Page.Level -> LevelScreen(ui)
    Page.History -> HistoryScreen(ui)
    Page.Console -> ConsoleScreen(ui)
    Page.Settings -> SettingsScreen(ui)
}

@Composable
private fun TabBar(ui: Ui) {
    val state by ui.state()
    val tint = ringColor(state)
    val inset = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    val short = isShort()
    Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(start = 12.dp, end = 12.dp, top = if (short) 0.dp else 6.dp, bottom = inset.coerceAtLeast(if (short) 6.dp else 22.dp)).selectableGroup()) {
        for (t in Tab.entries - Tab.Gcode) {
            val on = t == ui.nav.tab || t == Tab.Print && ui.nav.tab == Tab.Gcode
            val ink: Color = if (on) tint else Ink.Dim
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).selectable(on, role = Role.Tab) { ui.nav.show(t) }.heightIn(min = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Icon(t.icon, null, Modifier.size(24.dp), tint = ink)
                Text(t.label, style = Type.Tab, color = ink, maxLines = 1)
            }
        }
    }
}

@Composable
private fun MoreSheet(ui: Ui) {
    val state by ui.state()
    fun go(p: Page) { ui.more = false; ui.nav.open(p) }
    Sheet("More", { ui.more = false }) {
        Column {
            val status = state.status
            if (status != null && status.print.state.active && status.exclude.objects.isNotEmpty()) {
                ListRow("Skip an object", icon = Glyphs.Skip, detail = "Leave out a part that has failed", onClick = { go(Page.Skip) })
            }
            if (state.info?.hasScrews != false) ListRow("Level the bed", icon = Glyphs.Level, detail = "Which knobs to turn, and how far", onClick = { go(Page.Level) })
            if (state.info?.hasMesh != false) ListRow("Bed mesh", icon = Glyphs.Mesh, onClick = { go(Page.Bed) })
            val news = unreadErrors(ui)
            ListRow("Console", icon = if (news) Glyphs.Warning else Glyphs.Console, iconTint = if (news) Ink.Red else Ink.Dim, detail = if (news) "New errors" else null, onClick = { go(Page.Console) })
            ListRow("History", icon = Glyphs.History, onClick = { go(Page.History) })
            ListRow("Settings", icon = Glyphs.Settings, onClick = { go(Page.Settings) })
        }
    }
}
