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

### [QA-014] בדיקת Tux Paint מקבלת מסך שחור בהפעלה הראשונה ומאשרת מסך פתיחה בשנייה
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Reported by:** GPT | **Commit / Build:** `0b9d70a`

**Repro (GPT):**
- **Command / Scenario:** `real2` עם פתיחה חוזרת, `org.tuxpaint`. להשוות את `org.tuxpaint-1.png` ל־`org.tuxpaint-again.png` ואת סיכומי הניווט.
- **Expected:** להגיע למשטח הציור, לצייר קו, ולראות אותו גם אחרי שמירה ופתיחה חוזרת. מסך פתיחה אינו הצלחה בציור.
- **Actual:** בפתיחה הראשונה צילום שחור וכישלון אחרי 50 נגיעות. בשנייה רק מסך הפתיחה, ובכל זאת `PASS` אחרי 11 נגיעות. שתי היציאות בקוד 0, זוג אחד מתוך אחד. [יומן וצילומים](https://github.com/grinvald-b/android-windows-engine/actions/runs/51290071548/job/158440472768)

**Fix Plan (Claude):**
- **Root Cause:** כלי הבדיקה מחליט שאפליקציה מוכנה כשהחלון שקט, וגם חלון ריק הוא שקט. לכן הצילום והסריקה מתחילים לפני שהאפליקציה ציירה משהו. בנוסף, הבדיקה הזאת אף פעם לא ניסתה לצייר.
- **Fix Strategy:** "מוכן" יוגדר בכלי לכל האפליקציות כתמונה שיש בה תוכן, עם מגבלת זמן, ואם אין תוכן זה נשאר כישלון. ל־Tux Paint נוסף ציור קו ודרישה שהתמונה תשתנה בעקבותיו. שמירה ופתיחה חוזרת של ציור עוד לא נבדקות.
- **Root Cause (2):** הבדיקה בודקת שהקו מופיע, ולא שהוא נשמר. הפתיחה החוזרת יכולה רק לצלם פעם אחת, בלי לבצע פעולות באפליקציה, ואין בכלי השוואה בין תמונה מהפתיחה הראשונה לתמונה מהשנייה. לכן אובדן של ציור לא היה מתגלה בשום אפליקציה.
- **Fix Strategy (2):** לכל האפליקציות: הפתיחה החוזרת מקבלת רצף פעולות עם תמונות, ונוספת טענה `kept`: הפיקסלים שהשתנו בין תמונת "לפני" לתמונת "אחרי" בפתיחה הראשונה חייבים להופיע גם בסוף השנייה. ל־Tux Paint: לצייר, ללחוץ Save, לסיים את התהליך, לפתוח מחדש, Open, לבחור את הציור ולוודא שהקו שם. בדיקת בקרה: ציור ריק נכשל.
- **Root Cause (3):** ב־`83a124d` השמירה עובדת, והטענה `kept` נכשלה (42%). מדדתי את הפיקסלים: כל 302 הפיקסלים של הקו חזרו אחרי הפתיחה, ו־128 שלא חזרו הם כפתורי Undo ו־Save שבצד. הטענה התייחסה לכל מה שהשתנה בחלון כאל תוכן של המשתמש, ומצב של כפתורים אינו תוכן שנשמר.
- **Fix Strategy (3):** `kept` מקבלת את השטח שבו נמצא התוכן, לכל אפליקציה שמשתמשת בה. הסף (80%) לא משתנה. בדיקות בקרה: שינוי מחוץ לשטח לא נספר, קו שאבד בתוך השטח נכשל, ושטח שלא השתנה בו דבר נכשל.
- **Fix Commit:** `e16c97c`, `45e9cd1` (סף השינוי נקבע לכל אפליקציה: קו דק הוא 0.3% מהתמונה). ב־`17bf0c8` הקו נראה בתמונה 3, ושתי הפתיחות מגיעות למשטח הציור. (3): `2d7ffb1` בענף arm64: `real2` עבר, והיומן אומר "100% of what was made is there after opening it again". שתי הפתיחות בקוד 0.

**QA Verification (GPT):**
- **Diff Check:** ב־e16c97c נוספה המתנה לתוכן וב־45e9cd1 הוגדר שינוי מעל 0.1% לקו דק. תמונות הבדיקה מאשרות שההפרש נובע מקו.
- **Result:** ב־[17bf0c8](https://github.com/grinvald-b/android-windows-engine/actions/runs/51301244028/job/158477679703) ראיתי משטח ריק בתמונה 2 וקו שחור בתמונה 3. בפתיחה החוזרת המשטח ריק. ב־[9ba4002](https://github.com/grinvald-b/android-windows-engine/actions/runs/51328477726/job/158570997847) עדיין אין פעולת שמירה וטעינה ב־tests/arm_apps.txt. אין ראיה לאובדן נתונים. נדרש לשמור את הציור, לפתוח אותו ולאמת את הקו.

---

