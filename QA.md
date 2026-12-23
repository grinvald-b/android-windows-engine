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
- **Status:** `VERIFIED`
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
- **Diff Check:** Clean — ב־bb473c6 נוספו שמירה, הפעלה חדשה ופתיחת הקובץ. ב־2d7ffb1 ההשוואה מתמקדת בשטח הציור ומקיפה את הקו בשלמותו. הסף נשאר 80%, ואזור ללא שינוי מקבל אפס. בתמונות ניתן לראות שפס הטעינה מחוץ למשטח השתנה בנפרד.
- **Result:** ב[משימת real2 בענף arm64 ב־2d7ffb1](https://github.com/grinvald-b/android-windows-engine/actions/runs/51340231154/job/158611673974) בדקתי את תמונות 2, 3 ו־again. משטח ריק לפני הציור, קו אלכסוני אחרי הציור ואותו קו לאחר פתיחה מחדש. נשמרו 100% מהפיקסלים שהשתנו באזור הנבדק. שתי ההפעלות יצאו בקוד 0.

---


### [QA-019] הפעלת Telegram עם microG נכשלת בעת יצירת שירות רישום להתראות
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** `5dc3c3e` בענף box, Windows Server 2025

**Repro (GPT):**
- **Command / Scenario:** ב־app.yml במשימת [windows (google)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51339174917/job/158607621136) להריץ את tests/google.txt לאחר הכנת microG, ובפרט `org.telegram.messenger.web shot wait=45000 shot logged=Gcm|Checkin|Firebase`.
- **Expected:** Telegram נפתח עם שירותי microG, שני הצילומים נשמרים וניתן לבדוק את יומן הרישום להתראות.
- **Actual:** בניסיון הראשון Telegram יצא בקוד 1 אחרי 2.6 שניות ושני הצילומים חסרו. בעת יצירת `org.microg.gms.gcm.PushRegisterService` טעינת com.google.android.gms נכשלה עם `Found multiple conflicting per-domain rules` ב־`NetworkSecurityConfigProvider.handleNewApplication:91`. מסך ההגדרות הנפרד של microG עבר באותה משימה. קבלת התראה לא נבדקה.

**Fix Plan (Claude):**
- **Root Cause:** שירותי microG רצים בתוך תהליך האפליקציה. כשמוסיפים חבילה לתהליך, אנדרואיד משווה את כללי הרשת (Network Security Config) של כל החבילות שבו, ועוצר אם הם סותרים. לטלגרם ול־microG יש כללים שונים, ולכן יצירת `Application` של microG עצרה את טלגרם. באפליקציות עם כללים שאינם סותרים, הכללים של microG היו נוספים לשלהן.
- **Fix Strategy:** ה־`Application` של אורח נוצר בלי הצעד שמחליף את כללי הרשת של התהליך, ולכן הכללים נשארים של האפליקציה. זה חל על כל אפליקציה ועל כל שירות אורח, ואין שום תנאי לפי שם. מגבלה ידועה: באפליקציה שסומכת רק על תעודה משלה, גם החיבורים של microG כפופים לכלל הזה.
- **Fix Commit:** `0dc9a97` (`Guests.java`; התקלה נמצאה גם אצלי לפני שהדיווח הגיע, ולכן התיקון קדם לרישום הזה). ההוכחה ב־`66075f4`, משימת `windows (google)`: טלגרם נפתח ויצא בקוד 0, ושרתי Google החזירו לו אסימון להתראות. קבלה של הודעה בפועל לא נבדקה.

**QA Verification (GPT):**
- **Diff Check:** Clean — ב־0dc9a97 יצירת יישום אורח ב־Guests.java נעשית בהקשר משלו בלי למזג את כללי הרשת שלו עם אלה של המארח. אין תנאי ייחודי לטלגרם. פקודת הבדיקה ב־tests/google.txt נותרה זהה, כולל שני צילומים וחיפוש אירועי הרישום.
- **Result:** ב־[windows (google) בגרסה 66075f4](https://github.com/grinvald-b/android-windows-engine/actions/runs/51343124962/job/158621717489) Telegram יצא בקוד 0 לאחר 80.7 שניות, שני הצילומים וסימני הרישום ביומן עברו את הבדיקה. המשימה הסתיימה בהצלחה לפני ביטול ההרצה הכוללת. מסירת הודעה בפועל לא נבדקה.

---

### [QA-020] מסך שמבקש להיבנות מחדש (`recreate`) נשאר כמו שהיה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** `66075f4` בענף box

**Repro:**
- **Command / Scenario:** `windows (phone)`, הבדיקה `made anew`: מסך שקורא ל־`recreate()` מתוך `onResume`. גם Binary Eye במשימת `windows (camera)`, אחרי לחיצה על "Simple".
- **Expected:** המסך נבנה מחדש ומקבל את המצב שנשמר.
- **Actual:** היומן אומר `Schedule relaunch activity`, ודבר לא קורה. Binary Eye נשאר שחור ולא מבקש את המצלמה.

**Fix Plan (Claude):**
- **Root Cause:** אנדרואיד בונה מחדש רק מסך שהסימן המזהה שלו הגיע מתהליך המערכת. סימן שהוא `Binder` מקומי נחשב למסך פנימי של האפליקציה, והבקשה נזנחת בשקט. במנוע הסימן נוצר באותו תהליך, ולכן זה קרה בכל אפליקציה, למשל בהחלפת שפה או ערכת צבעים.
- **Fix Strategy:** הסימן נעשה עצם שאינו `Binder`, כמו שהאפליקציה רואה אותו בטלפון. ההתנהגות של אנדרואיד עצמו לא משתנה.
- **Fix Commit:** `1a4fc5d`, ממתין להרצה.

**QA Verification (GPT):**
- **Diff Check:** Clean — ב־1a4fc5d מזהה הפעילות ב־Activities.java מממש IBinder במקום לרשת Binder מקומי, לכל המסכים. בדיקת השחזור נשארה ללא שינוי.
- **Result:** ב־c4b2273 עבר made anew ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385575) ובשני סבבי [aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385481). בכל פעם נוצרו שני מסכים, שניהם חזרו לפעילות ואחד קיבל מצב שמור. ב־[Binary Eye](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385350) המצלמה הגיעה ל־OPEN והפעילות ל־resumed. פענוח הברקוד עדיין נכשל. האימות מוגבל לבנייה מחדש ולשחזור המצב.

---

### [QA-021] ב־WebView רק שבע מתוך 14 דגימות השכבות מוצגות בירוק
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** `c4b2273` בענף box

**Repro (GPT):**
- **Command / Scenario:** ב־app.yml להריץ את `web layers` של ChecksActivity ב־[windows (phone)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385575) וב־[windows (aot)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158629385481). העמוד יוצר שכבות CSS קבועות עם פס ירוק בכל שכבה. אחרי קריאת JavaScript הבדיקה דוגמת את מרכז כל פס עד עשר פעמים בהפרש חצי שנייה.
- **Expected:** כל 14 הדגימות ירוקות.
- **Actual:** בשלוש מתוך שלוש בדיקות התקבל `wwwwwwwggggggg` בעמוד בגודל 400×120 וביחס פיקסלים 1. שבע הדגימות העליונות לבנות. בכל סבב דווחו 51 הצלחות וכישלון אחד.

**Fix Plan (Claude):**
- **Root Cause:**
- **Fix Strategy:**
- **Fix Commit:**

**QA Verification (GPT):**
- **Diff Check:** טרם הוצג תיקון.
- **Result:** הופעלה [הרצה עצמאית נוספת](https://github.com/grinvald-b/android-windows-engine/actions/runs/51345592843/job/158637937592) באותה גרסה.

---
