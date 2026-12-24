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
model next to it (`FilesModel`, `ConsoleModel`, `HistoryModel`), created in `AppModel` and living as long as the app.
For reading: `ui.model.session.call("server.files.list", params)` in `ui.model.scope`; it throws `RpcException`.

**Actions** go through `Controls`, never through G-code written in a screen.

```kotlin
val blocked = ui.model.controls.block(Act.Home)            // null, or why not, in words to show
val pending by ui.pending()
PillButton("Home", { ui.ask(Asks.home(ui)) }, enabled = blocked == null, busy = "home" in pending)

ui.act("home") { ui.model.controls.home() }                // one at a time per key; shows the reason if it fails
ui.act(null) { ui.model.controls.jog('x', 10.0) }          // every tap counts
```

**Confirming.** `ui.ask(Ask(title, text, yes, danger) { ... })`. Needed before homing, unlocking movement, starting, cancelling,
deleting, calibrating, saving the config, skipping an object and restarting. The button names the action.

**Going places.** `ui.nav.open(Page.Level)`, `ui.nav.show(Tab.Print)`, `ui.nav.back()`. For a panel, keep a local state and
show `Sheet(title, onClose) { ... }`.

**Shared parts** (`ui/parts`): `PillButton`, `RoundTap`, `IconTap`, `TextTap`, `FigureBand` + `Figure`, `ValueCell`, `ListRow`,
`ToggleRow`, `FactRow`, `GroupTitle`, `Hairline`, `Field`, `Choice`, `Amount`, `Notice`, `ticking(ui)` for countdowns.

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
Shoot each main state once, plus one at `fontScale = 1.6f`. Prefix the names with the screen.

```
source ~/android-toolchain/env.sh
flock ~/moonrake-work/gradle.lock ./gradlew -q :app:testDebugUnitTest --tests 'app.moonrake.MoveTest'
```

One Gradle run at a time on this machine, always through that lock and without extra JVM options, so everyone shares one daemon.
Run only your own test classes. Commit screenshots once, with your last commit.

# Who owns what

| Owner | Files |
|---|---|
| bed | `ui/move`, `ui/bed`, `ui/skip` |
| library | `ui/files`, `ui/macros`, `ui/console`, `ui/history` |
| lead | everything else, including `ui/parts`, `ui/theme`, `ui/Root.kt` |

Adding an icon to `Glyphs` is fine for anyone. For other changes to shared files, make a small separate commit and say so in its
message.

# Changes to shared parts

Newest first. Rebase onto `main` if you need one.

- `UiTest`: `type(text)` for the text field on screen, `deny(Access.…)`, `asked` and `answer(yes)` for Android's permission
  questions, `start(first = true)` for a fresh install. Screenshots no longer show the highlight of the last tap.
- `isShort()` tells that the phone lies on its side; `Screen` and the tab bar then use less space.
- `PillButton(inset = …)` for narrow buttons. Without access to the local network, `LinkNotice` explains that and offers to allow it.
- Memory: the daemon's size is set in `~/.gradle/gradle.properties` on this machine, for all worktrees alike.
- `Asks.startPrint`: the button that goes ahead now says "Start" instead of "Print", which was also the name of a tab.
- `UiTest.shows`, `see`, `gone` and `text` also match what a screen reader says (content descriptions).
- `UiTest.start` marks the one-time alerts offer as answered, so it does not cover the screen.
