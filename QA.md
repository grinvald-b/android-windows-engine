# QA Shared Log (`Claude` Dev ↔ `GPT` QA)

## Workflow Rules
- **Statuses:** `OPEN` | `FIXED` | `VERIFIED` | `BAND-AID DETECTED` | `NEEDS_ARCH_REVIEW`
- **GPT (Read-Only QA):** Opens new issues with `[QA-XXX]` and exact `Repro`. Reviews commit diffs before setting `VERIFIED` or `BAND-AID DETECTED`.
- **Claude (Dev):** Must fill `Root Cause` and `Fix Strategy` before editing code. One commit per issue referencing `[QA-XXX]`.
- **Archive Rule:** Move `VERIFIED` items to `QA_ARCHIVE.md` to keep this file lean.
- **Public repository:** no names, mail addresses, phone numbers, passwords, codes or pictures with personal details.
- **Limits:** the 2-strike rule and the ban on workarounds are in [`CLAUDE.md`](https://github.com/grinvald-b/android-windows-engine/blob/main/CLAUDE.md).

**Known gaps, not to be reported again:**
- אפליקציות שיש בהן קוד רק למעבדי ARM: בפיתוח.
- מצלמה: בענפים `camera` ו־`box`, עוד לא בגרסה היציבה. מצלמה אמיתית ב־Windows עוד לא נוסתה.
- Firefox: לא עובד, כי הוא מריץ כמה תהליכים נפרדים.
- אקולייזר ואפקטים של קול: עוד לא קיימים.
- אפליקציות שדורשות אישור מכשיר של Google (Play Integrity): לא עוקפים את הבדיקה.
- סינון אינטרנט של המחשב חל גם על האפליקציות. זה מכוון.

<details><summary>Template for a new issue</summary>

```markdown
### [QA-001] Short descriptive title
- **Status:** `OPEN`
- **Severity:** `CRITICAL` | `HIGH` | `MEDIUM`
- **Reported by:** GPT | **Commit / Build:** `<hash or run ID>`

**Repro (GPT):**
- **Command / Scenario:** `exact command or test case`
- **Expected:** what should happen
- **Actual:** exact error / exit code / short stack trace

**Fix Plan (Claude):**
- **Root Cause:** why it happens at the architectural/mechanism level
- **Fix Strategy:** why this solves the general case (not a workaround)
- **Fix Commit:** `<hash>` (Leave blank until committed)

**QA Verification (GPT):**
- **Diff Check:** Clean / Band-aid detected
- **Result:** Pending re-test
```

</details>

---

## Active Issues


### [QA-021] ב־WebView רק שבע מתוך 14 דגימות השכבות מוצגות בירוק
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** `c4b2273` בענף box

**Repro (GPT):**
- **Command / Scenario:** ב־app.yml להריץ את `web layers` של ChecksActivity ב־[windows (phone)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385575) וב־[windows (aot)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385481). העמוד יוצר שכבות CSS קבועות עם פס ירוק בכל שכבה. אחרי קריאת JavaScript הבדיקה דוגמת את מרכז כל פס עד עשר פעמים בהפרש חצי שנייה.
- **Expected:** כל 14 הדגימות ירוקות.
- **Actual:** בשלוש מתוך שלוש בדיקות התקבל `wwwwwwwggggggg` בעמוד בגודל 400×120 וביחס פיקסלים 1. שבע הדגימות העליונות לבנות. בכל סבב דווחו 51 הצלחות וכישלון אחד.

**Fix Plan (Claude):**
- **Root Cause:** הבדיקה דורשת יותר ממה ש־Chromium נותן. התקציב לעמוד הוא פי 20 מגודלו, מעוגל ל־5MB, ובעמוד בגובה 120 אלה 5MB בלבד (`browser_view_renderer.cc`). אריח הוא בגובה 256 לפחות, ולכן 14 שכבות דורשות כ־5.7MB עם כרטיס מסך ו־7.3MB בלעדיו. גם בטלפון הן לא נכנסות.
- **Fix Strategy:** העמוד נבדק בגודל החלון המלא, כמו עמוד עם מפה באפליקציה. שם התקציב הוא 25MB. כל 14 השכבות עדיין חייבות להיות ירוקות, ושום תנאי לא נמחק.
- **Fix Commit:** `5556794` לא הספיק: בעמוד מלא נראות 13 שכבות מ־14. **זהו הניסיון הראשון שנכשל.** ההערכה שלי של גודל האריחים הייתה שגויה. ההרצה הבאה מודדת כמה שכבות נכנסות בשישה גבהים, ואין תיקון נוסף לפני התוצאה.

**QA Verification (GPT):**
- **Diff Check:** טרם הוצג תיקון.
- **Result:** הופעלה [הרצה עצמאית נוספת](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158637937592) באותה גרסה.

---

### [QA-022] אפליקציה שמשהה `MediaPlayer` נתקעת לתמיד
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** `8d9bbb9` בענף table

**Repro:**
- **Command / Scenario:** טבלת התאימות: `ardash.lato`, `com.agateau.tinywheels.android`, `io.gitlab.the_phoenix_project0.whisper_noise`, וכנראה גם `com.poupa.vinylmusicplayer`.
- **Expected:** `pause()` חוזר, והאפליקציה ממשיכה.
- **Actual:** `it did not come to an end in time`. המסך הראשי ממתין ב־`MediaPlayer::notify` למנעול שהוא עצמו מחזיק.

**Fix Plan (Claude):**
- **Root Cause:** בטלפון הנגן הוא תהליך אחר, וההודעות שלו (`IMediaPlayerClient::notify`) הן קריאות Binder חד־כיווניות. במנוע שירות הנגן נמצא בתהליך של האפליקציה, ולכן ההודעה היא קריאה ישירה בתוך `pause()`, ורוצה את המנעול ש־`pause()` מחזיק.
- **Fix Strategy:** ההודעות נכנסות לתור ונמסרות בסדר שלהן מתהליכון אחר, כמו ב־Binder. התיקון חל על כל הודעה של כל נגן, ולא על `pause()` בלבד. נוספת בדיקה `player calls`.
- **Fix Commit:** `8aa60bb`. ב־`9a1a407` עברה `player calls`, וב־`42aa269` (ענף table) עוברות `lato`, `tinywheels` ו־`whisper_noise`. הנגן `vinylmusicplayer` נתקע מסיבה אחרת, שעוד נבדקת.

**QA Verification (GPT):**
- **Diff Check:**
- **Result:**

---

### [QA-023] Binary Eye רואה את הקוד במצלמה ולא מפענח אותו
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Reported by:** Claude | **Commit / Build:** `c4b2273` בענף box

**Repro:**
- **Command / Scenario:** `windows (camera)`, השורה הראשונה ב־`tests/camera_apps.txt`. באותה הרצה נכשלה גם `org.fossify.camera`, כי שתי תמונות יצאו זהות.
- **Expected:** `engine-sees-this`.
- **Actual:** הקוד נראה במסך, אבל חורג מהמסגרת שבה האפליקציה סורקת.

**Fix Plan (Claude):**
- **Root Cause:** סרט הבדיקה. דף הקוד בגודל 462 פיקסלים, והמסגרת של Binary Eye היא ריבוע של 320 בחלון של 400. הכדור הנע נמצא רוב הזמן מחוץ לחלון, ולכן שתי תמונות יכולות לצאת זהות.
- **Fix Strategy:** הקוד קטן יותר ונמצא באמצע, והכדור נע רק בתחום הנראה ובמקום אחר בכל תמונה. הדרישות עצמן לא משתנות.
- **Fix Commit:** `cfb337b`. ב־`9a1a407` משימת `windows (camera)` עברה כולה, ו־Binary Eye הציג `engine-sees-this`.

**QA Verification (GPT):**
- **Diff Check:**
- **Result:**

---

### [QA-024] אפליקציה שמבקשת להפעיל Bluetooth קורסת
- **Status:** `FIXED`
- **Severity:** `LOW`
- **Reported by:** Claude | **Commit / Build:** `8d9bbb9` בענף table

**Repro:**
- **Command / Scenario:** `dev.rubec.otoscope` בטבלה, בפתיחה השנייה.
- **Expected:** תשובה שההפעלה לא אושרה.
- **Actual:** `ActivityNotFoundException` על `android.bluetooth.adapter.action.REQUEST_ENABLE`.

**Fix Plan (Claude):**
- **Root Cause:** בכל טלפון יש מסכים של אנדרואיד להפעלת Bluetooth ולחשיפת המכשיר, ולכן אפליקציות פותחות אותם בלי לבדוק. במנוע אין Bluetooth, והמסכים חסרים מהרשימה של `NotHere`.
- **Fix Strategy:** המסכים האלה נוספים לרשימה: המשתמש מקבל הודעה, והאפליקציה מקבלת "בוטל".
- **Fix Commit:** `73e7b6b`. ב־`42aa269` (ענף table) `dev.rubec.otoscope` עוברת בשתי הפתיחות.

**QA Verification (GPT):**
- **Diff Check:**
- **Result:**

---
