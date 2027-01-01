# Codex handoff · 4 Jan 2027

Branch `codex-temp-fixes` · base `e59743e559ba230a838e813b6bd7094ab57b9151` (table, includes runtime-check `580271ae`).
[Baseline](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882334610/job/163724464598) · 300 tested, 235 basic passes, 43 review, 20 failures, 2 without UI. Compare the same 235 package IDs once at batch end.

## Start here
- QA-215 blocked in GC unwind (d1201297). Keep separate from legacy clock faults (6290ce95).
- QA-216 mock reconnect verified through ID 7 (8225ec65, ec97f2e9). No live FCM claim. QA-209 tile grant and unrelated denial verified (45f670ff).
- 63 exceptions grouped in 941330a8. VolumeLockr and Athena reopened after 456231f8 and 1a4bbee7. Last two broad runs reached 232/235 each with variable review IDs. SMS import still times out.
- Channel and group removal PASS 53032731613. Current work and pending IDs are at the end under `Next`.

## Commits
### 5b729145 · docs: initialize temporary fixes handoff
- **Problem / Root Cause** Temporary work needs a single handoff.
- **Files Modified** `CODEX_HANDOFF.md`
- **Risk / Regression Notes** Docs only. No source or test changes.
- **Status** Ready to merge

### d1201297 · docs: isolate QA-215 Go blocker [skip ci]
- **Problem / Root Cause** 580271ae adds 18,000 concurrent recovered faults absent in 3a6af195. Windows [original](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882111305/job/163714027142) and [rerun](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882111305/job/163749263732) both fail 5 cases before caught. GC unwinder reports unexpected return PC. Cause unproven.
- **Files Modified** `CODEX_HANDOFF.md`
- **Risk / Regression Notes** Monday: compare identical tests/go/main.go on earlier runtime, trace signal 23 vs fault/stack restore. No ABI change or test relaxation.
- **Status** Blocked - architectural

### 0c44f576 · ci: scope temporary branch to push or permission checks [skip ci]
- **Problem / Root Cause** Default CI runs unrelated suites on every test edit.
- **Files Modified**  .github/workflows/app.yml, .github/workflows/runtime.yml
- **Risk / Regression Notes** Temporary only. Restore both before handoff.
- **Status** Needs Claude review

### ff1e034b · fix(test): parse grouped MCS acknowledgements on reconnect (QA-216)
- **Problem / Root Cause** Mock treated pipe-joined field 10 as one ID, replaying acknowledged messages.
- **Files Modified** tests/fake_push.py
- **Risk / Regression Notes** Windows push pending. Require 1,2,3,5 exactly and no resend. Production untouched.
- **Status** Needs Claude review

### 66ab3d79 · ci(triage): read pinned Windows reports without publishing
- **Problem / Root Cause** Recover per-package evidence for 52882334610.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary read-only job. Restore after comparison.
- **Status** Needs Claude review

### 8633aec9 · ci(permissions): isolate rights fixture from alarm and clock jobs [skip ci]
- **Problem / Root Cause** Run rights with its seed cases independently of push.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selection only. Restore original workflow.
- **Status** Needs Claude review

### 4b8d1208 · test(permissions): reject missing tile and bind timeout as proof of denial (QA-209)
- **Problem / Root Cause** Timeout used to pass. Check exported protected target and unprivileged caller before requiring synchronous refusal.
- **Files Modified** tests/checks/java/org/example/checks/People.java, tests/people.txt
- **Risk / Regression Notes** Verify Windows reads fixture. False bind is not proof of the precise rejection reason.
- **Status** Needs Claude review

### 941330a8 · triage: group 63 unique Windows exceptions and review cases [skip ci]
- **Problem / Root Cause** 52882334610 (analysis 52919386445). Evidence groups, not proven engine causes. Exclude 2 screenless services.
  - **20 failures**
  - SIGSEGV at 0xffffffffff600000 (Claude: inspect shared native path) (2): fr.unix_experience.owncloud_sms, st.wow.git.hrm
  - Other signal 11 (1): com.rocket9labs.boxcars
  - Loader: ARM64 Flutter in x86 process / missing libgdx respectively (2): com.trapplab.nfc_radio, ru.hyst329.openfool
  - Framework: missing mode_ringer / effects activity / null security state (3): com.klee.volumelockr, dev.mateusznowak.demodulate, dev.sebaubuntu.athena
  - Null permission handler / torch NPE / null URI owner (3): com.opencamera_sensors.app, com.secuso.torchlight2, de.kaffeemitkoffein.imagepipe
  - Parse Unknown / unresolved address / invalid injected host / missing token fields (4): barilyuk.batterytemperature, com.github.vgaj.proxy, de.chaosdorf.meteroid, org.mosad.teapod
  - Clean exit before visible UI (3): fr.dzx.audiosource, ink.papercraft.app, me.hackerchick.raisetoanswer
  - Empty frames / timeout (2): S.N.A.K.E, net.basov.omn.fdroid
  - **43 review**
  - Low screen diversity only (31): ac.ella.peerpop, app.local1st.files, ca.fuwafuwa.kaku, com.aidinhut.simpletextcrypt, com.anysoftkeyboard.languagepack.danish, com.example.notificationalerter, com.iTrack.app, com.illusionman1212.lyricsgrabbr, com.jvillalba.apod.md, com.kitsumed.shizucallrecorder, com.mathi_amorim.emmanuel.metrictime, com.rk.xededitor, com.rosan.dhizuku, com.siddarthkay.nullpointer, com.synsound.app, com.tallydigital.oomdroid, com.tunefriend.app, com.wordtracer.app, dev.armbat, dev.hloth.zaragoza_tarjeta_bus, eu.ryuu.screeps, fr.s2009.shutapp, helium314.keyboard, inc.flide.vi8, io.github.dorumrr.privacyflip, me.robbyblue.mylauncher, org.noise_planet.noisecapture, org.pixeldroid.app, org.thayyil.spring.launcher, player.efis.pfd.uni, site.aroy.phosphor
  - Self-close (3): ai.agent1c.hitomi.open, io.github.davidchilin.werewolves_game, nodomain.hoopdraw
  - Restart (2): com.libopenmw.openmw, de.nulide.findmydevice
  - Requires Nextcloud Files (2): com.polar.nextcloudservices, de.micmun.android.nextcloudcookbook
  - Root / Vulkan requirements (2): dev.ukanth.ufirewall, net.ygingras.minutemaze
  - TLS chain / invalid user / synthetic hostname (3): app.tice.TICE.production, im.voyage.app, lu.knaff.alain.saf_sftp
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** 10 startup + 10 post-open. Reproduce with valid inputs before blaming runtime.
- **Status** Needs Claude review

