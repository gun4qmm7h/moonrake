package app.moonrake.ui.gcode

import android.animation.ValueAnimator
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.moonrake.core.bed.BedArea
import app.moonrake.core.gcode.Box as Room
import app.moonrake.core.gcode.Orbit
import app.moonrake.core.gcode.Toolpath
import app.moonrake.core.gcode.Tracker
import app.moonrake.core.model.Point
import app.moonrake.core.model.PrintState
import app.moonrake.core.model.Status
import app.moonrake.core.model.Toolhead
import app.moonrake.core.text.Format
import app.moonrake.ui.Tab
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Amount
import app.moonrake.ui.parts.LinkNotice
import app.moonrake.ui.parts.Loading
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.TextTap
import app.moonrake.ui.parts.WhileShown
import app.moonrake.ui.parts.isShort
import app.moonrake.ui.print.PrintViews
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.max

/** The path of a G-code file in 3D. While that file is being printed, it follows the nozzle. */
@Composable
fun GcodeScreen(ui: Ui) {
    val model = ui.model.gcode
    val state by ui.state()
    val shown by model.shown.collectAsStateWithLifecycle()
    DisposableEffect(model) { model.enter(); onDispose { model.leave() } }

    Screen(ui, "G-code", scroll = false) {
        PrintViews(ui)
        val print = state.status?.print
        // After a restart Klipper has forgotten its last file. What was on screen can stay.
        val file = model.picked ?: print?.filename?.ifEmpty { null } ?: shown?.file
        if (!state.online) return@Screen LinkNotice(ui, state)
        if (file == null) {
            return@Screen Notice("Nothing to show yet", "Pick a file and tap Preview, or start a print.", Glyphs.Gcode) {
                PillButton("Choose a file", { ui.nav.show(Tab.Files) }, Modifier.fillMaxWidth(), Pill.Primary)
            }
        }
        key(file, model.tries) { WhileShown { model.load(file) } }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Format.fileTitle(file), Modifier.weight(1f), style = Type.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (print?.state?.active == true && print.filename != file) TextTap("Show the print", { model.pick(null) })
        }
        when (val s = shown?.takeIf { it.file == file }) {
            null -> Loading("Loading")
            is Shown.Busy -> Loading((if (s.reading) "Reading" else "Loading") + s.part?.let { " ${Format.percent(it.toDouble())}" }.orEmpty())
            is Shown.Ask -> Notice("Load this file?", s.why, Glyphs.Gcode) { PillButton("Load", { model.agree(file) }, Modifier.fillMaxWidth(), Pill.Primary) }
            is Shown.Failed -> Notice("Cannot show this file", s.why, Glyphs.Warning, Ink.Amber) {
                PillButton("Try again", model::again, Modifier.fillMaxWidth(), icon = Glyphs.Refresh)
            }
            is Shown.Ready -> key(s) { Loaded(ui, s, state.status.takeIf { state.live }) }
        }
    }
}

@Composable
private fun ColumnScope.Loaded(ui: Ui, ready: Shown.Ready, status: Status?) {
    val model = ui.model.gcode
    val path = ready.path
    val printing = status != null && status.print.state.active && status.print.filename == ready.file
    // Klipper goes on with the file it has opened, even if another one has taken its place since.
    val other = printing && status.sd.size > 0 && status.sd.size != ready.size
    val live = printing && !other

    val tracker = remember(path) { Tracker(path) }
    var place by remember(path) { mutableDoubleStateOf(0.0) }
    var found by remember(path) { mutableStateOf(false) }
    var last by remember(path) { mutableStateOf<IntArray?>(null) }
    if (live) WhileShown {
        ui.model.state.collect { s ->
            val now = s.status?.takeIf { s.live && it.print.filename == ready.file && it.print.state.active } ?: return@collect
            val at = now.livePosition.takeIf { it.size >= 2 }
            val out = now.exclude.excluded.mapTo(HashSet()) { it.uppercase() }
            place = tracker.update(ui.model.now(), now.sd.position, at?.let { it[0] - now.move.origin.x }, at?.let { it[1] - now.move.origin.y }) { part -> part > 0 && path.names.getOrNull(part - 1) in out }
            found = tracker.found && now.print.state == PrintState.Printing
            last = leftOut(path, model.skips.all)
        }
    }

    // Null follows the print, or shows all of the file when there is none.
    var picked by rememberSaveable(ready.key) { mutableStateOf<Int?>(null) }
    var above by rememberSaveable { mutableStateOf(false) }
    val follows = live && picked == null
    val layer = picked?.coerceIn(path.layers.indices) ?: if (live) path.layerOf(place.toInt() + 1) else path.layers.lastIndex
    val shown = if (follows) place else path.lastOf(layer).toDouble()
    val ink = remember(path) { ink(path.color) }

    val picture: @Composable (Modifier) -> Unit = { modifier ->
        if (model.flat != null) {
            FlatView(path, layer, shown, model.rest, ink, modifier.semantics { contentDescription = "Layer ${layer + 1} from above" })
        } else {
            Space(ui, path, status?.toolhead ?: Toolhead(), above, ink, modifier) { view, bed, paint ->
                Scene(path, view, shown, if (picked == null) -1 else layer, follows, ValueAnimator.areAnimatorsEnabled(), follows && found, model.rest, last.takeIf { live }, bed, paint)
            }
        }
    }
    val controls: @Composable ColumnScope.() -> Unit = {
        val notes = listOfNotNull(
            model.flat?.let { "This phone cannot show it in 3D, so this is one layer from above. $it" },
            if (other) "The file has changed since this print began, so the print cannot be followed." else null,
            if (path.cut) "The file is too long for this phone. The end is missing." else null,
            if (path.tolerance > 0.02) "Simplified to ${Format.fixed(path.tolerance, 2)} mm, because the file is long." else null,
        )
        for (n in notes) Text(n, style = Type.Small)
        if (path.layers.size > 1) Amount(layer + 1, { picked = it - 1 }, 1..path.layers.size, "Layer") { "$it / ${path.layers.size}" }
        Text(
            "${Format.fixed(path.layers[layer].z.toDouble(), 2)} mm high" + if (follows) ", at the nozzle" else "", Modifier.align(Alignment.CenterHorizontally), style = Type.Small,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (live) Chip("Live", picked == null, Modifier.weight(1f)) { picked = if (picked == null) layer else null }
            else if (path.layers.size > 1) Chip("All", picked == null, Modifier.weight(1f)) { picked = if (picked == null) layer else null }
            Chip("To come", model.rest, Modifier.weight(1f)) { model.rest = it }
            if (model.flat == null) Chip("Top view", above, Modifier.weight(1f)) { above = it }
        }
    }
    if (isShort()) {
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            picture(Modifier.weight(1f).fillMaxSize())
            Column(Modifier.width(300.dp).verticalScroll(rememberScrollState()), content = controls)
        }
    } else {
        picture(Modifier.weight(1f).fillMaxWidth())
        Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = controls)
    }
}

