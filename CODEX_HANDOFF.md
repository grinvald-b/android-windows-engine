# Codex handoff · 4 Jan 2027

Branch `codex-temp-fixes` · base `e59743e559ba230a838e813b6bd7094ab57b9151` (table, includes runtime-check `580271ae`).
[Baseline](https://github.com/grinvald-b/android-windows-engine/actions/runs/52882334610/job/163724464598) · 300 tested, 235 basic passes, 43 review, 20 failures, 2 without UI. Compare the same 235 package IDs after each fix.

## Proposed · awaiting go
1. QA-215 · isolate Go fault handling vs GC stack scan. Run the expanded test on both builds. Defer core changes.
2. QA-216 · trace mock push replay across reconnects. Expect exactly 1,2,3,5.
3. QA-209 · distinguish explicit permission denial from timeout. Check authorized tile access too.

## Commits
### HEAD · docs: initialize temporary fixes handoff
- **Hash** `git log -1 --format=%H --diff-filter=A -- CODEX_HANDOFF.md` (self-reference)
- **Problem / Root Cause** Temporary work needs a single handoff.
- **Files Modified** `CODEX_HANDOFF.md`
- **Risk / Regression Notes** Docs only. No source or test changes.
- **Status** Ready to merge
