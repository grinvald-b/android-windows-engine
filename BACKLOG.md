# Engineering backlog and compatibility matrix

Kept by Claude. Ranked by: apps affected, severity, confidence in the root cause, effort, risk of regression. CRITICAL and HIGH findings of `QA_LOG.md` come first. Changed when a measurement changes it.

## Compatibility matrix

Table of 300 apps, commit [53cbf10a](https://github.com/grinvald-b/android-windows-engine/commit/53cbf10af612e8fe654397fc9fcc368ff13d54a6), 2026-12-31 (before it [8fe2a095](https://github.com/grinvald-b/android-windows-engine/commit/8fe2a0959e2569ab8540dc36c412190a889f990e)). One of its 20 machines stopped at a picture that was cut off, a fault of the test that is repaired since (d1169ef): 285 apps were tested, and the 15 others count as not tested, not as good. Apps that fail by a fault of their own are counted as failures here too.

| Level | What was measured | Result |
|---|---|---|
| Installation | installed from its APK | 300 of 300 |
| Launch | its own first screen came | 280 of 282 (3 more have no screen of their own) |
| Rendering and interaction | used 20 s by a program, opened again, no crash and no empty screen | 235 of 285 work (82 %; 230 the time before), 41 more have to be looked at by a person, 6 fail (none the second time that it is opened; 2 the time before) |
| Full use of a real task | steps written for that app, with a result that is checked | 38 apps in `tests/use_apps.txt`, each opened twice. The last time that all were run, 35 passed as a whole ([64fcb3eb](https://github.com/grinvald-b/android-windows-engine/commit/64fcb3eb96292535c69dea28050d91b1a53573ce/checks)); in the three others (file manager, notes, gallery) the steps of the test were wrong, and are corrected and not yet run again. 19 lines of phone roles in `tests/roles_apps.txt` |
| Authentication | a real account | NOT verified: needs the user. Only up to the sign-in or registration page |
| Sustained operation | 3 minutes in each of the 300 apps, used by a program, with their memory ([f3d54a25](https://github.com/grinvald-b/android-windows-engine/commit/f3d54a250ad2fc94641d41da4f42ba40e4adb104/checks)) | 280 without any fault. Of the other 20: 5 stood still at a link to mail (QA-180, repaired since), 4 have no screen of their own, the others are being told apart. Many hours in one app: job `long` only |

The number to raise is "works" plus a real verdict for the 41, not the launches.

## Ranked work

| # | Item | Apps | Severity | Confidence in the cause | Effort | Risk |
|---|---|---|---|---|---|---|
| 1 | QA-205: a password manager fills other apps | KeePassDX, Bitwarden and everything where one signs in | HIGH | asking, keeping, offering and the border between apps are measured; the touch on the offer fills nothing yet | being measured | medium |
| 2 | QA-211: the program of Syncthing falls (SIGSEGV) when it begins to serve | Syncthing, perhaps other programs in Go with C | HIGH | seen; the place comes with the next run | unknown | medium |
| 3 | QA-210: buttons of apps in the quick panel | 3 of 300 ask, many bring one | MEDIUM | known gap | written, being measured | low |
| 4 | More real tasks: VLC, DuckDuckGo, Mastodon, two shopping lists, CineLog, Seafile, Syncthing | - | - | - | being scouted | none |
| 5 | The table again with the repaired test | 15 not tested | - | - | none | none |
| 6 | QA-051, QA-031, QA-069, QA-047: rare, not reproduced in thousands of runs | seen once or twice each | HIGH | QA-031 perhaps QA-168 | large | - |
| 7 | Passkeys (Credential Manager) by Windows Hello; Bluetooth for apps, NFC, sensors, recording the screen | sign-in without passwords; few others | MEDIUM | known gaps | large | medium |
| 8 | QA-059 (XRCB) and QA-181 (Pixel Wheels: 18 to 27 MB are lost each time it is opened again) | 2 | fault of the app, proven in Google's emulator | high | none | - |

Done since the last version: QA-196 (dragging, also from Windows), QA-198 (small window), QA-195 and QA-200 (rights to the calendar, reminders), QA-201 (devices in the network), QA-202 (a browser asks to be the one for links), QA-203 (broadcasts in turns), QA-204 (the kind of a file of another app). Before them: QA-191 (contacts and calendars for all apps, with their two apps), QA-197 (download service), QA-199 (one time of a repeating event), QA-187 (Enter and the letters of the keyboard), QA-188 (administrators of the device), QA-190 (watched folders), QA-192 (new files), QA-193 (clipboard), QA-194 (media controls), QA-184, QA-185 and QA-186 (an app at rest takes 0.9 GB of what Windows can promise and no more 2), QA-180 (links to mail), QA-182 (the sounds of Android and their choice), QA-183 (certificates without a window), the AppIntro introductions in Hebrew were a fault of the test and not of the engine (QA-178: it pressed beside a button that is turned around), QA-163 (libraries are a part of the version), QA-168 and QA-073 (Go), QA-176 (wallpapers in the table), QA-177 (busy apps ended as if they hung: GymMane, rknhardering).

## The 49 "look at it", looked at by their pictures

No fault of the engine was seen in 45: they wait at an introduction, a permission, a sign-in or an agreement that the test may not press. The others: three AppIntro apps (item 1) and GymMane (QA-177). NewPipe is refused by YouTube from the addresses of the cloud, which says nothing of an ordinary computer. A picture shows only the first screens: this is not a verdict on their full use.

## Failures whose cause is in the app or its server

By the trace: `nextpush`, `projectlaogai` (certificate of its server), `duetto` (takes any text for a host name), `vinylmusicplayer` (random choice from an empty list), `forkyzscanner` (its own build removed a field), `logos` (its manifest lacks the version of Google's services). Proven in Google's emulator: `im.fdx.v2ex` (a colour that its build lacks, on the page of a person with a site), `com.agateau.tinywheels.android` (its memory), `xrcbapp`, `datastopwatch` (the same line with the same steps). `flashlighttiramisu` ends in both without a flash, but at another line.

## The "look at it" of the table, compared with a phone

The 43 of the table of 8fe2a095 were touched in the same way in Google's own emulator (Android 16). Where ours failed the emulator failed too, at the same line. Many showed few screens there too, because they have only one or wait for an account. Three whose screens are pages (1toX, Udderance, What Color Is This) and Mindustry were looked at by their pictures of 53cbf10a: menus, dialogs, the game and the camera are there, and Mindustry closed because its own button "Quit" was pressed. Without a verdict, since the emulator showed no screen of them either: `sshborg`, `schulrechner`, `picocrypt`, `wikisayit`.
