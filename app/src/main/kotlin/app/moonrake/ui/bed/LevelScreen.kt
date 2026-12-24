package app.moonrake.ui.bed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.moonrake.core.bed.BedArea
import app.moonrake.core.control.Act
import app.moonrake.core.level.KnobReading
import app.moonrake.core.level.Knobs
import app.moonrake.core.level.LevelFailure
import app.moonrake.core.level.LevelState
import app.moonrake.core.level.LevelStep
import app.moonrake.core.level.LevelText
import app.moonrake.core.level.Trend
import app.moonrake.core.level.TurnText
import app.moonrake.core.model.PrinterInfo
import app.moonrake.core.model.ScrewsConfig
import app.moonrake.core.model.Status
import app.moonrake.core.text.Format
import app.moonrake.ui.Page
import app.moonrake.ui.Ui
import app.moonrake.ui.parts.Ask
import app.moonrake.ui.parts.Choice
import app.moonrake.ui.parts.Hairline
import app.moonrake.ui.parts.ListRow
import app.moonrake.ui.parts.Live
import app.moonrake.ui.parts.Notice
import app.moonrake.ui.parts.Pill
import app.moonrake.ui.parts.PillButton
import app.moonrake.ui.parts.Screen
import app.moonrake.ui.parts.tapRow
import app.moonrake.ui.parts.ticking
import app.moonrake.ui.theme.Glyphs
import app.moonrake.ui.theme.Ink
import app.moonrake.ui.theme.Type
import kotlin.math.abs

/** What the user confirms before the first measurement. Kept while the page is open. */
@Stable
private class Prep {
    var clear by mutableStateOf(false)
    var clean by mutableStateOf(false)

    /** Degrees to warm the bed to first. 0 leaves it as it is. */
    var heat by mutableIntStateOf(0)
}

/** Guided leveling: which knobs to turn, which way and how far. The map stays in place from start to result. */
@Composable
fun LevelScreen(ui: Ui) {
    val state by ui.state()
    val level by ui.level()
    val prep = remember { Prep() }
    LaunchedEffect(Unit) { ui.model.guide.forgetOld() }
    KeepAwake(level.running || level.current != null)
    Screen(ui, "Level the bed", page = true) {
        Live(ui, state) { status, info ->
            val screws = info.screws
            val step = level.step
            when {
                screws == null -> NotConfigured(info)
                status.print.state.active -> Notice(
                    "Not during a print", "Measuring moves the nozzle across the whole bed. Come back once the print is over.", Glyphs.Level,
                )
                step is LevelStep.Failed -> Failure(step.failure, ui.model.controls.block(Act.LevelBed)) { ui.ask(measure(ui, level, status, screws, 0)) }
                else -> Pictured({ KnobMap(level, status, info, screws) }) {
                    when (step) {
                        is LevelStep.Heating -> Warming(ui, step.target)
                        LevelStep.Homing -> Progress("Homing", "The printer finds its position first. Keep your hands clear.")
                        is LevelStep.Probing -> Progress(
                            "Measuring", "The probe touches the bed next to every knob. Keep your hands clear. Klipper cannot break this off, so only the emergency stop ends it early.",
                        )
                        LevelStep.Results -> Results(ui, level, status, info, screws)
                        else -> Prepare(ui, prep, level, status, info, screws)
                    }
                }
            }
        }
    }
}

/** The question before every run. */
private fun measure(ui: Ui, level: LevelState, status: Status, screws: ScrewsConfig, heat: Int): Ask {
    val open = if (level.step == LevelStep.Results) level.open else emptyList()
    val text = listOfNotNull(
        if (open.isEmpty()) null else "Not ticked off yet: ${open.joinToString { it.name }}.",
        if (heat > 0) "The bed warms up to $heat\u00B0 first and stays on. That can take several minutes, then the printer starts by itself." else null,
        (if (status.toolhead.allHomed) "The probe" else "The printer homes, then the probe") + " touches the bed at ${screws.screws.size} points.",
        "Take tools and hands off the printer.",
    ).joinToString(" ")
    return Ask(if (level.step == LevelStep.Results) "Measure again?" else "Measure the bed?", text, "Start measuring") { ui.model.guide.measure(if (heat > 0) heat.toDouble() else null) }
}

// The map

