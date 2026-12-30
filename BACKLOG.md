# Engineering backlog and compatibility matrix

Kept by Claude. Ranked by: apps affected, severity, confidence in the root cause, effort, risk of regression. CRITICAL and HIGH findings of `QA_LOG.md` come first. Changed when a measurement changes it.

## Compatibility matrix

Table of 300 apps, commit [119aa982](https://github.com/grinvald-b/android-windows-engine/commit/119aa982ef9ed420e400e6a7532c61df9fdc9a28), 2026-12-30. Apps that fail by a fault of their own are counted as failures here too.

| Level | What was measured | Result |
|---|---|---|
| Installation | installed from its APK | 300 of 300 |
| Launch | its own first screen came | 293 of 297 (3 have no screen of their own) |
| Rendering and interaction | used 20 s by a program, opened again, no crash and no empty screen | 234 work, 49 more have to be looked at by a person, 10 fail after they opened |
| Full use of a real task | steps written for that app, with a result that is checked | 17 apps in `tests/use_apps.txt`, 19 in new phone roles in `tests/roles_apps.txt` |
| Authentication | a real account | NOT verified: needs the user. Only up to the sign-in or registration page |
| Sustained operation | many hours in one app | NOT measured for the 300; the job `long` runs a few apps for long |

The number to raise is "works" plus a real verdict for the 49, not the 293.

## Ranked work

| # | Item | Apps | Severity | Confidence in the cause | Effort | Risk |
|---|---|---|---|---|---|---|
| 1 | QA-168, QA-073: memory of a small Go stack is written over (XrayFA crashed in 2 of the last 2 tables) | every app with a library in Go | HIGH | medium, being measured | medium | medium |
| 2 | A verdict for the 49 "look at it": which are faults of the engine | up to 49 | unknown | - | medium | none |
| 3 | `com.notcvnt.rknhardering` ends with code 1 after a network check | 1, perhaps more that keep the main thread busy | MEDIUM | low | small | low |
| 4 | QA-176: an app that is the wallpaper looks like a hang | 2 (matrixrain, pixellwp) | LOW | high, fixed in 94ed5e76, being verified | done | low |
| 5 | QA-163: a library that cannot be deleted after an installation | seen once | HIGH | none | medium | low |
| 6 | QA-051, QA-031, QA-069: rare, not reproduced in thousands of runs | seen once or twice each | HIGH | none | large | - |
| 7 | QA-059: XRCB | 1 | fault of the app, proven in Google's emulator | high | none | - |

## Failures whose cause is in the app or its server, by the trace

`nextpush`, `xrcbapp` (proven in the emulator), `projectlaogai` (certificate of its server), `duetto` (takes any text for a host name), `vinylmusicplayer` (random choice from an empty list), `forkyzscanner` (its own build removed a field). Not yet proven in the emulator, so still open: `datastopwatch`, `logos`, `flashlighttiramisu`.
