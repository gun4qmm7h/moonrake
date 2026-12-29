# Moonrake

A dark, quiet Android app for a 3D printer that runs Klipper. It talks to Moonraker directly, at home or through a VPN
such as Tailscale. No Google services, no account, no tracking: the app contacts your printer and nothing else.

<p>
<img src="screenshots/print_printing.png" width="200" alt="Print screen with the progress ring at 45 percent">
<img src="screenshots/move_unlocked.png" width="200" alt="Move screen, unlocked for a minute">
<img src="screenshots/level_results.png" width="200" alt="Bed leveling: which knobs to turn, which way and how far">
<img src="screenshots/files_list.png" width="200" alt="File list with previews">
</p>

## What it does

- **Print**: progress, time left, temperatures, fan, speed, flow, Z offset, pause, resume, cancel, with the live
  camera picture on top. A tap fills the screen with it, and its colors can be changed there. The ring turns
  amber from 80 percent on and green when the print is done.
- **Skip an object** that has failed, on a map of the bed, and let the rest finish.
- **Move**: jog, home, extrude and retract, load and unload filament, motors off. Movement has to be unlocked and locks itself
  again after a minute without a tap, or when you leave the screen.
- **Level the bed**: which knob to turn, which way and how far, then measure again until it is level enough.
- **Bed mesh**: a height map, and whether knobs can fix what it shows or only the mesh can.
- **G-code**, a swipe or a tap away from Print: the path of a file in 3D, layer by layer. During a print it follows the nozzle. Turn it with one finger, move and
  zoom with two, double tap to start over. Any file can be previewed from the file list.
- **Files, macros, console, history**: search, sort, previews, start, delete, macro parameters and favorites.
- **Alerts** when a print finishes, pauses, runs out of filament, fails or is cancelled, or when Klipper stops.

Anything that moves the printer or is hard to undo asks first. The emergency stop is on every screen and asks once as well.
The app never repeats a command by itself after the connection comes back, and shows no old values as if they were current.

**Time left** combines the slicer's estimate with the pace measured so far. The slicer counts more at the start, the measured
pace takes over by half time.

## Alerts and the background

Nothing runs while the printer is idle. When you open the app during a print, or start one with it, a small service follows
that print, shows its progress as a silent notification and stops itself when the print has ended. A lost connection alone
raises no alert. The app keeps trying and, if it missed the end, looks it up in the print history.

A print started from Mainsail or a slicer goes unnoticed until you open Moonrake once. If you want to be told anyway, turn on
**Look for prints started elsewhere** in the settings: Android then lets the app look about every 15 minutes, less often while
the phone sleeps. It is off by default.

## Leveling the bed

This needs a probe and a `[screws_tilt_adjust]` section in Klipper's config. The app runs `SCREWS_TILT_CALCULATE`, reads the
result and turns it into plain instructions.

- **Clockwise is meant as seen from above**, looking down on the bed. From underneath it looks the other way round. Klipper's
  documentation does not say so. It follows from how a knob under a sprung bed works, so the app also tells you whether
  each corner should go up or down.
- **Level enough** means every knob is within 0.05 mm of the reference knob: more than a probe's own scatter, and a quarter of
  a usual layer.
- The mesh is saved only if you ask for it, because saving restarts Klipper.

## Install

Moonrake needs Android 12 or later.

```
adb install moonrake-1.1.0.apk
```

On the first start, enter the printer's address, for example `192.168.1.20` or `printer.local`. For Tailscale, use the
printer's 100.x address or its full name (`printer.tail1234.ts.net`), not the short one: short names count as home addresses,
which the app does not try over mobile data in the background. Moonraker has to trust the phone's address (`trusted_clients`),
or you enter an API key.

## Build

You need JDK 21 and the Android SDK with platform 37.2 and build-tools 37.0.0. Point `ANDROID_HOME` at the SDK.

```
./gradlew :app:assembleRelease                              the app, in app/build/outputs/apk/release
./gradlew :core:test :app:testDebugUnitTest :app:lintRelease    tests, screenshots and lint
```

A release build is signed if `~/.moonrake-signing/signing.properties` exists, with `storeFile`, `storePassword`, `keyAlias` and
`keyPassword`. Keep a copy of that key: Android only installs updates that are signed with the same one. To have your printer's
address filled in on the first start, add `moonrake.address=192.168.1.20` to `local.properties`.

**Without a printer**, a simulated one is included. It prints, pauses, tilts its bed and moves nothing:

```
./gradlew :mock:run --args="--lan --printing"               then enter this computer's address and port 7126
```

| Module | Contents |
|---|---|
| `core` | Protocol, state, time estimates, alert decisions, leveling. Plain Kotlin, no Android. |
| `app` | Screens (Jetpack Compose), notifications, background work, settings |
| `mock` | The simulated printer, used by the tests |

[docs/UI.md](docs/UI.md) explains how a screen is built and tested.

## Permissions

| Permission | Why |
|---|---|
| Internet, local network | To reach the printer. Android 17 asks you about the local network. |
| Notifications | For alerts. Asked for when you turn them on. |
| Foreground service, connected device | To follow a running print, and only then. |
| Change network state | Android requires it for that kind of service. The app never changes a network. |
| Network state | To reconnect as soon as there is a network again. |
| Wake lock | To read a change at the printer while the phone sleeps. Held for a moment, never throughout. |
| Start after boot | Keeps the optional 15-minute check going after a restart. |

## Good to know

- Moonraker speaks plain HTTP, so the app does too. An API key can therefore be read by others on the same network. Through
  Tailscale the connection is encrypted. On the phone the key is stored encrypted and left out of backups.
- One printer at a time. English only.
- The G-code view loads the whole file from the printer and keeps the last three in the phone's cache. It asks first above 50 MB and
  on a metered connection, and refuses more than 300 MB. Very long files are simplified, and the screen says so.
- Filament alerts need a sensor that Klipper reads correctly.
- While Klipper heats up at the start of a print, it accepts no other command. Pause and cancel then take effect once it is
  hot. The emergency stop works at once.

## License

GPL-3.0-or-later, see [LICENSE](LICENSE). The [Figtree](https://github.com/erikdkennedy/figtree) typeface is under the SIL Open
Font License 1.1, see [its license](app/src/main/res/raw/figtree_ofl.txt).
