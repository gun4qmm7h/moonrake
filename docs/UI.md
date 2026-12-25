# Building a screen

Look: `design/moonrake-eclipse-ring.html`. Near-black, thin type, hairlines, no cards. Colors come from `Ink`, text styles
from `Type`, icons from `Glyphs` (24 grid, 1.5 stroke, no fills; add missing ones there). One `Pill.Primary` button per screen at
most. Never rely on color alone. Touch targets are at least 48 dp. US spelling.

**A screen** is one composable that takes a `Ui`, wrapped in `Screen(...)`, which draws the title and the emergency stop.

```kotlin
@Composable
fun MoveScreen(ui: Ui) {
    val state by ui.state()                     // SessionState, about four updates a second
    Screen(ui, "Move") {                        // page = true for a back arrow, scroll = false for lists
        Live(ui, state) { status, info ->       // only while the values are current, otherwise it explains what is wrong
            ...
        }
    }
}
```

**State.** `ui.state()`, `ui.settings()`, `ui.lock()`, `ui.level()`, `ui.pending()`. Limits and features come from `info`
(`PrinterInfo`): hide what the printer does not have and never hard-code its limits. Show values from the printer only inside
`Live`. Files, history and the console need `state.online` only. Data that should survive leaving the screen belongs in a
model next to it (`FilesModel`, `ConsoleModel`, `HistoryModel`, `GcodeModel`), created in `AppModel` and living as long as the app.
For reading: `ui.model.session.call("server.files.list", params)` in `ui.model.scope`; it throws `RpcException`.

**Mistakes in the app** must not end it. Read answers inside `session.faults.reading("read the ...") { ... }`, which turns a failure
to do so into an `RpcException` that the screen shows, and use `sparing` where something can take the place of what failed.
Whatever else goes wrong in `ui.model.scope` is shown at the bottom of the screen. Patterns are written out as `Regex("...")`,
with a backslash before every literal brace and bracket: Android's engine is stricter than the one that runs the tests, and
`PatternsTest` reads them all.

**Actions** go through `Controls`, never through G-code written in a screen.

```kotlin
val blocked = ui.model.controls.block(Act.Home)            // null, or why not, in words to show
val pending by ui.pending()
PillButton("Home", { ui.ask(Asks.home(ui)) }, enabled = blocked == null, busy = "home" in pending)

ui.act("home") { ui.model.controls.home() }                // one at a time per key; shows the reason if it fails
ui.act(null) { ui.model.controls.jog('x', 10.0) }          // every tap counts
```

An action with several steps has to ask Klipper again before each later one (`Controls.refuseIfPrinting`): status reports are up
to a quarter of a second old, and a print that waited for the first step begins the moment it is over.

**Confirming.** `ui.ask(Ask(title, text, yes, danger) { ... })`. Needed before homing, unlocking movement, starting, cancelling,
deleting, calibrating, saving the config, skipping an object and restarting. The button names the action.

**Going places.** `ui.nav.open(Page.Level)`, `ui.nav.show(Tab.Print)`, `ui.nav.back()`. For a panel, keep a local state and
show `Sheet(title, onClose) { ... }`.

**The G-code view** (`ui/gcode`) is `Tab.Gcode`, but has no button in the bar: `PrintViews` and a swipe (`PrintPager` in `Root.kt`) switch between it and `Tab.Print`. `GcodeModel` loads and reads a file, `Tracker` (in `core`) finds the nozzle on its path, `PathView`
draws a `Scene` on a thread of its own with `Painter`. If OpenGL fails, `FlatView` takes over. `PainterTest` draws in 3D on this machine;
in `UiTest` there is no graphics chip, so set `model.gcode.flat`. `printer.give(path, Slicer().slice(...))` puts real G-code on the mock.

**Shared parts** (`ui/parts`)

- Buttons: `PillButton`, `RoundTap`, `IconTap`, `TextTap`
- Rows: `ListRow`, `ToggleRow`, `FactRow`, `FigureBand` + `Figure`, `ValueCell`, `GroupTitle`, `Hairline`. For a row of your own,
  `Modifier.tapRow(Modifier.clickable { ... })` gives it the same highlight.
- Input: `Field`, `Choice`, `Amount`
- Messages: `Notice`, `Loading`, `Trouble`, `Spinner`
- `WhileShown { ... }` runs something as long as the screen is showing, `ticking(ui)` counts down, `isShort()` tells that the phone
  lies on its side.

# Testing it

Extend `UiTest`. It runs the real app at Pixel 8 size against the mock printer and cannot reach any other machine.

```kotlin
class MoveTest : UiTest() {
    @Test fun `homing asks first`() {
        start(Tab.Move)                         // or start(page = Page.Level); set up printer.* before this
        tap("Home all"); see("Home all axes?"); nothingSent()
        tap("Home"); untilSent("G28")
        shoot("move_locked")                    // screenshots/move_locked.png: open it and look
    }
}
```

`printer` plays every situation: `printing(file, 0.45)`, `pauseNow()`, `failNow()`, `shutdown()`, `tilt()`, `turnKnob()`,
`setMesh()`, `failProbeIn`, `files`, `history`; `mock.down()` and `mock.up()` cut the connection. Extend the mock where it lacks something.
`printing()` puts a print there at once. A start from another client goes through `printer.script("SDCARD_PRINT_FILE ...")`, which
waits its turn behind whatever is running, as in Klipper.

Shoot each main state once, plus one at `fontScale = 1.6f`. Prefix the names with the screen.

```
./gradlew :app:testDebugUnitTest --tests 'app.moonrake.MoveTest'
```

More of `UiTest`: `type(text)` fills the text field on screen. `deny(Access.…)`, `asked` and `answer(yes)` play Android's permission
questions. `start(first = true)` is a fresh install. `see`, `gone` and `text` also match what a screen reader says.