@Composable
private fun KnobMap(level: LevelState, status: Status, info: PrinterInfo, screws: ScrewsConfig) {
    val spots = remember(screws, info) { screws.screws.associate { it.key to (Knobs.physical(it, info.probeOffset) ?: it.nozzle) } }
    val area = remember(spots, status.toolhead.min, status.toolhead.max) { BedArea.of(status.toolhead, spots.values.toList()) }
    val m = level.current
    val said = if (m == null) "Map of the bed with ${spots.size} knobs, seen from above, front at the bottom"
    else "Map of the bed, seen from above, front at the bottom. ${mm(m.spread)} between highest and lowest. The list below says what to do."
    BedMap(area, Modifier.clearAndSetSemantics { contentDescription = said }, front = if (m == null) "Front" else "Front, seen from above") {
        screws.screws.forEachIndexed { i, s ->
            val at = spots.getValue(s.key)
            val knob = m?.knobs?.firstOrNull { it.key == s.key }
            val step = level.step
            val look = when {
                knob != null -> KnobLook.Read(knob, s.key in level.turned)
                step !is LevelStep.Probing || i > step.done -> KnobLook.Waiting
                i == step.done -> KnobLook.Measuring
                else -> KnobLook.Measured
            }
            KnobMark(look, Modifier.at(at))
            if (knob?.isBase == true) {
                val away = KNOB / 2 + 8.dp
                Fixed { Text("Don\u2019t turn", Modifier.at(at, if (area.place(at).y > 0.5) -away else away), style = Type.Small) }
            }
        }
        // A knob in the middle of the bed needs the space itself.
        if (spots.values.none { area.words(it) == "center" }) Fixed { Middle(level, status) }
    }
}

@Composable
private fun Middle(level: LevelState, status: Status) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    val step = level.step
    val m = level.current
    when {
        m != null -> {
            Text(mm(m.spread), style = Type.Figure)
            Text(level.previous?.let { "was ${mm(it.spread)}" } ?: "highest to lowest", style = Type.Small)
        }
        step is LevelStep.Heating -> {
            Text(Format.degrees(status.bed?.temperature), style = Type.Figure)
            Text("of ${Format.degrees(step.target)}", style = Type.Small)
        }
        step is LevelStep.Probing -> {
            Text("${step.done} of ${step.total}", style = Type.Figure)
            Text("measured", style = Type.Small)
        }
        step == LevelStep.Homing -> Unit
        else -> Text("Seen from above", style = Type.Small)
    }
}

// Before

@Composable
private fun ColumnScope.Prepare(ui: Ui, prep: Prep, level: LevelState, status: Status, info: PrinterInfo, screws: ScrewsConfig) {
    val blocked = ui.model.controls.block(Act.LevelBed)
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        TickRow("The bed is clear", "Nothing on it, and the plate sits flat", prep.clear) { prep.clear = it }
        TickRow("The nozzle is clean", "A blob of plastic can scratch the bed or change the reading", prep.clean) { prep.clean = it }
        val warm = listOf(0, 60, 80, 100).filter { it <= (info.bedMax ?: 0.0) }
        if (info.hasBed && warm.size > 1) {
            Hairline(Modifier.padding(vertical = 8.dp))
            Text("Warm the bed first", Modifier.padding(top = 4.dp), style = Type.Row)
            val now = status.bed
            val target = now?.target ?: 0.0
            Text(
                if (target > 0) "It is set to ${Format.degrees(target)} and at ${Format.degrees(now?.temperature)} now."
                else "A bed changes shape as it warms up, so level it as hot as you print.",
                Modifier.padding(top = 2.dp, bottom = 6.dp), style = Type.Small,
            )
            Choice(warm, prep.heat, { prep.heat = it }, { if (it == 0) "No" else "$it\u00B0" }, Modifier.fillMaxWidth())
        }
    }
    val ready = prep.clear && prep.clean
    Action(blocked ?: if (ready) null else "Tick both first") {
        PillButton("Measure", { ui.ask(measure(ui, level, status, screws, prep.heat)) }, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Level, enabled = ready && blocked == null)
    }
}

/** The button at the bottom, with the reason under it when it cannot be used. */
@Composable
internal fun ColumnScope.Action(reason: String?, button: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.weight(1f))
    Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (reason != null) Text(reason, style = Type.Small, textAlign = TextAlign.Center)
        button()
    }
}

@Composable
private fun TickRow(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().tapRow(Modifier.toggleable(on, role = Role.Checkbox, onValueChange = change)).heightIn(min = 60.dp).padding(vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Tick(on)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = Type.Row)
        Text(detail, style = Type.Small)
    }
}

// While it runs