/** The 3D picture with the fingers on it: one turns, two move and zoom, a double tap starts over. From above one finger moves. */
@Composable
private fun Space(ui: Ui, path: Toolpath, toolhead: Toolhead, above: Boolean, ink: Color, modifier: Modifier, scene: (Orbit, Room, Paint) -> Scene) {
    val box = path.box!!
    val bed = remember(path, toolhead.min, toolhead.max) {
        val a = BedArea.of(toolhead, listOf(Point(box.left.toDouble(), box.front.toDouble()), Point(box.right.toDouble(), box.back.toDouble())))
        Room(a.left.toFloat(), a.front.toFloat(), a.right.toFloat(), a.back.toFloat(), max(box.top, toolhead.max.getOrNull(2)?.toFloat() ?: 0f))
    }
    val paint = remember(ink) {
        fun rgb(c: Color) = c.toArgb() and 0xFFFFFF
        Paint(line = rgb(ink), lit = rgb(Color.White.copy(alpha = 0.55f).compositeOver(ink)), leftOut = 0x5C6473, grid = 0x3A4352, ground = rgb(Ink.Night), nozzle = 0xE0B04A)
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var view by remember(path, above) { mutableStateOf<Orbit?>(null) }
    LaunchedEffect(path, above, size) { if (view == null && size != IntSize.Zero) view = Orbit.around(box, size.width, size.height, above) }
    val room by rememberUpdatedState(bed)
    Box(
        modifier.clipToBounds().onSizeChanged { size = it }
            .semantics { contentDescription = "The print in 3D" }
            .pointerInput(path, above) { detectTapGestures(onDoubleTap = { view = null; view = Orbit.around(box, size.width, size.height, above) }) }
            .pointerInput(path, above) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var far = Offset.Zero
                    var moving = false
                    do {
                        val e = awaitPointerEvent()
                        val fingers = e.changes.count { it.pressed && it.previousPressed }
                        val by = e.calculatePan()
                        far += by
                        moving = moving || fingers > 1 || far.getDistance() > viewConfiguration.touchSlop
                        val v = view
                        if (moving && fingers > 0 && v != null) {
                            val (w, h) = size
                            view = if (fingers == 1 && !above) {
                                v.turn(by.x / density * 0.35, by.y / density * 0.35)
                            } else {
                                val at = e.calculateCentroid()
                                v.pan(by.x.toDouble(), by.y.toDouble(), w, h, room).zoom(e.calculateZoom().toDouble(), at.x.toDouble(), at.y.toDouble(), w, h, room)
                            }
                            e.changes.forEach { it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            },
    ) {
        view?.let { v ->
            val now = scene(v, bed, paint)
            AndroidView({ PathView(it) { why -> ui.model.gcode.flat = why } }, Modifier.fillMaxSize()) { it.show(now) }
        }
    }
}

/** A small switch: on or off. */
@Composable
private fun Chip(text: String, on: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) = Box(
    modifier.clip(RoundedCornerShape(24.dp)).background(if (on) Ink.Raised else Color.Transparent).toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp).padding(6.dp),
    contentAlignment = Alignment.Center,
) { Text(text, style = if (on) Type.Button else Type.Row, color = if (on) Ink.Text else Ink.Dim, maxLines = 1) }

/** The color of the filament, unless it would be lost on the dark ground. */
private fun ink(rgb: Int?): Color {
    val c = rgb?.let { Color(it or (0xFF shl 24)) }
    return if (c != null && (c.luminance() + 0.05f) / (Ink.Night.luminance() + 0.05f) >= 3f) c else Color(0xFFD9774B)
}

/** For each object the last move that was printed of it, see [Frame.last]. */
private fun leftOut(path: Toolpath, since: Map<String, Long>): IntArray? {
    if (since.isEmpty()) return null
    val last = IntArray(256) { Int.MAX_VALUE }
    path.names.forEachIndexed { i, name -> since[name]?.let { if (i < 255) last[i + 1] = if (it < 0) -1 else path.readUpTo(it) } }
    return last
}
