## Anti-Band-Aid & Root Cause Policy
When resolving any QA finding from the shared log, you MUST strictly follow these rules:

1. **Root Cause First (Mandatory):** Before editing code, write a brief 2-line entry in the shared log:
   - `Root Cause:` Why the failure happens at the architectural/mechanism level (not just the symptom).
   - `Fix Strategy:` Why this change fixes the underlying mechanism generally.
2. **No Workarounds / Band-Aids:**
   - DO NOT add empty `try/catch` blocks, silent fallbacks, or default returns just to bypass a crash or failing check.
   - DO NOT hardcode conditions tailored to specific QA test inputs.
   - DO NOT weaken, comment out, or bypass existing error checks or assertions.
3. **2-Strike Escalation Rule:** If the same issue/module fails QA verification twice after your fixes, STOP attempting a third patch using the same approach. Summarize both failed attempts in the shared log, mark it `STATUS: NEEDS_ARCH_REVIEW`, and either propose a clean refactor or escalate to the human.
