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
| 1 | Introductions of the AppIntro library: `Next` does nothing in Hebrew. Google's emulator goes on (Markor), so it is a fault of the engine | 3 of the 300 (markor, fulguris, superfreeze) | HIGH | being measured | small | low |
| 2 | Next table of 300 with QA-168, QA-176 and QA-177 in | all | - | - | none | none |
| 3 | QA-163: a library that cannot be deleted after an installation | seen once | HIGH | one guess was disproved | medium | low |
| 4 | QA-051, QA-031, QA-069, QA-047: rare, not reproduced in thousands of runs | seen once or twice each | HIGH | QA-031 perhaps QA-168 | large | - |
| 5 | Device administrators (a keyboard asks for it), Bluetooth for apps, NFC, sensors | few | MEDIUM | known gaps | large | medium |
| 6 | QA-059: XRCB | 1 | fault of the app, proven in Google's emulator | high | none | - |

Done since the last version: QA-168 and QA-073 (Go), QA-176 (wallpapers in the table), QA-177 (busy apps ended as if they hung: GymMane, rknhardering).

## The 49 "look at it", looked at by their pictures

No fault of the engine was seen in 45: they wait at an introduction, a permission, a sign-in or an agreement that the test may not press. The others: three AppIntro apps (item 1) and GymMane (QA-177). NewPipe is refused by YouTube from the addresses of the cloud, which says nothing of an ordinary computer. A picture shows only the first screens: this is not a verdict on their full use.

## Failures whose cause is in the app or its server

By the trace: `nextpush`, `projectlaogai` (certificate of its server), `duetto` (takes any text for a host name), `vinylmusicplayer` (random choice from an empty list), `forkyzscanner` (its own build removed a field), `logos` (its manifest lacks the version of Google's services). Proven in Google's emulator: `xrcbapp`, `datastopwatch` (the same line with the same steps). `flashlighttiramisu` ends in both without a flash, but at another line.
