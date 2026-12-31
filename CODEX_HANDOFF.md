# Codex handoff · 4 Jan 2027

Branch `codex-temp-fixes` · base `e59743e559ba230a838e813b6bd7094ab57b9151` (table, includes runtime-check `580271ae`).
[Baseline](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882334610/job/163724464598) · 300 tested, 235 basic passes, 43 review, 20 failures, 2 without UI. Compare the same 235 package IDs after each fix.

## Approved order
1. QA-215 · isolate Go fault handling vs GC stack scan. Run the expanded test on both builds. Defer core changes.
2. QA-216 · trace mock push replay across reconnects. Expect exactly 1,2,3,5.
3. QA-209 · distinguish explicit permission denial from timeout. Check authorized tile access too.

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

### 65448269 · docs: record 0c44f576 [skip ci]
- **Problem / Root Cause** Checkpoint after 0c44f576.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

### ff1e034b · fix(test): parse grouped MCS acknowledgements on reconnect (QA-216)
- **Problem / Root Cause** Mock treated pipe-joined field 10 as one ID, replaying acknowledged messages.
- **Files Modified** tests/fake_push.py
- **Risk / Regression Notes** Windows push pending. Require 1,2,3,5 exactly and no resend. Production untouched.
- **Status** Needs Claude review

### cdab6267 · docs: record ff1e034b [skip ci]
- **Problem / Root Cause** Checkpoint after ff1e034b.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

### 66ab3d79 · ci(triage): read pinned Windows reports without publishing
- **Problem / Root Cause** Recover per-package evidence for 52882334610.
- **Files Modified** .github/workflows/table.yml
- **Risk / Regression Notes** Temporary read-only job. Restore after comparison.
- **Status** Needs Claude review

### 6dfc8d48 · docs: record 66ab3d79 [skip ci]
- **Problem / Root Cause** Checkpoint after 66ab3d79.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

### 8633aec9 · ci(permissions): isolate rights fixture from alarm and clock jobs [skip ci]
- **Problem / Root Cause** Run rights with its seed cases independently of push.
- **Files Modified** .github/workflows/app.yml
- **Risk / Regression Notes** Temporary selection only. Restore original workflow.
- **Status** Needs Claude review

### 5ef517eb · docs: record 8633aec9 [skip ci]
- **Problem / Root Cause** Checkpoint after 8633aec9.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

### 4b8d1208 · test(permissions): reject missing tile and bind timeout as proof of denial (QA-209)
- **Problem / Root Cause** Timeout used to pass. Check exported protected target and unprivileged caller before requiring synchronous refusal.
- **Files Modified** tests/checks/java/org/example/checks/People.java, tests/people.txt
- **Risk / Regression Notes** Verify Windows reads fixture. False bind is not proof of the precise rejection reason.
- **Status** Needs Claude review

### HEAD · docs: record 4b8d1208 [skip ci]
- **Problem / Root Cause** Checkpoint after 4b8d1208.
- **Files Modified** CODEX_HANDOFF.md
- **Risk / Regression Notes** Docs only. HEAD resolves via git log -1 -- CODEX_HANDOFF.md.
- **Status** Ready to merge

Next: Group 63 cases and compare baseline.
