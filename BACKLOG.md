# Engineering backlog and compatibility matrix

Kept by Claude. Ranked by: apps affected, severity, confidence in the root cause, effort, risk of regression. CRITICAL and HIGH findings of `QA_LOG.md` come first. Changed when a measurement changes it.

## Compatibility matrix

Table of 300 apps, commit [cd40fd5a](https://github.com/grinvald-b/android-windows-engine/commit/cd40fd5a3287faf0edc9c7da3abb9b837f164d19), 2026-12-30. Apps that fail by a fault of their own are counted as failures here too.

| Level | What was measured | Result |
|---|---|---|
| Installation | installed from its APK | 300 of 300 |
| Launch | its own first screen came | 293 of 296 (4 have no screen of their own) |
| Rendering and interaction | used 20 s by a program, opened again, no crash and no empty screen | 242 work, 43 more have to be looked at by a person, 8 fail after they opened |
| Full use of a real task | steps written for that app, with a result that is checked | 17 apps in `tests/use_apps.txt`, 19 in new phone roles in `tests/roles_apps.txt` |
| Authentication | a real account | NOT verified: needs the user. Only up to the sign-in or registration page |
| Sustained operation | 3 minutes in each of the 300 apps, used by a program, with their memory ([f3d54a25](https://github.com/grinvald-b/android-windows-engine/commit/f3d54a250ad2fc94641d41da4f42ba40e4adb104/checks)) | 280 without any fault. Of the other 20: 5 stood still at a link to mail (QA-180, repaired since), 4 have no screen of their own, the others are being told apart. Many hours in one app: job `long` only |

The number to raise is "works" plus a real verdict for the 43, not the launches.

## Ranked work

| # | Item | Apps | Severity | Confidence in the cause | Effort | Risk |
|---|---|---|---|---|---|---|
| 1 | QA-184: private mappings of Android's files were copies; what is left are pages of the web whose private memory grows (2 apps measured) | every app a little; apps of the web much | HIGH | read in the code; the rest is being measured | small, written | medium: the memory layer |
| 2 | QA-051, QA-031, QA-069, QA-047: rare, not reproduced in thousands of runs | seen once or twice each | HIGH | QA-031 perhaps QA-168 | large | - |
| 3 | Device administrators (a keyboard asks for it), Bluetooth for apps, NFC, sensors | few | MEDIUM | known gaps | large | medium |
| 4 | QA-059 (XRCB) and QA-181 (Pixel Wheels: 18 to 27 MB are lost each time it is opened again) | 2 | fault of the app, proven in Google's emulator | high | none | - |

Done since the last version: QA-180 (links to mail), QA-182 (the sounds of Android and their choice), QA-183 (certificates without a window), the AppIntro introductions in Hebrew were a fault of the test and not of the engine (QA-178: it pressed beside a button that is turned around), QA-163 (libraries are a part of the version), QA-168 and QA-073 (Go), QA-176 (wallpapers in the table), QA-177 (busy apps ended as if they hung: GymMane, rknhardering).

## The 49 "look at it", looked at by their pictures

No fault of the engine was seen in 45: they wait at an introduction, a permission, a sign-in or an agreement that the test may not press. The others: three AppIntro apps (item 1) and GymMane (QA-177). NewPipe is refused by YouTube from the addresses of the cloud, which says nothing of an ordinary computer. A picture shows only the first screens: this is not a verdict on their full use.

## Failures whose cause is in the app or its server

By the trace: `nextpush`, `projectlaogai` (certificate of its server), `duetto` (takes any text for a host name), `vinylmusicplayer` (random choice from an empty list), `forkyzscanner` (its own build removed a field), `logos` (its manifest lacks the version of Google's services). Proven in Google's emulator: `im.fdx.v2ex` (a colour that its build lacks, on the page of a person with a site), `com.agateau.tinywheels.android` (its memory), `xrcbapp`, `datastopwatch` (the same line with the same steps). `flashlighttiramisu` ends in both without a flash, but at another line.
