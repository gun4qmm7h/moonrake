package app.moonrake.ui.bed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.bed.BedArea
import app.moonrake.core.control.Act
import app.moonrake.core.level.LevelFailure
import app.moonrake.core.level.MeshReport
import app.moonrake.core.level.MeshStep
import app.moonrake.core.level.Meshes
import app.moonrake.core.model.MeshStatus
import app.moonrake.core.model.Point
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.Status
import app.moonrake.core.text.Format
import app.moonrake.ui.Page
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.parts.ValueCell
import app.moonrake.ui.print.Ring
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** The bed mesh: how uneven the bed is, whether knobs can fix it, and measuring and saving a new one. */
@Composable
fun MeshScreen(ui: Ui) {
    val state by ui.state()
    val step by ui.model.mesh.step.collectAsStateWithLifecycle()
    KeepAwake(step.running)
    Screen(ui, "Bed mesh", page = true) {
        Live(ui, state) { status, info ->
            val now = step
            val mesh = status.mesh
            val report = remember(mesh) { Meshes.report(mesh) }
            when {
                !info.hasMesh -> Notice(
                    "No bed mesh configured", "Klipper evens out an uneven bed once its config has a [bed_mesh] section. It needs a probe such as a BLTouch.", Glyphs.Mesh,
                )
                now.running -> Running(now)
                now is MeshStep.Failed -> Failure(ui, now.failure, status, info)
                report == null -> Nothing(ui, status, info)
                else -> Loaded(ui, status, info, mesh, report)
            }
        }
    }
}

private fun measure(ui: Ui, status: Status, info: PrinterInfo): Ask {
    val points = info.meshConfig?.let { c -> c.countX?.let { it * (c.countY ?: it) } }
    val bed = status.bed
    val cold = info.hasBed && (bed?.target ?: 0.0) == 0.0 && (bed?.temperature ?: 0.0) < 40
    val text = listOfNotNull(
        (if (status.toolhead.allHomed) "The printer" else "The printer homes and then") + " probes the bed" + (if (points != null) " at $points points" else "") + ", which takes a few minutes.",
        if (status.mesh.loaded) "The mesh shown now is dropped first." else null,
        if (cold) "The bed is cold. It changes shape as it warms up, so a mesh measured at printing temperature fits better." else null,
        "Clear the bed, and take tools and hands off the printer.",
    ).joinToString(" ")
    return Ask("Measure a new mesh?", text, "Start measuring") { ui.model.mesh.measure() }
}

private fun save(ui: Ui) = Ask(
    "Save and restart Klipper?",
    "Klipper writes its config file and restarts. Heaters switch off and the printer has to home again. Other changes waiting to be saved are written as well.",
    "Save and restart",
) { ui.act("save", { if (it.ok) ui.say("Saved. Klipper is restarting.") }) { ui.model.controls.saveConfig() } }

