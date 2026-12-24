package app.moonrake.ui.skip

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moonrake.core.bed.BedArea
import app.moonrake.core.bed.Part
import app.moonrake.core.bed.Parts
import app.moonrake.core.model.Point
import app.moonrake.core.model.Status
import app.moonrake.core.text.Format
import app.moonrake.ui.Tab
import app.moonrake.ui.Ui
import app.moonrake.ui.bed.Fixed
import app.moonrake.ui.bed.Pictured
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.Sheet
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type

/** The objects of the running print on a map and in a list. A failed one can be left out of the rest. */
@Composable
fun SkipScreen(ui: Ui) {
    val state by ui.state()
    Screen(ui, "Skip an object", page = true) {
        Live(ui, state) { status, info ->
            val parts = remember(status.exclude) { Parts.of(status.exclude) }
            when {
                !info.hasExclude -> Notice("Skipping is not set up", "Klipper can leave out single objects once its config has an [exclude_object] section.", Glyphs.Skip)
                !status.print.state.active -> Notice("Nothing is printing", "The objects of a print appear here while it is running or paused.", Glyphs.Skip)
                parts.isEmpty() -> Notice(
                    "No objects to choose from",
                    "This file does not say where one object ends and the next one begins. Turn on \u201CLabel objects\u201D or \u201CExclude objects\u201D in the slicer, then slice it again.", Glyphs.Skip,
                )
                else -> Objects(ui, status, parts)
            }
        }
    }
}

private fun key(part: Part) = "skip ${part.name}"

@Composable
private fun ColumnScope.Objects(ui: Ui, status: Status, parts: List<Part>) {
    val pending by ui.pending()
    val area = remember(status.toolhead.min, status.toolhead.max, parts) { BedArea.of(status.toolhead, parts.flatMap { it.outline.ifEmpty { listOfNotNull(it.center) } }) }
    var picked by remember { mutableStateOf<List<String>>(emptyList()) }
    var choosing by remember { mutableStateOf(false) }
    val left = parts.filter { !it.skipped && key(it) !in pending }
    fun pick(part: Part) {
        choosing = false
        picked = listOf(part.name)
        ui.ask(if (left.size > 1) skip(ui, part, area) else cancel(ui, part))
    }

    val nozzle = status.livePosition.let { if (it.size < 2) null else Point(it[0], it[1]) }
    val list: @Composable () -> Unit = { Column(Modifier.padding(top = 10.dp)) { for (p in parts) PartRow(p, area, key(p) in pending) { pick(p) } } }
    if (parts.any { it.center != null }) Pictured(
        above = { Text("Tap an object that has failed. The printer leaves it out and finishes the rest.", style = Type.Label) },
        gap = 18.dp,
        picture = {
            ObjectMap(area, parts, if (choosing || ui.asking != null) picked else emptyList(), nozzle, spoken(parts), { at, reach ->
                val near = Parts.at(left, at, reach)
                if (near.size == 1) pick(near[0]) else if (near.isNotEmpty()) { picked = near.map { it.name }; choosing = true }
            })
        },
    ) {
        Row(Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(28.dp)) { crosshair(center) }
            Text("Nozzle", style = Type.Small)
        }
        list()
    } else {
        Text("The slicer did not say where the objects are, so pick a failed one by its name. The printer leaves it out and finishes the rest.", style = Type.Label)
        list()
    }

    val near = left.filter { it.name in picked }
    if (choosing && near.isNotEmpty()) Sheet("Which one?", { choosing = false }, "Tap it here or in the list.") {
        val close = remember(near) { BedArea.around(near.flatMap { it.outline.ifEmpty { listOfNotNull(it.center) } }) }
        ObjectMap(close, parts, emptyList(), nozzle, "The same spot, enlarged.", { at, reach -> Parts.at(near, at, reach).firstOrNull()?.let(::pick) }, closeUp = true)
        Column { for (p in near) PartRow(p, area, false) { pick(p) } }
    }
}

private fun skip(ui: Ui, part: Part, area: BedArea) = Ask(
    "Skip number ${part.number}?",
    part.label + (part.center?.let { ", at the ${area.words(it)}" } ?: "") + ". The printer leaves it out from now on and finishes the rest. Once layers are missing, it cannot be continued.",
    "Skip it", danger = true, no = "Keep",
) { ui.act(key(part), { if (it.ok) ui.say("Number ${part.number} is left out from now on.") }) { ui.model.controls.exclude(part.name) } }

/** Without its last object Klipper would run through the rest of the file and print nothing. */
private fun cancel(ui: Ui, part: Part) = Ask(
    "Only number ${part.number} is left", "Skipping ${part.label} would leave nothing to print. Cancel the print instead? It cannot be continued later.", "Cancel print", danger = true, no = "Keep",
) { ui.act("cancel", { if (it.ok) ui.nav.show(Tab.Print) }) { ui.model.controls.cancel() } }

@Composable
private fun PartRow(part: Part, area: BedArea, waiting: Boolean, onClick: () -> Unit) {
    val state = if (part.skipped) "Skipped" else if (waiting) "Waiting for the printer" else if (part.current) "Printing now" else null
    ListRow(
        part.label, detail = listOfNotNull(part.center?.let { Format.sentence(area.words(it)) }, state).joinToString(" \u00B7 ").ifEmpty { null },
        onClick = if (part.skipped || waiting) null else onClick, leading = { Number(part.number, Look.of(part, false)) },
    )
}

/** The number in a small version of how the object looks on the map. */
@Composable
private fun Number(number: Int, look: Look) {
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    Box(
        Modifier.size(36.dp * scale).drawBehind {
            val edge = 2.dp.toPx()
            outline(Path().apply { addRoundRect(RoundRect(Rect(edge, edge, size.width - edge, size.height - edge), CornerRadius(9.dp.toPx()))) }, look)
        },
        contentAlignment = Alignment.Center,
    ) {
        Fixed {
            Text("$number", if (look == Look.Skipped) Modifier.background(Ink.Night).padding(horizontal = 2.dp) else Modifier, style = Type.Value.copy(fontSize = 15.sp * scale, lineHeight = 18.sp * scale), color = look.ink)
        }
    }
}

private fun spoken(parts: List<Part>): String {
    val now = parts.firstOrNull { it.current }
    val skipped = parts.count { it.skipped }
    return listOfNotNull(
        "Map of the bed from above with ${parts.size} ${if (parts.size == 1) "object" else "objects"}, front at the bottom.",
        now?.let { "The printer is working on number ${it.number}, ${it.label}." }, if (skipped > 0) "$skipped skipped." else null, "The list below has the same objects.",
    ).joinToString(" ")
}