@Composable
private fun ColumnScope.Warming(ui: Ui, target: Double) {
    Progress("Warming the bed", "Measuring starts by itself at ${Format.degrees(target)}. Keep your hands clear.")
    Action(null) {
        PillButton("Stop heating", { ui.model.guide.stopHeating(); ui.act("bed") { ui.model.controls.heatBed(0.0) } }, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Progress(title: String, text: String) = Column(
    Modifier.fillMaxWidth().padding(top = 28.dp).semantics { liveRegion = LiveRegionMode.Polite },
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Text(title, Modifier.semantics { heading() }, style = Type.Heading, textAlign = TextAlign.Center)
    Text(text, Modifier.widthIn(max = 320.dp), style = Type.Label, textAlign = TextAlign.Center)
}

// After

@Composable
private fun ColumnScope.Results(ui: Ui, level: LevelState, status: Status, info: PrinterInfo, screws: ScrewsConfig) {
    val m = level.current ?: return
    val verdict = LevelText.verdict(level) ?: return
    val done = level.trend == Trend.LevelEnough
    val bad = level.trend == Trend.Worse || level.trend == Trend.WrongWay
    Column(Modifier.fillMaxWidth().padding(top = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (done) Icon(Glyphs.Check, null, Modifier.size(26.dp), tint = Ink.Green)
            if (bad) Icon(Glyphs.Warning, null, Modifier.size(26.dp), tint = Ink.Amber)
            Text(verdict.title, Modifier.semantics { heading() }, style = Type.Heading)
        }
        Text(verdict.text, style = Type.Label)
    }
    // Above the knobs, because a direction read from the wrong side makes the bed worse.
    if (!done) Text(LevelText.VIEWPOINT, Modifier.padding(top = 12.dp), style = Type.Small)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        for (k in m.ordered) KnobRow(k, k.key in level.turned) { ui.model.guide.toggle(k.key) }
    }
    Hairline(Modifier.padding(top = 8.dp, bottom = 12.dp))
    val minutes = ((ticking(ui, 5_000) - m.takenAt) / 60_000).coerceAtLeast(0)
    Text(if (minutes == 0L) "Measured just now." else "Measured $minutes min ago.", style = Type.Small)
    if (done && level.previous != null) {
        if (info.hasMesh) ListRow(
            "Measure a new mesh", Modifier.padding(top = 8.dp), "The bed has moved, so the old mesh no longer fits", Glyphs.Mesh, onClick = { ui.nav.open(Page.Bed) },
            trailing = { Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Ink.Dim) },
        )
        Text("Watch the next first layer. Leveling can shift it, and the Z offset on the Print tab puts that right.", Modifier.padding(top = 8.dp), style = Type.Small)
    }
    val blocked = ui.model.controls.block(Act.LevelBed)
    val again = { ui.ask(measure(ui, level, status, screws, 0)) }
    Action(blocked) {
        if (done) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Done", ui.nav::back, Modifier.weight(1f), Pill.Primary, Glyphs.Check)
            PillButton("Measure again", again, Modifier.weight(1f), enabled = blocked == null)
        } else PillButton("Measure again", again, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Refresh, enabled = blocked == null)
    }
}

/** One knob in words, with the exact values. Only those that need turning can be ticked. */
@Composable
private fun KnobRow(knob: KnobReading, turned: Boolean, toggle: () -> Unit) {
    val idle = knob.isBase || knob.levelEnough
    val tap = if (idle) Modifier else Modifier.tapRow(Modifier.toggleable(turned, role = Role.Checkbox) { toggle() })
    Row(
        Modifier.fillMaxWidth().then(tap).semantics(mergeDescendants = true) {}.heightIn(min = 60.dp).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            when {
                knob.isBase -> Icon(Glyphs.Lock, null, Modifier.size(24.dp), tint = Ink.Dim)
                knob.levelEnough -> Icon(Glyphs.Check, null, Modifier.size(24.dp), tint = Ink.Green)
                else -> Tick(turned)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(TurnText.line(knob), style = Type.Row, color = if (idle || turned) Ink.Dim else Ink.Text)
            when {
                knob.isBase -> Text("The reference that the others are matched to", style = Type.Small)
                knob.levelEnough -> Text(offset(knob) + ", which is level enough", style = Type.Small)
                else -> {
                    Text(TurnText.effect(knob.raise), style = Type.Small)
                    Text(TurnText.exact(knob.turns), style = Type.Small)
                }
            }
        }
    }
}

private fun offset(k: KnobReading): String = mm(abs(k.raise)) + if (abs(k.raise) < 0.005) " off" else if (k.raise > 0) " too low" else " too high"

private fun mm(v: Double) = Format.fixed(v, 2) + " mm"

// When it does not work

@Composable
private fun ColumnScope.Failure(f: LevelFailure, blocked: String?, retry: () -> Unit) = Notice(f.title, f.advice, Glyphs.Warning, Ink.Amber) {
    if (f.detail != null) Said(f.detail.orEmpty())
    PillButton("Try again", retry, Modifier.fillMaxWidth(), Pill.Primary, Glyphs.Refresh, enabled = blocked == null)
    if (blocked != null) Text(blocked, Modifier.fillMaxWidth(), style = Type.Small, textAlign = TextAlign.Center)
}

/** Klipper's own words, for searching the web. */
@Composable
internal fun Said(message: String) = Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Klipper says", style = Type.Small)
    Text(message, style = Type.Mono, textAlign = TextAlign.Center)
}

@Composable
private fun ColumnScope.NotConfigured(info: PrinterInfo) = Notice(
    "No knob positions configured",
    (if (info.probe == null) "This guide needs a bed probe such as a BLTouch, which the printer\u2019s config does not have. With one, add" else "Klipper has to know where the knobs are. Add") +
        " a section like this to the config, with the nozzle positions that put the probe right above each knob. The numbers are only an example.",
    Glyphs.Level,
) {
    Text(EXAMPLE, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.Surface).padding(16.dp), style = Type.Mono)
    Text("The first knob is the reference. Restart Klipper afterwards.", style = Type.Small)
}

private val EXAMPLE = """
[screws_tilt_adjust]
screw1: 73, 38
screw1_name: front left
screw2: 235, 38
screw2_name: front right
screw3: 235, 208
screw3_name: back right
screw4: 73, 208
screw4_name: back left
screw_thread: CW-M4
""".trim()