### 0a57467e · ci(regression): replay only the 235 baseline passes once without publishing
- **Problem / Root Cause** Require exact package set and original level criteria.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary workflow. APK versions fetched live may drift.
- **Status** Needs Claude review

### 020c3e1b · ci: restore original workflows after isolated dispatches [skip ci]
- **Problem / Root Cause** Remove temporary CI selectors once jobs have pinned commits.
- **Files Modified** .github/workflows/app.yml, .github/workflows/runtime.yml, .github/workflows/table.yml
- **Risk / Regression Notes** Compare final tree against e59743e5.
- **Status** Ready to merge

### 305919b4 · docs: checkpoint targeted Windows evidence [skip ci]
- **Problem / Root Cause** QA-216 ff1e034b [PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/52919099901/job/163837330614) mock delivered exactly 1,2,3,5. QA-209 4b8d1208 [PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/52919783203/job/163838958474) org.example.reads denied. [Earlier panel control](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882111282/job/163715664593) both buttons passed before cancellation.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** No live FCM claim. Review framework/java/engine/Permissions.java engine.home blanket BIND_ exception against a non-tile permission. No production changes.
- **Status** Needs Claude review

### 9224270b · docs: record five baseline deviations and next repro [skip ci]
- **Problem / Root Cause** [52919892268](https://github.com/grinvald-b/android-windows-engine/actions/runs/52919892268/job/163844575054) 20/20 Windows shards completed, strict comparison FAILED. 230/235 works. Review only (few screens): com.fontstylr, cz.kyblsoft.meshcore.signaltester, app.onloc.android. Timeout after open: org.jimvixx.smsecure. SIGABRT on reopen: io.github.jqssun.displaymirror.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Package IDs pinned, identical APK bytes not verified. No engine delta vs e59743e5. Causality unknown. QA-215 still blocked.
- **Status** Needs Claude review

### 8d955765 · ci(permissions): probe a non-tile request in a disposable home build [skip ci]
- **Problem / Root Cause** Probe extra declared BIND right on runner only.
- **Files Modified** .github/workflows/app.yml, .github/workflows/runtime.yml
- **Risk / Regression Notes** Restore workflows after dispatch. DisplayMirror 0.0.36 job 163837834881: x86_64 libgojni loaded, Go trace tail before SIGABRT at base.apk+0x282ef01. No first panic, QA-215 link unproven.
- **Status** Needs Claude review

### 45f670ff · fix(permissions): restrict home service binding grants to quick settings tiles (QA-209)
- **Problem / Root Cause** Home exception allowed any declared BIND_ permission. Deny missing package metadata and limit this exception to the system panel tile.
- **Files Modified** framework/java/engine/Permissions.java, tests/checks/java/org/example/checks/People.java
- **Risk / Regression Notes** Verify tile grant, unrelated listener denial even if declared, and reads refusal. Current home manifest only requests tile.
- **Status** Needs Claude review

### 95589dfd · ci: restore standard workflows after permission probe [skip ci]
- **Problem / Root Cause** Remove temporary fixture and selectors after 45f670ff dispatch.
- **Files Modified** .github/workflows/app.yml, .github/workflows/runtime.yml
- **Risk / Regression Notes** CI only. Pending Windows app 52974923820 and reference 52974923788.
- **Status** Ready to merge

### 97619723 · triage: trace DisplayMirror unwind and SMS import timeout [skip ci]
- **Problem / Root Cause** Correction to 8d955765 notes: [Go block](https://github.com/grinvald-b/android-windows-engine/actions/runs/52919892268/job/163837834881) shows sigpanic → panicmem → nextFrame → finishInternal (traceback.go:566), fatal error: traceback did not unwind completely. QA-215 related symptom, panic path not proven GC. [smsecure](https://github.com/grinvald-b/android-windows-engine/actions/runs/52919892268/job/163837834935) timed out after ImportExportActivity#import_sms confirmation.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Claude: capture fault PC before sigpanic. No proof of SMS deadlock. Replay only with dummy empty SMS store.
- **Status** Blocked - architectural

### 456231f8 · fix(settings): seed global ringer mode before loading saved overrides [skip ci]
- **Problem / Root Cause** VolumeLockr Settings.Global.getInt threw SettingNotFoundException (job 163714895621). Seed same normal mode as Audio before persisted values.
- **Files Modified** framework/java/engine/Store.java
- **Risk / Regression Notes** Saved silent/vibrate should override. Suppress default full matrix, run only VolumeLockr via dedicated table selector.
- **Status** Needs Claude review

### 534873d5 · ci(settings): isolate VolumeLockr from baseline reports on Windows
- **Problem / Root Cause** Prove mode_ringer failure in original report, require successful use and reopen.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary one-app workflow, no publish. Restore original after dispatch.
- **Status** Needs Claude review

### 6e2840df · ci: restore table workflow after VolumeLockr dispatch [skip ci]
- **Problem / Root Cause** Temporary selector no longer needed.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Run 52976537560 pinned to 534873d5.
- **Status** Ready to merge

### 15458aad · triage: verify panel permissions and inspect three review captures [skip ci]
- **Problem / Root Cause** 45f670ff [Windows PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/52974923820/job/164024408739) reads denied after tile grant and unrelated listener denial assertions. Reference 52974923788 green, no claim of identical fixture. 52919892268 captures: FontStylr empty input (163837834907), Onloc rejects synthetic non-URL (163837834713), MeshCore selector responds but disconnected (163837834624).
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** All reopen visibly. Styling, login and device I/O unverified. Keep review flags.
- **Status** Needs Claude review

### 3d708968 · docs: verify VolumeLockr use and reopen on Windows [skip ci]
- **Problem / Root Cause** 456231f8 [PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/52976537560/job/164025811364) VolumeLockr 1.10.0 installed, opened, used, reopened and boxed. Baseline Settings.Global.getInt mode_ringer exception absent.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** One Windows sample. APK bytes and exact historical interaction not verified.
- **Status** Ready to merge

### 290e5b93 · test(settings): check ringer state through four separate launches [skip ci]
- **Problem / Root Cause** VolumeLockr did not exercise saved silent and vibrate overrides. Compare Global and AudioManager before and after transitions.
- **Files Modified** tests/checks/java/org/example/checks/ChecksActivity.java, tests/ringer.txt
- **Risk / Regression Notes** Disposable clean root only. Require normal initially, restore normal and reopen. Dispatch dedicated Windows subset.
- **Status** Needs Claude review

### c70c36fa · ci(settings): dispatch isolated ringer persistence checks
- **Problem / Root Cause** Run only four ringer phases on a clean Windows runner.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector, restore on dispatch.
- **Status** Needs Claude review

### 1baa7e77 · ci: restore app workflow after ringer dispatch [skip ci]
- **Problem / Root Cause** Remove temporary Windows selector after dispatch.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Run 52978600339 pinned to c70c36fa.
- **Status** Ready to merge

### 1a4bbee7 · fix(device): report guest system patch metadata through SecurityStateManager [skip ci]
- **Problem / Root Cause** Athena job 163714895581: missing getGlobalSecurityState returned null, triggering Kotlin NPE. Return image Build.VERSION.SECURITY_PATCH if available.
- **Files Modified** framework/java/engine/Device.java, framework/java/engine/Main.java
- **Risk / Regression Notes** No vendor, kernel or attestation claims. Battery job 163714895580 parses Unknown without sensor. Do not fabricate temperature. Camera 163714895634 calls permission callback from Activity.requestPermissions in onCreate, no engine frame in direct path.
- **Status** Needs Claude review

### 341da079 · ci(device): isolate Athena launch and reopen on Windows
- **Problem / Root Cause** Require original globalSecurityState failure before replay.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** One-app probe. Restore workflow after dispatch.
- **Status** Needs Claude review

### 7981e149 · ci: restore table workflow after Athena verification [skip ci]
- **Problem / Root Cause** Athena 2.0.3 x86-64 [PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/52979027458/job/164034139984) installed, used, reopened and boxed after 1a4bbee7.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** One run. No assertion of device security or certification. Ringer job 164034677312 failed because stdout was checked as logcat.
- **Status** Ready to merge

### 87a15e5f · test(settings): assert exact ringer transitions on app stdout
- **Problem / Root Cause** ChecksActivity.say writes stdout. more.ps1 logged= reads a separate stream. Match stdout plus count and retain negative log checks.
- **Files Modified** tests/ringer.txt
- **Risk / Regression Notes** Require 2→0→1→2→2 over separate launches.
- **Status** Needs Claude review

### 26615cfb · ci(settings): verify corrected stdout assertions in isolation
- **Problem / Root Cause** Verify corrected four-phase stdout contract.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### 57c1e375 · ci: restore app matrix after corrected ringer dispatch [skip ci]
- **Problem / Root Cause** Restore original workflow for integration.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Corrected fixture running at 53006703853.
- **Status** Ready to merge

### 6290ce95 · triage: separate legacy x86 clock faults from Go stack failures [skip ci]
- **Problem / Root Cause** 52882334610: owncloud_sms job 163714895532 RIP=0xffffffffff600000 stack+0 libgojni.so+0x175f13, hrm 163714895571 same RIP stack+0 libgio.so+0x172013. Consistent with Linux x86-64 vsyscall gettimeofday. runtime/syscall.cc case 96 supports direct syscall, no matching legacy entry found in runtime/signal.cc.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Claude: verify with a legacy clock probe before considering guest fault dispatch changes. Keep Boxcars 163714895562 (different RIP), DisplayMirror panic and QA-215 GC separate.
- **Status** Blocked - architectural

### 14269a99 · ci(regression): verify 235 baseline packages after panel, audio and device fixes
- **Problem / Root Cause** [Ringer PASS](https://github.com/grinvald-b/android-windows-engine/actions/runs/53006703853/job/164129065239) 2→0→1→2→2. Check 45f670ff, 456231f8 and 1a4bbee7 together once.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary read-only matrix, exact package IDs, not APK hashes.
- **Status** Needs Claude review

### a671faff · ci: restore standard table after combined batch dispatch [skip ci]
- **Problem / Root Cause** Remove temporary regression selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Run 53010704145 pinned to 14269a99. No additional sweep.
- **Status** Ready to merge

### 8225ec65 · test(push): require a fresh connection and verify every replay count (QA-216) [skip ci]
- **Problem / Root Cause** A single sent 3 could pass with only local replay. Require post-restart login, a fresh control message and exact send and receive sequences.
- **Files Modified** tests/push.ps1
- **Risk / Regression Notes** Keep original 1,2,3,5 assertion. Mock only. Broad run 53010704145 remains separate.
- **Status** Needs Claude review

### 3466e0fb · ci(push): run QA-216 reconnect control on Windows only
- **Problem / Root Cause** Isolate the new push control from other suites.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Restore workflow immediately after dispatch.
- **Status** Needs Claude review

### c8cea5f9 · ci: restore app workflow after push control dispatch [skip ci]
- **Problem / Root Cause** Temporary push-only selector removed.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** No application changes since combined regression dispatch.
- **Status** Ready to merge

### ec97f2e9 · fix(test): restore push send pattern terminator and single cleanup [skip ci]
- **Problem / Root Cause** 8225ec65 generated a duplicated tail inside the regex. 164143588759 failed parsing before any push assertions.
- **Files Modified** tests/push.ps1
- **Risk / Regression Notes** No assertion removed. Combined regression [53010704145](https://github.com/grinvald-b/android-windows-engine/actions/runs/53010704145/job/164147369627) strict FAIL 231/235, DisplayMirror passed this time. Same smsecure timeout and Onloc, MeshCore, FontStylr reviews. Zero newly flagged IDs.
- **Status** Needs Claude review

### b87320e7 · ci(push): verify QA-216 control after parser repair
- **Problem / Root Cause** Exercise corrected script on Windows.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary push selector only.
- **Status** Needs Claude review

### 1ce36021 · ci: restore app workflow after push parser retest dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector. smsecure 164140200222 again timed out after import_sms → confirm → back, same main thread libc.so+0x5dfea as 163837834935.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Repeated timeout predates product changes. No proven deadlock.
- **Status** Ready to merge

### a420e088 · triage: isolate missing SMS authority in both migration timeouts [skip ci]
- **Problem / Root Cause** Both 163837834935 and 164140200222 log ApplicationMigrationService → Failed to find provider info for mms-sms → DatabaseMigrationActivity closed. Reopen succeeded in latest run.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Missing provider confirmed, timeout causality unproven. Claude: inspect service lifetime with empty authorized test data. Avoid synthetic successful imports or bypassing provider permissions.
- **Status** Needs Claude review

### f93ea14d · fix(notifications): retire superseded foreground IDs and retain shared notices [skip ci]
- **Problem / Root Cause** Workers overwrote the old foreground ID, leaving it active after stop. Remove it only when no other service in the package owns it.
- **Files Modified** framework/java/engine/Workers.java, tests/checks/java/org/example/checks/Parts.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/foreground.txt
- **Risk / Regression Notes** Check active IDs [7] → [8] → [] via dedicated Player mode. Shared ownership and detach need separate verification.
- **Status** Needs Claude review

### 9e919401 · ci(notifications): run foreground lifecycle fixture in isolation
- **Problem / Root Cause** Isolate foreground ID replacement on Windows.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Separate CI group, restore selector after dispatch.
- **Status** Needs Claude review

### 0fed90fe · ci: restore standard workflow after foreground dispatch [skip ci]
- **Problem / Root Cause** Remove temporary foreground selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53013816950 and 53013281971 pinned separately.
- **Status** Ready to merge

### a4d7e8c8 · test(notifications): cover shared foreground IDs and explicit detach [skip ci]
- **Problem / Root Cause** 53013281971 PASS reconnect IDs 1–6, sent each 1–7 once, heard 1,2,3,5,7. 53013816950 PASS [7]→[8]→[]. Add second owner replacing shared ID 9, detach and explicit cleanup.
- **Files Modified** tests/checks/java/org/example/checks/Parts.java, tests/checks/AndroidManifest.xml, tests/foreground.txt
- **Risk / Regression Notes** Require both [9,10] then [9] after replacement and detach, [] after cancel.
- **Status** Needs Claude review

### 30f217bc · ci(notifications): dispatch shared-ID lifecycle test on Windows
- **Problem / Root Cause** Isolate the shared service fixture.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### a58c6742 · ci: restore default app matrix after shared-ID dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector after dispatch.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53015486419 pinned to 30f217bc.
- **Status** Ready to merge

### dc318385 · fix(notifications): protect live foreground notices from app cancellation until demotion [skip ci]
- **Problem / Root Cause** cancel(id) removed active foreground notices unconditionally and cancelAll trusted caller flags. Track service ownership across updates and release on last demotion.
- **Files Modified** framework/java/engine/Workers.java, framework/java/engine/Notices.java, tests/checks/java/org/example/checks/Parts.java, tests/foreground.txt
- **Risk / Regression Notes** Test cancel and cancelAll while active then explicit cancellation after detach. Pending earlier shared test 53015486419.
- **Status** Needs Claude review

### bddba66a · ci(notifications): run active cancellation and detach controls
- **Problem / Root Cause** Test extended cancellation path on a fresh runner.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Separate CI group. Restore after dispatch.
- **Status** Needs Claude review

### f7594ef9 · ci: restore app matrix after protection dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector after dispatch.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Separate Windows jobs 53015486419 and 53015953876.
- **Status** Ready to merge

### 7266053d · fix(notifications): distinguish absent tags from literal null for app operations [skip ci]
- **Problem / Root Cause** String concatenation aliased null and "null" for the same ID. Prefix with numeric ID, adding separator only for present tags.
- **Files Modified** framework/java/engine/Notices.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/foreground.txt
- **Risk / Regression Notes** 53015486419 and 53015953876 PASS shared, cancel, cancelAll, detach. Verify 4 tags and foreground on new build. Framework listener key format unchanged.
- **Status** Needs Claude review

### ff0ab30f · ci(notifications): verify tag separation and foreground lifecycle
- **Problem / Root Cause** Run both scenarios sequentially on a fresh Windows machine.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector.
- **Status** Needs Claude review

### 3a25c6a6 · ci: restore standard app workflow after tag test dispatch [skip ci]
- **Problem / Root Cause** Remove temporary CI selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Windows run 53017646918 pinned to ff0ab30f.
- **Status** Ready to merge

### cb138711 · ci(regression): compare 235 baseline passes after notification lifecycle fixes
- **Problem / Root Cause** 53017646918 job 164165032431 PASS all nine PLAYER states and four independent tags. Compare the 235 baseline IDs once for this batch.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Read-only workflow, no publication. APK versions can drift.
- **Status** Needs Claude review

### 15828068 · ci: restore standard table workflow after notification batch dispatch [skip ci]
- **Problem / Root Cause** Remove temporary comparison selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** 53019602086 pinned to cb138711. No second sweep.
- **Status** Ready to merge

### 9be78f0c · triage: narrow two post-launch NPEs to lifecycle and selection steps [skip ci]
- **Problem / Root Cause** 52882334610 job 163714895579 Torchlight 1.3.5: cbPause → Main → Tutorial → MainActivity.onStop:15 NPE. Job 163714895621 Imagepipe 0.78: Gallery → Share 464 ms later → ImageReceiver.onOptionsItemSelected:111 → e0:18 → l0:16 null URI owner.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** App frames only. Compare Tutorial with cbPause toggled vs unchanged, Share with confirmed picker result vs cancelled. No evidence yet to change permission grants or fabricate a URI.
- **Status** Needs Claude review

### fae12545 · fix(notifications): expire timed notices without removing replacements [skip ci]
- **Problem / Root Cause** No timeout handling for Notification.getTimeoutAfter(). Schedule on main handler, invalidate old timers on cancel/update and guard foreground owners.
- **Files Modified** framework/java/engine/Notices.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/foreground.txt
- **Risk / Regression Notes** Test 1.2s expiry alongside zero-timeout update and same-key repost. In-process only, uptime excludes sleep.
- **Status** Needs Claude review

### 99612246 · ci(notifications): exercise timed expiry alongside tag and ownership controls
- **Problem / Root Cause** Verify fae12545 on Windows, separate from pending 53019602086.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector.
- **Status** Needs Claude review

### 561b1f40 · ci: restore standard app workflow after expiry test dispatch [skip ci]
- **Problem / Root Cause** Remove selector. Previous batch cb138711 [53019602086](https://github.com/grinvald-b/android-windows-engine/actions/runs/53019602086/job/164176732793) strict FAIL 232/235 vs 231. No newly flagged IDs. FontStylr and DisplayMirror passed this run.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Onloc/MeshCore low screen diversity. 164169801980 smsecure import_sms timeout, missing mms-sms again. No stability claim.
- **Status** Ready to merge

### 2af2abe7 · fix(notifications): keep live foreground notices when clicked in the Windows tray [skip ci]
- **Problem / Root Cause** NIN_SELECT → OpenNotice → chosen honored AUTO_CANCEL even for a live service. Check ownership and current post under lock before removal, still deliver the click.
- **Files Modified** framework/java/engine/Notices.java, tests/checks/java/org/example/checks/Parts.java, tests/background.ps1
- **Risk / Regression Notes** Background fixture requests auto-cancel, checks tray after click and second close. Verify Windows tray, window reopening and service shutdown.
- **Status** Needs Claude review

### 7cad2e0b · ci(notifications): verify foreground tray clicks and background lifecycle
- **Problem / Root Cause** Run background.ps1 in a dedicated Windows group.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector, independent expiry run 53021864243.
- **Status** Needs Claude review

### 4044f70c · ci: restore standard workflow after background lifecycle dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53021864243 and 53022292543 pinned to separate commits.
- **Status** Ready to merge

### fbd6a583 · ci(regression): compare 235 prior passes after expiry and tray fixes
- **Problem / Root Cause** Windows 53021864243 job 164179232110 PASS expiry (1229 ms), replacements, tags and nine PLAYER states. 53022292543 job 164180481598 PASS tray click, retained notice and clean exit (30.9 s), 0 failures.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** One read-only comparison for fae12545 + 2af2abe7. Baseline 52882334610, APK versions may drift.
- **Status** Needs Claude review

### eee00670 · ci: restore standard table workflow after expiry batch dispatch [skip ci]
- **Problem / Root Cause** Remove temporary comparison selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** 53023844949 pinned to fbd6a583. No duplicate sweep.
- **Status** Ready to merge

### 00204d98 · fix(ci): preserve first-launch failures when only the second launch restarts [skip ci]
- **Problem / Root Cause** Second restart set both used and again, masking a prior crash as review. Require independent first restart evidence to promote used and exclude timeouts.
- **Files Modified** tests/table.ps1, tests/judge.ps1, tests/table_restart.ps1
- **Risk / Regression Notes** Classification only. Eight synthetic PowerShell cases cover crash, timeout, missing picture and restart controls. No claim old reports contain this combination.
- **Status** Needs Claude review

### ffa80993 · ci: check Windows restart verdicts without launching APKs
- **Problem / Root Cause** Parse both PowerShell scripts and run eight restart fixtures.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary Windows selector. No app sweep.
- **Status** Needs Claude review

### a98f2f29 · ci: restore app workflow after Windows restart fixtures [skip ci]
- **Problem / Root Cause** Remove selector. 53024222537 job 164184635638 passed parsing + all eight Windows verdict fixtures for 00204d98.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Synthetic checks only. No product changes or new sweep for classifier.
- **Status** Ready to merge

### fb6c9c9c · fix(ci): reject fatal exits when classifying restarts and voluntary closes [skip ci]
- **Problem / Root Cause** Crash only records a Windows dialog. A restart request could hide a native nonzero exit or explicit FAIL. Require clean exit or documented self-exit 137, and reject fatal markers in both review paths.
- **Files Modified** tests/table.ps1, tests/judge.ps1, tests/table_restart.ps1
- **Risk / Regression Notes** Classification only. Test Windows access violation, fatal log, failed assertion and legitimate self-exit.
- **Status** Needs Claude review

### ba6fab3e · ci: verify fatal and voluntary exits on Windows
- **Problem / Root Cause** Run Windows parser and the expanded table_restart.ps1 cases.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary unit-test selector only.
- **Status** Needs Claude review

### 7d23cbdc · ci: restore app workflow after exit classification checks [skip ci]
- **Problem / Root Cause** Windows 53026057838 job 164190724336 PASS parsing + 13 checks. Restore app.yml. Product run [53023844949](https://github.com/grinvald-b/android-windows-engine/actions/runs/53023844949/job/164190856509) strict FAIL 232/235, unchanged count. No restart verdicts.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Onloc recovered, FontStylr returned to low screen diversity alongside MeshCore. DisplayMirror passed. Same smsecure import_sms timeout + missing mms-sms (164183961226). Product run predates classifier commits.
- **Status** Needs Claude review

### 231fd037 · triage: distinguish variable form coverage from verified input [skip ci]
- **Problem / Root Cause** Same versions across both batches. FontStylr v1.3 job 164183961190 x2 shows empty “Type here”. Onloc 1.3.1 job 164169802007 x3 shows “URL is required”. Opposite runs 164169801925 and 164183961173 passed the generic checks without equivalent screen evidence.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Neither proves successful typing or login. Compare focus and text injection on synthetic fields before attributing a regression to the engine.
- **Status** Needs Claude review

### acdad6da · test(explore): detect delayed typing after a tap redirects focus [skip ci]
- **Problem / Root Cause** Explore schedules typing 250 ms after tap, while Windows.type uses the current input connection. Exercise a redirect to a synthetic phone field and a normal Hebrew/Latin control.
- **Files Modified** tests/checks/java/org/example/checks/ChecksActivity.java, tests/explore_focus.txt
- **Risk / Regression Notes** Local test form only. Require redirect and positive control. Any text outside the control emits FAIL.
- **Status** Needs Claude review

### 8f853f9d · ci(explore): reproduce redirected input on a synthetic Windows form
- **Problem / Root Cause** Establish baseline for acdad6da, one Windows fixture.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### d283da21 · ci: restore app workflow after redirected typing baseline [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53030933655 pinned to 8f853f9d.
- **Status** Ready to merge

### 86a69c6f · fix(notifications): remove ordinary notices when their channel is deleted [skip ci]
- **Problem / Root Cause** Channel deletion only removed metadata. Clear matching non-foreground notices via gone before dropping metadata so tray and listeners receive removal.
- **Files Modified** framework/java/engine/Notices.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/foreground.txt
- **Risk / Regression Notes** Verify two channels sharing an ID with different tags. Existing foreground ownership and group deletion behavior left unchanged.
- **Status** Needs Claude review

### 0437ab18 · ci(notifications): check channel removal and retained notification controls
- **Problem / Root Cause** Verify 86a69c6f with foreground, expiry and tag controls. Separate focus baseline 53030933655.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector.
- **Status** Needs Claude review

### 3b53a116 · ci: restore app workflow after channel removal dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53031340628 pinned to 0437ab18.
- **Status** Ready to merge

### 65822e6c · test(explore): place redirect control below the window title [skip ci]
- **Problem / Root Cause** 53030933655 job 164209639405 first frame x1 shows only Control and Phone. Redirect was under the title, with no callback. Move form below the overlay.
- **Files Modified** tests/checks/java/org/example/checks/ChecksActivity.java
- **Risk / Regression Notes** Keep redirect and mixed-text requirements and wrong-field failure. No inference about actual input yet.
- **Status** Needs Claude review

### fde47a15 · ci(explore): check focus redirect on the visible form
- **Problem / Root Cause** 53031340628 job 164211005078 PASS noticeRemoval, expiry, tags and all nine PLAYER states. Run only the adjusted redirect fixture.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### ed276815 · ci: restore app workflow after visible focus baseline dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53032452788 pinned to fde47a15.
- **Status** Ready to merge

### 24338238 · fix(notifications): remove member channels when deleting a channel group [skip ci]
- **Problem / Root Cause** Deleting a group left member channels and notifications registered. Reuse single-channel cleanup per matching member.
- **Files Modified** framework/java/engine/Notices.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/foreground.txt
- **Risk / Regression Notes** Check two members plus an unrelated channel sharing the notice ID. Preserve direct removal assertions. Active foreground deletion policy needs separate review.
- **Status** Needs Claude review

### b201c738 · ci(notifications): verify group cleanup and single-channel isolation
- **Problem / Root Cause** Exercise 24338238 with lifecycle, tags and timeout controls.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### a0c024b4 · ci: restore app workflow after channel group test dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53032731613 pinned to b201c738.
- **Status** Ready to merge

### de3cfb0e · fix(explore): stop delayed typing when a native editor loses focus [skip ci]
- **Problem / Root Cause** 53032452788 job 164214495628: after redirect, Phone received 12. Recheck the original native editor per character. Test redirects on every touch-up because first focus can skip onClick.
- **Files Modified** framework/java/engine/Explore.java, tests/checks/java/org/example/checks/ChecksActivity.java
- **Risk / Regression Notes** Keep wrong-field FAIL and Hebrew/Latin control. Virtual editors unchanged. 53032731613 job 164214945181 PASS group + direct channel removal, tags, expiry and nine PLAYER states.
- **Status** Needs Claude review

### e89a3a95 · ci(explore): verify native focus guard with mixed Hebrew input
- **Problem / Root Cause** Run synthetic edit controls on de3cfb0e.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### 51c307c8 · ci(explore): run identical redirect fixture against pre-fix explorer
- **Problem / Root Cause** Negative control uses 9568a076 Explore.java in disposable Linux build, unchanged new test and assertions.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Separate concurrency group. Expect Phone input FAIL only on old explorer.
- **Status** Needs Claude review

### c5fe7767 · ci: restore app workflow after paired focus dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53034433146 fixed vs 53034514723 negative control (9568a076 explorer only).
- **Status** Ready to merge

<details>
<summary>Documentation checkpoints (74)</summary>

Each entry records the commit in its title. **Problem / Root Cause** Preserve progress after that commit. **Files Modified** CODEX_HANDOFF.md. **Risk / Regression Notes** Docs only. **Status** Ready to merge.

- 65448269 · docs: record 0c44f576 [skip ci]
- cdab6267 · docs: record ff1e034b [skip ci]
- 6dfc8d48 · docs: record 66ab3d79 [skip ci]
- 5ef517eb · docs: record 8633aec9 [skip ci]
- 0908de5f · docs: record 4b8d1208 [skip ci]
- 0ea646f8 · docs: record 0a57467e [skip ci]
- 61250687 · docs: record 020c3e1b [skip ci]
- 3323789a · docs: record 8d955765 [skip ci]
- 30590fae · docs: record 45f670ff [skip ci]
- 2ab49d87 · docs: record 95589dfd [skip ci]
- 076bc778 · docs: record 456231f8 [skip ci]
- f104c4c2 · docs: record 534873d5 [skip ci]
- e898b392 · docs: record 6e2840df [skip ci]
- 519e30fc · docs: record 290e5b93 [skip ci]
- b5b2fd08 · docs: record c70c36fa [skip ci]
- 74a336ad · docs: record 1baa7e77 [skip ci]
- 24640327 · docs: record 1a4bbee7 [skip ci]
- 4fc7ff84 · docs: record 341da079 [skip ci]
- 29b01de5 · docs: record 7981e149 [skip ci]
- dcca6db8 · docs: record 87a15e5f [skip ci]
- b9959d13 · docs: record 26615cfb [skip ci]
- 45b62b31 · docs: record 57c1e375 [skip ci]
- 000f5a30 · docs: record 14269a99 [skip ci]
- 347774a1 · docs: record a671faff [skip ci]
- 37d722fb · docs: record 8225ec65 [skip ci]
- b721b957 · docs: record 3466e0fb [skip ci]
- 263d14ec · docs: record c8cea5f9 [skip ci]
- 4e1f704d · docs: record ec97f2e9 [skip ci]
- 9ea49f7c · docs: record b87320e7 [skip ci]
- 3e1b7dfc · docs: record 1ce36021 [skip ci]
- 6a721bc3 · docs: record f93ea14d [skip ci]
- b3bc34d1 · docs: record 9e919401 [skip ci]
- 5e8a75c8 · docs: record 0fed90fe [skip ci]
- b5c3b962 · docs: record a4d7e8c8 [skip ci]
- 9393a97f · docs: record 30f217bc [skip ci]
- 21130c9e · docs: record a58c6742 [skip ci]
- 9cd22f70 · docs: record dc318385 [skip ci]
- d7943095 · docs: record bddba66a [skip ci]
- 8916d69b · docs: record f7594ef9 [skip ci]
- 92d16b85 · docs: record 7266053d [skip ci]
- 5070626e · docs: record ff0ab30f [skip ci]
- 9b951d6b · docs: record 3a25c6a6 [skip ci]
- 7761f6bf · docs: record cb138711 [skip ci]
- 7a168478 · docs: record 15828068 [skip ci]
- fa24c180 · docs: record fae12545 [skip ci]
- fa4eee15 · docs: record 99612246 [skip ci]
- 1fc96f2c · docs: record 561b1f40 [skip ci]
- 413a47c7 · docs: record 2af2abe7 [skip ci]
- 50c9e3cf · docs: record 7cad2e0b [skip ci]
- 9f78b04f · docs: record 4044f70c [skip ci]
- 05619856 · docs: record fbd6a583 [skip ci]
- 7b787ba7 · docs: record eee00670 [skip ci]
- 1d6b58b3 · docs: record 00204d98 [skip ci]
- ee73f5db · docs: record ffa80993 [skip ci]
- 34ade6df · docs: record a98f2f29 [skip ci]
- e61b07f9 · docs: record fb6c9c9c [skip ci]
- 6920b5c5 · docs: record ba6fab3e [skip ci]
- 9359747e · docs: record 7d23cbdc [skip ci]
- 0c9564fb · docs: record acdad6da [skip ci]
- 755c1c23 · docs: record 8f853f9d [skip ci]
- d29e0e6d · docs: record d283da21 [skip ci]
- 16ca943a · docs: record 86a69c6f [skip ci]
- 65c9dd98 · docs: record 0437ab18 [skip ci]
- 50648b6a · docs: record 3b53a116 [skip ci]
- 20e8a985 · docs: record 65822e6c [skip ci]
- 3bc5dc21 · docs: record fde47a15 [skip ci]
- a4220589 · docs: record ed276815 [skip ci]
- 4c327dc2 · docs: record 24338238 [skip ci]
- 70d0d50c · docs: record b201c738 [skip ci]
- 9568a076 · docs: record a0c024b4 [skip ci]
- f271bba8 · docs: record de3cfb0e [skip ci]
- fe9a68d2 · docs: record e89a3a95 [skip ci]
- 614c9db3 · docs: record 51c307c8 [skip ci]
- cff0e028 · docs: record c5fe7767 [skip ci]

</details>

### 793d2054 · docs: condense repetitive handoff checkpoints and index verified work [skip ci]
- **Problem / Root Cause** Repeated checkpoint boilerplate crowded out verification results.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. Every commit title retained. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

### df4e5105 · ci(regression): compare 235 baseline passes after channel cleanup and focus guard
- **Problem / Root Cause** Paired Windows probe 53034433146 job 164220574754 PASS vs 53034514723 job 164220855850 FAIL unexpected input in Phone with only Explore.java reverted. Both redirected and received Hebrew/Latin control input.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Single comparison for 86a69c6f, 24338238 and de3cfb0e. Updated classifier, APK versions may drift.
- **Status** Needs Claude review

### 3c3fe93d · docs: record df4e5105 [skip ci]
- **Problem / Root Cause** Checkpoint after df4e5105.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### e3319bb1 · ci: restore standard table workflow after channel and focus dispatch [skip ci]
- **Problem / Root Cause** Remove temporary comparison selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** 53036265864 pinned to df4e5105. No second sweep.
- **Status** Ready to merge

### fe2a6fc6 · docs: record e3319bb1 [skip ci]
- **Problem / Root Cause** Checkpoint after e3319bb1.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 7a01bafc · ci(go): isolate QA-215 with one shared Go probe on two runtime snapshots
- **Problem / Root Cause** Earlier green 3a6af195 used a weaker probe. Build unchanged expanded tests/go/main.go once, require 18000 recoveries on Linux and compare both Windows binaries with identical run_android.ps1.
- **Files Modified** .github/workflows/runtime.yml
- **Risk / Regression Notes** Diagnostic only. No runtime changes. Independent of 53036265864, no publication.
- **Status** Needs Claude review

### ed082457 · docs: record 7a01bafc [skip ci]
- **Problem / Root Cause** Checkpoint after 7a01bafc.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 7b01fa76 · ci: restore runtime workflow after paired Go dispatch [skip ci]
- **Problem / Root Cause** Remove temporary Go selector.
- **Files Modified** .github/workflows/runtime.yml
- **Risk / Regression Notes** 53036608152 pinned to 7a01bafc. No product changes.
- **Status** Ready to merge

### fa4004b4 · docs: record 7b01fa76 [skip ci]
- **Problem / Root Cause** Checkpoint after 7b01fa76.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 22946502 · triage(go): reproduce QA-215 on both snapshots with identical binary [skip ci]
- **Problem / Root Cause** [53036608152](https://github.com/grinvald-b/android-windows-engine/actions/runs/53036608152) Linux 164225694712 caught 18000, 0 wrong. Same gocheck 9950505a92d2 + harness 6d77b527ecdc. Windows 3a6af195 (164226007680) and current (164226007685) both fail 5/5 before caught. Normal runs both exit 139 at gocheck+0x165075, signal 11 address 0x10.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Current logs second fault at +0x192800 during handling, one shaken timeout 40s. Earlier green predates stress. Claude: inspect nested fault delivery and GC unwind separately. No proven shared cause or core edits.
- **Status** Blocked - architectural

### f1390341 · fix(permissions): report unavailable screen projection and return cancellation [skip ci]
- **Problem / Root Cause** DisplayMirror 0.0.36 job 164225127487 Start Sunshine Server → startMediaProjectionService → ActivityNotFoundException for the SystemUI consent component. Use the existing visible NotHere dialog and cancellation.
- **Files Modified** framework/java/engine/NotHere.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/unavailable.txt
- **Risk / Regression Notes** No screen sharing, grant or token. Check actual framework request, null result data, no advertised handler, and unrelated missing activity still rejected. Distinct from Go failure.
- **Status** Needs Claude review

### 1401bd95 · docs: record f1390341 [skip ci]
- **Problem / Root Cause** Checkpoint after f1390341.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 7a449a10 · ci(permissions): verify unavailable projection consent on Windows
- **Problem / Root Cause** Test f1390341. Prior batch 53036265864 job 164231517796 strict FAIL 230/235 vs 232. Onloc rejoined FontStylr/MeshCore reviews, smsecure SMS timeout unchanged, DisplayMirror hit missing projection UI.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### 50b474e9 · docs: record 7a449a10 [skip ci]
- **Problem / Root Cause** Checkpoint after 7a449a10.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### f9452ca6 · ci: restore app workflow after unavailable projection dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53038490206 pinned to 7a449a10.
- **Status** Ready to merge

### bb48c41c · docs: record f9452ca6 [skip ci]
- **Problem / Root Cause** Checkpoint after f9452ca6.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 21306224 · fix(compat): handle missing Android audio effects control panel [skip ci]
- **Problem / Root Cause** Demodulate job 163714895562 Settings → Audio effects crashed mqt_native_modules with ActivityNotFoundException. Route unresolved platform panel action through visible NotHere cancellation.
- **Files Modified** framework/java/engine/NotHere.java, tests/checks/java/org/example/checks/ChecksActivity.java, tests/unavailable.txt
- **Risk / Regression Notes** No audio effects emulated. Verify unresolved intent, user message and null cancellation. Real app flow still unverified.
- **Status** Needs Claude review

### 7257a365 · docs: record 21306224 [skip ci]
- **Problem / Root Cause** Checkpoint after 21306224.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### dc934b62 · ci(compat): verify unavailable audio effects panel on Windows
- **Problem / Root Cause** Run only the missingEffects fixture in a separate group.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### 1af6a6be · docs: record dc934b62 [skip ci]
- **Problem / Root Cause** Checkpoint after dc934b62.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 38606337 · ci: restore app workflow after audio effects test dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53038739519 pinned to dc934b62.
- **Status** Ready to merge

### e57706b7 · docs: record 38606337 [skip ci]
- **Problem / Root Cause** Checkpoint after 38606337.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 6db94b8a · ci(compat): install checks APK for isolated audio panel probe
- **Problem / Root Cause** 53038739519 job 164234954732 NOT TESTED. Colon suffix requires an installed package. Select fresh install without changing assertions. 53038490206 job 164234458307 PASS projection cancelled without token.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### c6f269dc · docs: record 6db94b8a [skip ci]
- **Problem / Root Cause** Checkpoint after 6db94b8a.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 29ef4881 · ci: restore app workflow after standalone effects dispatch [skip ci]
- **Problem / Root Cause** Remove temporary selector.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** 53040151508 pinned to 6db94b8a.
- **Status** Ready to merge

### 095a3682 · docs: record 29ef4881 [skip ci]
- **Problem / Root Cause** Checkpoint after 29ef4881.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### cab1379e · ci(compat): require actual unavailable panel paths in two boxed APKs
- **Problem / Root Cause** Use two separate Windows table jobs with extra log checks for DisplayMirror projection and Demodulate audio effects. Install/open/use/reopen/box alone cannot prove the dialog path.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** No capture or effects grant. Unreached path is not a pass. Independent synthetic audio test 53040151508.
- **Status** Needs Claude review

### bd01ed0b · docs: record cab1379e [skip ci]
- **Problem / Root Cause** Checkpoint after cab1379e.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 1e0f7581 · ci: restore table workflow after real panel probes [skip ci]
- **Problem / Root Cause** Remove temporary two-app selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** 53040325177 pinned to cab1379e. No broad run yet for this batch.
- **Status** Ready to merge

### 502ee20d · docs: record 1e0f7581 [skip ci]
- **Problem / Root Cause** Checkpoint after 1e0f7581.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### fcfd9f4e · fix(ci): use UTF-8 for the Windows panel probe script
- **Problem / Root Cause** 53040325177 both probes NOT TESTED. Windows cp1252 failed reading Hebrew in table.ps1 before launch. Specify UTF-8 for both file operations. 53040151508 job 164239834108 PASS audio effects cancellation.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary probe only, unchanged assertions.
- **Status** Needs Claude review

### c234550c · docs: record fcfd9f4e [skip ci]
- **Problem / Root Cause** Checkpoint after fcfd9f4e.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 13978cbd · ci: restore table workflow after UTF-8 panel probes [skip ci]
- **Problem / Root Cause** Remove two-app selector.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** 53094960858 pinned to fcfd9f4e.
- **Status** Ready to merge

### 29dfaaaf · docs: record 13978cbd [skip ci]
- **Problem / Root Cause** Checkpoint after 13978cbd.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### b89954e1 · fix(ci): reject invalid and empty app partitions before running tests [skip ci]
- **Problem / Root Cause** Modulo selection treated 0/2 as 2/2 and 3/2 as 1/2. Validate range and reject empty selections. Capture results as an array so a missing single result counts as zero.
- **Files Modified** tests/more.ps1, tests/more_parts.ps1
- **Risk / Regression Notes** Synthetic Windows cases for invalid and empty partitions plus valid selection with explicit nofile. No APK launch.
- **Status** Needs Claude review

### 27f6adf1 · docs: record b89954e1 [skip ci]
- **Problem / Root Cause** Checkpoint after b89954e1.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

### 1258e394 · ci: run Windows partition checks without an Android build
- **Problem / Root Cause** Parse and run the isolated partition fixture on Windows.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selector only.
- **Status** Needs Claude review

### HEAD · docs: record 1258e394 [skip ci]
- **Problem / Root Cause** Checkpoint after 1258e394.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only.
- **Status** Ready to merge

Next: Restore app.yml after 1258e394 and inspect six partition cases and pending 53094960858.