@Composable
private fun ColumnScope.Running(step: MeshStep) {
    val p = step as? MeshStep.Probing
    val total = p?.total
    Pictured({
        Ring(if (p != null && total != null && total > 0) p.done / total.toFloat() else null, Ink.Silver) {
            Column(Modifier.align(Alignment.Center).semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (p == null) Text("Homing", style = Type.Heading)
                else if (p.done == 0) Text("Measuring", style = Type.Heading)
                else {
                    Text("${p.done}", style = Type.Huge)
                    Text(if (total != null) "of $total points" else "points", style = Type.Label)
                }
            }
        }
    }, gap = 60.dp) {
        Text(
            "Keep your hands clear. Klipper cannot break this off, so only the emergency stop ends it early.",
            Modifier.fillMaxWidth().padding(top = 36.dp, start = 16.dp, end = 16.dp), style = Type.Label, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ColumnScope.Failure(ui: Ui, f: LevelFailure, status: Status, info: PrinterInfo) {
    val blocked = ui.model.controls.block(Act.MeshCalibrate)
    Notice(f.title, f.advice, Glyphs.Warning, Ink.Amber) {
        f.detail?.let { Said(it) }
        PillButton("Try again", { ui.ask(measure(ui, status, info)) }, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Refresh, enabled = blocked == null)
        PillButton("Not now", ui.model.mesh::dismiss, Modifier.fillMaxWidth())
        if (blocked != null) Text(blocked, Modifier.fillMaxWidth(), style = Type.Small, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ColumnScope.Nothing(ui: Ui, status: Status, info: PrinterInfo) {
    val pending by ui.pending()
    val saved = status.mesh.profiles
    val blocked = ui.model.controls.block(Act.MeshCalibrate)
    Notice(
        "No mesh loaded",
        if (saved.isEmpty()) "Klipper prints as if the bed were perfectly flat. Measure a mesh so that it can follow the bed\u2019s real shape."
        else "Klipper does not load a saved mesh by itself after a restart. Many start macros load one, or measure a new one for every print.",
        Glyphs.Mesh,
    ) {
        PillButton("Measure a mesh", { ui.ask(measure(ui, status, info)) }, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Mesh, enabled = blocked == null)
        for (p in saved) PillButton("Load \u201C$p\u201D", { load(ui, p) }, Modifier.fillMaxWidth(), enabled = blocked == null, busy = "mesh" in pending)
        if (blocked != null) Text(blocked, Modifier.fillMaxWidth(), style = Type.Small, textAlign = TextAlign.Center)
    }
}

private fun load(ui: Ui, profile: String) = ui.act("mesh") { ui.model.controls.loadMesh(profile) }

@Composable
private fun ColumnScope.Loaded(ui: Ui, status: Status, info: PrinterInfo, mesh: MeshStatus, report: MeshReport) {
    val level by ui.level()
    val since by ui.model.mesh.since.collectAsStateWithLifecycle()
    val pending by ui.pending()
    var picked by remember(mesh.probed) { mutableStateOf<Pair<Int, Int>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    // Measured twice means that knobs were turned in between.
    val outdated = level.previous != null && (level.current?.takenAt ?: 0) > since
    val others = mesh.profiles - mesh.profile
    val blocked = ui.model.controls.block(Act.MeshCalibrate)

    Pictured({ Heatmap(mesh.probed, report, picked, { picked = it }, said(mesh, report)) }) {
        HeatLegend(Modifier.padding(top = 12.dp))
        picked?.let { (r, c) -> Text(spot(mesh, r, c), Modifier.fillMaxWidth().padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = Type.Body, textAlign = TextAlign.Center) }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            ValueCell(Format.signed(report.min, 2), "\u2193 Lowest")
            ValueCell(Format.signed(report.max, 2), "\u2191 Highest")
            ValueCell(Format.fixed(report.range, 2) + " mm", "Range")
        }
        if (outdated) Note("The bed was leveled after this mesh was measured, so it no longer fits. Measure a new one.", warn = true)
        else {
            Text(Meshes.meaning(report, info.hasScrews), Modifier.padding(top = 14.dp), style = Type.Body)
            if (Meshes.isPartial(mesh)) Note("This mesh covers only the area of one print, so it says little about the rest of the bed.")
            if (info.hasScrews && report.tilt > 0.10) ListRow(
                "Level the bed", Modifier.padding(top = 4.dp), "Which knobs to turn, and how far", Glyphs.Level, onClick = { ui.nav.open(Page.Level) }, trailing = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) },
            )
        }
        if (others.isNotEmpty()) ListRow(
            "Other saved meshes", detail = others.joinToString(), icon = Glyphs.Mesh, onClick = { choosing = true }, trailing = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) },
        )
        val unsaved = status.meshUnsaved && !outdated
        if (unsaved) Note("Not saved yet. Klipper forgets this mesh when it restarts.")
        val again = { ui.ask(measure(ui, status, info)) }
        Action(blocked) {
            if (unsaved) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton("Save", { ui.ask(save(ui)) }, Modifier.weight(1f), Pill.Primary, Glyphs.Check, enabled = blocked == null, busy = "save" in pending)
                PillButton("Measure again", again, Modifier.weight(1f), enabled = blocked == null && "save" !in pending)
            } else PillButton("Measure a new mesh", again, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Refresh, enabled = blocked == null)
        }
    }
    if (choosing) Sheet("Saved meshes", { choosing = false }, blocked) {
        Column {
            for (p in others) ListRow(p, detail = "Load it", icon = Glyphs.Mesh, enabled = blocked == null, onClick = { choosing = false; load(ui, p) })
        }
    }
}

@Composable
private fun Note(text: String, warn: Boolean = false) = Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    Icon(if (warn) Glyphs.Warning else Glyphs.Info, null, Modifier.size(24.dp), tint = if (warn) Ink.Amber else Ink.Dim)
    Text(text, Modifier.weight(1f), style = if (warn) Type.Body else Type.Label)
}

/** Where a square of the heatmap is on the bed. */
private fun place(mesh: MeshStatus, r: Int, c: Int): Point? {
    val a = mesh.min ?: return null
    val b = mesh.max ?: return null
    fun step(from: Double, to: Double, i: Int, n: Int) = if (n < 2) from else from + (to - from) * i / (n - 1)
    return Point(step(a.x, b.x, c, mesh.probed.first().size), step(a.y, b.y, r, mesh.probed.size))
}

private fun spot(mesh: MeshStatus, r: Int, c: Int): String {
    val at = place(mesh, r, c)?.let { "X ${Format.fixed(it.x, 0)}, Y ${Format.fixed(it.y, 0)}: " }.orEmpty()
    return at + Format.signed(mesh.probed[r][c], 3) + " mm"
}

/** The map in one sentence for a screen reader. */
private fun said(mesh: MeshStatus, report: MeshReport): String {
    val a = mesh.min
    val b = mesh.max
    fun words(at: Pair<Int, Int>): String {
        if (a == null || b == null || b.x <= a.x || b.y <= a.y) return ""
        return place(mesh, at.first, at.second)?.let { ", at the ${BedArea(a.x, a.y, b.x, b.y).words(it)}" }.orEmpty()
    }
    return "Height map of the bed, ${mesh.probed.first().size} by ${mesh.probed.size} points, front at the bottom. " +
        "Lowest ${Format.signed(report.min, 2)} mm${words(report.minAt)}. Highest ${Format.signed(report.max, 2)} mm${words(report.maxAt)}."
}
