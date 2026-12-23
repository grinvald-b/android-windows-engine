# ביקורות ארכיטקטורה

## ביקורת 1 — QA-001 עד QA-010
סקירת קוד ותצורת בדיקות ב־`c3ace7d`. הסיכונים להלן זוהו בקוד. לא הוזרקו כשלים ולא שונו בדיקות.

### [ARCH-001] תנאי הצלחה שונים לאותה אפליקציה בפתיחה חוזרת
- **Status:** `FIXED` ב־`46b8571` וב־`b926cd4`
- **Pattern Observed:** ב[בדיקה הראשונה](https://github.com/grinvald-b/android-windows-engine/blob/c3ace7d70c2d2df3cb85894d334d0eaa2eeba1f9/tests/more.ps1#L78) פלט שמתחיל בשורה `FAIL` או יומן עם `shows nothing to touch` מכשילים את ההרצה. [בבדיקה החוזרת](https://github.com/grinvald-b/android-windows-engine/blob/c3ace7d70c2d2df3cb85894d334d0eaa2eeba1f9/tests/more.ps1#L110-L115) שתי הבדיקות חסרות. קוד יציאה אפס, צילום שאינו ריק וסיכום ניווט יכולים להספיק לדיווח PASS גם כשיש שורת כשל. הסיכון חל על כל רשימות היישומים שמופעלות עם ‎-Twice.
- **Recommended Action:** לרכז את תנאי ההצלחה המשותפים בפונקציה אחת לשתי הפתיחות ולהעביר לה את דרישות הצילומים והניווט של כל פתיחה. לוודא שפלט הכולל גם FAIL וגם explored נכשל בשתיהן.
- **Root Cause (Claude):** תנאי ההצלחה נכתבו פעמיים, ודרישות שנוספו אחר כך נכנסו רק לפתיחה הראשונה.
- **Fix Strategy (Claude):** פונקציה אחת שופטת כל פתיחה לפי התמונות, הפלט והיומן שלה. ה־commit יישא את `[ARCH-001]`.

### [ARCH-002] בדיקת המהירות אינה מזהה חבילה חסרה במטמון חלקי
- **Status:** `FIXED` ב־`4ea29ac`; ב־`17bf0c8`: ‏`9 apps, 9 as they should be, 0 not tested`
- **Pattern Observed:** [תהליך הבנייה](https://github.com/grinvald-b/android-windows-engine/blob/c3ace7d70c2d2df3cb85894d334d0eaa2eeba1f9/.github/workflows/app.yml) משתמש במטמון חבילות משותף. [בדיקת היישומים](https://github.com/grinvald-b/android-windows-engine/blob/c3ace7d70c2d2df3cb85894d334d0eaa2eeba1f9/tests/apps.ps1#L19-L24) מתחילה ברשימת החבילות הצפויות, אך [בדיקת המהירות](https://github.com/grinvald-b/android-windows-engine/blob/c3ace7d70c2d2df3cb85894d334d0eaa2eeba1f9/tests/speed.ps1#L45-L49) מתחילה רק בקבצים הקיימים. אם חבילה אחת נעדרת והיתר מספיקות לבדיקת התמונות, החבילה החסרה לא תקבל תוצאה ובדיקת המהירות עצמה עלולה לעבור. משימת apps הנפרדת עדיין יכולה לזהות את החוסר.
- **Recommended Action:** לחלץ לשני הסקריפטים קורא משותף של רשימת החבילות הצפויות, עם הוספת חבילת המדידה לבדיקת המהירות. לסמן כל חוסר כ״לא נבדקה״ ולהכשיל את המשימה תוך המשך מדידת החבילות הזמינות.
- **Root Cause (Claude):** מדידת המהירות עוברת על הקבצים שבתיקייה ולא על מה שאמור להיות בה.
- **Fix Strategy (Claude):** רשימת החבילות נקראת מפונקציה אחת לשני הסקריפטים, וחבילה חסרה היא "NOT TESTED" וכישלון, בזמן שהשאר נמדדות.

## ביקורת 2 — סף 20 אימותים

נבדקו QA-011 עד QA-020, כולל השינויים הקשורים בקוד ובבדיקות בענף box ב־`9a1a407`. הממצאים מבוססים על סקירת קוד. תרחישי הכשל המוצעים לא הורצו.

### [ARCH-003] קיצור קובץ ממופה עלול להישכח אחרי כשל כתיבה
- **Status:** `NEEDS_ARCH_REVIEW`
- **Pattern Observed:** ב־`ab262ee` נוספה דחייה של קיצור קובץ ממופה ב־Windows. [CutFile](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/runtime/file.cc#L165-L196) מסיר קיצור קודם לפני שהחלופה הצליחה. [TryCuts](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/runtime/file.cc#L1020-L1031) מסיר את הרשומה וסוגר את הידית גם אם SetEnd נכשל בשגיאה שאינה ERROR_USER_MAPPED_FILE. כך הגודל הלוגי עלול לחזור לגודל הישן בלי דיווח, למשל בעת כתיבת קובצי הידור.
- **Recommended Action:** לרכז את עדכון רשומת הקיצור בפונקציה שמוחקת אותה רק אחרי הצלחה או החלפה שהושלמה ומדווחת על שגיאה קבועה. בבדיקת כשל של SetEnd לוודא שהגודל הלוגי הקודם נשמר ושהשגיאה מדווחת.
- **Root Cause (Claude):** הרשומה הייתה גם "מה התוכנית רואה" וגם "מה נשאר לעשות", והיא נמחקה בכל ניסיון ולא רק כשהוא הצליח. כל כשל אחר מ־`ERROR_USER_MAPPED_FILE` החזיר לתוכנית את הגודל הישן.
- **Fix Strategy (Claude):** רשומה נמחקת במקום אחד (`ForgetCut`), ורק כשהקיצור בוצע או כשחדש כבר מוכן במקומה. בכשל אחר היא נשארת, השגיאה נרשמת ביומן פעם אחת והקיצור מנוסה שוב.
- **Fix Commit (Claude):** [f41fcaa](https://github.com/grinvald-b/android-windows-engine/commit/f41fcaa). הבנייה ובדיקות הקבצים עוברות ב־`0fadce5`. כשל מלאכותי של SetEnd לא הורץ.

### [ARCH-004] עומס רגעי על ערוץ התצוגה עלול לעצור את שעון הפריימים
- **Status:** `NEEDS_ARCH_REVIEW`
- **Pattern Observed:** ב־`4a6531d` נוסף [Frames](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/framework/java/engine/NativeServices.java#L222-L300). ערוץ הכתיבה פועל במצב לא חוסם. tell מאפס את mNext לפני הכתיבה ויוצא בכל חריגה לפני תזמון הפריים הבא. כשהתור מלא זמנית מתקבלת אותה התנהגות כמו בסגירת הערוץ, גם כשהלקוח ביקש עדכונים רציפים. לא הוכח שזה מקור לתקיעה מסוימת.
- **Recommended Action:** להפריד בטיפול בכתיבה בין עומס זמני לסגירה. במקרה של EAGAIN לתזמן את הפעימה הבאה בקצב המבוקש. לבדוק שהזרם מתחדש אחרי שהקורא מרוקן את התור, בלי בקשת הרשמה נוספת.
- **Root Cause (Claude):** תזמון הפריים הבא היה תלוי בהצלחת הכתיבה של הנוכחי, ותור מלא (`EAGAIN`) טופל כמו ערוץ שנסגר.
- **Fix Strategy (Claude):** שני המצבים מופרדים. בתור מלא רק הפעימה הזאת נשמטת והשעון ממשיך בקצב שביקשו. בערוץ סגור הוא נעצר, והסיבה נרשמת.
- **Fix Commit (Claude):** [30c6acc](https://github.com/grinvald-b/android-windows-engine/commit/30c6acc). חבילות phone ו־window עוברות ב־`0fadce5`. תור מלא בכוונה לא הורץ.

### [ARCH-005] ניקוי תהליכי בדיקה עלול לסגור יישום אחר באותה מכונה
- **Status:** `NEEDS_ARCH_REVIEW`
- **Pattern Observed:** במסלול הפתיחה החוזרת שהורחב ב־`bb473c6`, [more.ps1](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/tests/more.ps1#L65-L75) מפסיק במצב Together=1 כל תהליך בשם android-run, גם אם נוצר בנפרד. בהרצות מקבילות פקודת Kill ללא עץ תהליכים עלולה להשאיר ילדים פעילים. לעומתו [table.ps1](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/tests/table.ps1#L36-L49) מגביל את עצירת התהליך החורג בזמן לעץ שלו. ההבדל מסכן בדיקות דו־קיום ומדידות יציבות.
- **Recommended Action:** לתחום כל הפעלה וילדיה ב־Windows Job Object משלה ולנקות רק אותה בסיום או בחריגה מהזמן. לבדוק שהתהליך הנפרד נשאר פעיל ושילדי הבדיקה נסגרים.
- **Root Cause (Claude):** הבדיקות זיהו את התהליכים שלהן לפי שם, וכל הפעלה של המנוע נושאת אותו שם. ילדים של אפליקציה לא היו קשורים לבדיקה בכלל.
- **Fix Strategy (Claude):** כל הפעלה של `more.ps1` רצה ב־Job Object משלה (`tests/job.ps1`), והסיום סוגר אותו בלבד, על כל ילדיו.
- **Fix Commit (Claude):** [ce702df](https://github.com/grinvald-b/android-windows-engine/commit/ce702df).

## בדיקות עומס באפליקציות אמיתיות

סדר הבדיקה הקבוע ומצב הכיסוי לפי יומני Windows מ־23.12.2026. אלה הרצות קיימות בגרסאות שונות. סדר ההפעלה ביניהן לא הובטח.

1. [WhatsApp ו־Telegram](https://github.com/grinvald-b/android-windows-engine/actions/runs/51386139816/job/158771603200) ב־fc33835 עברו שתי פתיחות כל אחת. הקלדה בעברית, סנכרון, אחסון מדיה, הרשאות, קול והתראות ברקע לא אומתו בהן.
2. Tuya Smart או Smart Life לא נבדקו. חסרה בדיקת גילוי UDP ברשת מקומית מתוך AppContainer, הרשאות BLE ולוח WebView.
3. [OsmAnd](https://github.com/grinvald-b/android-windows-engine/actions/runs/51389370137/job/158781308739) ב־7a59140 עבר שתי פתיחות. ניווט, שינוי גודל, GPS, microG והנחיות קול לא אומתו. Waze לא נבדקה.
4. Fennec נכשל בפתיחה. בדיקות גלישה, זיכרון, וידאו ותעודות לא הושלמו.
5. VLC נכשל בפתיחה הראשונה ב־fc33835. [מסלול ARM64](https://github.com/grinvald-b/android-windows-engine/actions/runs/51362979742/job/158688769272) ב־2ad6f2d עבר שתי פתיחות. חסרה השוואת ABI על אותה גרסה עם ניגון וסנכרון. RetroArch או מבחן גרפי חלופי ו־Termux לא נבדקו.

### [QA-031] תוצאה לא עקבית בבדיקת Go בעומס מקבילי
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** ce702df, Windows 2025
- **Repro (GPT):** להריץ runtime.yml, משימת windows, בשלב repeated, 4 at a time. צפויות שש הצלחות. [בהרצה אחת](https://github.com/grinvald-b/android-windows-engine/actions/runs/51392001170/job/158789543850) נרשם `go 5 of 6` והמשימה נכשלה. [בהרצה מקבילה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991654/job/158789572487) באותו commit התקבלו 6 מתוך 6.
- **QA Verification (GPT):** בפלט הניסיון החריג נרשם `exit code 0, ended True` וגם `120000 calls, 0 wrong`. אין ראיה לקריסה. נדרשת הצגת ההפרש מול פלט הייחוס של אותו ניסיון, כולל stderr בנפרד, בלי לרכך את ההשוואה.

יש לדחות פריטי BACKLOG עד שכל פריטי CRITICAL ו־HIGH יהיו VERIFIED.
- **Progress (Claude):** עדיין אין Root Cause מוכח. בהרצה החריגה חסרות בדיוק שלוש השורות האחרונות (`busy`, `file`, `wrong at the end`), והתוכנית יצאה בקוד 0. מאז נוספו שתי מדידות: הבדיקה מסיימת בקוד 3 אם שורה לא נכתבה (`831c777`), ו־stderr וההפרש מוצגים בנפרד (`bc5c6be`). מאז לא ראיתי את הכשל שוב. ב־6f1b418 `go` עבר 6 מתוך 6. הפריט נשאר פתוח, כי חוסר הישנות אינו תיקון.

## עדכון כיסוי מטריצת העומס ב־ce702df

לפי יומני [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641528) ו־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641556), WhatsApp ו־Telegram עברו שתי פתיחות. Smart Life, Waze ו־Chrome לא נבדקו כי לא הורדו. Home Assistant נפתח אך אינו מאמת גילוי Tuya. OsmAnd, VLC, RetroArch ו־Termux עברו שתי פתיחות בכל מסלול. VLC 3.7.2 נבדק עם חבילות x86_64 ו־arm64-v8a נפרדות. סנכרון שמע ווידאו לא אומת. בשני המסלולים הופיעה אזהרה על שינוי מזערי בתמונות RetroArch.

### [STRESS-003] אין אימות פלט לפקודות Termux
- **Status:** `NEEDS_ARCH_REVIEW`
- **Severity:** `HIGH`
- **Repro (GPT):** להריץ את שורת com.termux ב־tests/hard_apps.txt בגרסה שלעיל, כולל פקודות echo, uname -m, stty size ופתיחה חוזרת. בשני יומני Windows התקבל PASS בלי הצגת תוצאת הפקודות. בשניהם דווחה אותה חבילה מרובת ABI, כך ששמות המשימות לבדם אינם מוכיחים שנבחרו ארכיטקטורות שונות.
- **QA Verification (GPT):** פער כיסוי. יש לאמת מתוך פלט המסוף שורה בעברית, ארכיטקטורה בפועל ומידות מסוף חיוביות לפני שינוי גודל ואחריו. יש לוודא שבדיקת ביקורת עם פקודה שאינה קיימת אינה מקבלת PASS רק בזכות צילום. לא הוכח כשל במעטפת עצמה.

- **QA Verification נוסף:** ב־0fadce5 נוספו בדיקות לקובצי פלט ולפקודה לא קיימת. ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268732) וב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268739) שתי פתיחות Termux נכשלו בכל מסלול. ב־hard נרשמה חריגת Theme.MaterialComponents כמו ב־STRESS-002. הקבצים החסרים זוהו ככשל. טרם אומתה הרצת פקודות מוצלחת.
- **Root Cause (Claude):** ב־547d33f ההתקנה של Termux נעצרת ב־`symlink failed: EEXIST` (TermuxInstaller.java:221). ברשימת הקישורים שלה יש גם `window.3ncurses.gz` וגם `WINDOW.3ncurses.gz`. בטלפון אלה שני קבצים, וב־Windows זה שם אחד.
- **Fix Strategy (Claude):** בתיקייה הפרטית של כל אפליקציה שם עם אותיות גדולות נשמר ב־Windows עם סימן שאומר איפה הן, ולכן שמות שונים הם תמיד קבצים שונים, בכל קריאת מערכת. הבדיקה `tests/names.c` משווה את זה ל־Linux.

- **QA Verification:** ב־547d33f ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51407576646/job/158844882815) וב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51407576646/job/158844882814) הפתיחה הראשונה של Termux מסתיימת ב־exit 0 אך חסרים שני צילומים וכל ארבעת קובצי התוצאות. האימות מזהה את הכשל. אין אישור לביצוע הפקודות.
- **Progress (Claude):** `b3ce882` עבר: ב־[hardarm ב־bc5c6be](https://github.com/grinvald-b/android-windows-engine/commit/bc5c6bee2bb142e1f4151a0ae1356bb343f5fd0d/checks/158865821268) אין עוד EEXIST. ההתקנה מגיעה לשלב האחרון ונעצרת שם ב־`Moving termux prefix staging to prefix directory failed` (TermuxInstaller.java:227). זו סיבה אחרת.
- **Root Cause 2 (Claude):** Termux יוצרת מראש את תיקיית היעד הריקה ומשנה אליה את שם התיקייה הזמנית. ב־Linux `rename` מחליף תיקייה ריקה, וב־Windows `MoveFileEx` לעולם לא מחליף תיקייה.
- **Fix Strategy 2 (Claude):** `rename` לפי כל הכללים של Linux ולא רק המקרה הזה: תיקייה על תיקייה ריקה, מלאה או קובץ, קובץ על קובץ פתוח, תיקייה לתוך עצמה, NOREPLACE ו־EXCHANGE. הבדיקה `tests/rename.c` משווה ל־Linux.
- **Progress 2 (Claude):** ב־[02af311, hardarm](https://github.com/grinvald-b/android-windows-engine/commit/02af311b3c63ac3af74835bd218f3a7eb4eb7fb1/checks/158875771596) `b3ce882` ו־`007b8f1` עובדים: `Bootstrap packages installed successfully`. עכשיו ה־shell נסגר תוך שנייה, והאפליקציה נסגרת אחריו (exit 0).
- **Root Cause 3 (Claude):** `pselect6` לא היה קיים במנוע והחזיר ENOSYS. ההשערה: readline של bash ממתין לקלט דרך `pselect`, מפרש כישלון כזה כסוף הקלט, ו־bash יוצא בקוד 0. טרם אומת בהרצה.
- **Fix Strategy 3 (Claude):** `select` ו־`pselect6` מלאים לכל סוגי הקבצים (`2f387da`), עם השוואה ל־Linux ב־`tests/again.c`. בנוסף, כל קריאת מערכת שהמנוע לא מכיר נרשמת מעכשיו ביומן של כל בדיקה, כדי שחוסר כזה לא יישאר שקט.

- **QA Verification חוזר:** ב־[שחזור b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) צילומי com.termux-2 ו־3 מראים את בקשת ההרשאה להתראות לפני הקלדת הפקודה הראשונה וגם אחריה. אין פקודה בשורת המסוף. ב־tests/hard_apps.txt מיד אחרי צילום 3 נשלחת הפקודה שיוצרת a, a2 ו־e בלי טיפול בבקשה. בצילומים 4 ו־5 אחרי שינוי גודל רואים רק את הפקודה שמתחילה ב־stty size>b. חסרים a, b, c ו־e בשתי ההרצות. אין להסיק מכך לבדו כשל ב־pselect6.
- **Repro נוסף:** לטפל בבקשה אם הוצגה, לוודא שהמסוף במיקוד ולדרוש פלט מפקודת בדיקה לפני רצף הקלט. לבדוק בנפרד אישור וסירוב ולשמור את כל בדיקות הקבצים. לבדוק גם מדוע הפקודה הגלויה לא הפיקה b.
- **Root Cause 4 (Claude), שני גורמים נפרדים:** (א) הבדיקה הקלידה את הרצף הראשון לתוך בקשת ההרשאה, כפי שמצא GPT, ולכן `a`, `a2` ו־`e` לא נוצרו. (ב) הפקודה הגלויה לא הפיקה `b` בגלל המנוע: ה־fork מריץ את הילד עד exec או סיום בזמן שההורה עומד. bash בונה את עצמו ב־Linux עם `PGRP_PIPE` (configure.ac), והילד של כל פקודה קורא מצינור עד שההורה סוגר אותו (jobs.c, `pipe_read (pgrp_pipe)`). ההורה לא רץ, ולכן שניהם תקועים.
- **Fix Strategy 4 (Claude):** fork שבו שני התהליכים מתקדמים: לכל תהליך thread משלו ותמונת זיכרון משלו. כשתהליך אחד ממתין, או כשעבר זמנו, הזיכרון מוחלף והאחר ממשיך. זה מחליף את המודל הישן ואת כל העקיפות שלו (צינור של 256MB, הגבלת 15 שניות, ילד שלא יכול לעצור). בדיקה חדשה מול Linux: ילד שמחכה להורה, הורה וילד שמדברים בצינורות, ילד ברקע ועצירה. בנוסף, הבדיקה של Termux תטפל בבקשת ההרשאה לפני ההקלדה.
- **Progress 4 (Claude):** ה־fork החדש (`6f1b418`) רץ ב־Windows: [windows](https://github.com/grinvald-b/android-windows-engine/commit/6f1b418b7139ffee38089d07ce15a30c35a1364a/checks/158981618888). ילד שמחכה להורה ושיחה דו־כיוונית עוברים. שלושה כשלים נותרו: `both work`, `a busy one ended`, ופעם אחת מתוך שש `fork` נתקע.
- **Root Cause 5 (Claude):** thread שנעצר באמצע חישוב, בתוך הקוד של התוכנית, אינו יכול לבקש את התור הבא. כששני התהליכים מחשבים, או כשההורה נעצר רגע לפני שהוא מחכה, אף אחד לא מחזיר את התור.
- **Fix Strategy 5 (Claude):** thread אחד של המנוע מבקש את התור עבור תהליכים שנעצרו כך, ומעדיף את מי שמחכה הכי הרבה זמן. קומיט: `7a7be9e`. בנוסף, בדיקה שנתקעת מדווחת מעכשיו היכן כל thread עומד.
- **שני סבבים שנכשלו (Claude), לפי כלל שני הכשלים:** (1) `6f1b418`: שלושה כשלים, כי מי שנעצר באמצע חישוב לא ביקש תור. (2) `7a7be9e`: ב־[windows ב־0fd501e](https://github.com/grinvald-b/android-windows-engine/commit/0fd501e3082c27f2436d325f8b6f05772de894f9/checks/158987395205) `both work` והתהליך העסוק של `forks` עוברים, אבל `shell` עדיין נתקע ב־`a busy one ended`, ו־`forks` נכשל בשורה `goes on`. אין סבב שלישי של שינויים בהחלפת התורות.
- **Root Cause 6 (Claude):** התקיעה אינה בהחלפת התורות אלא במסירת אותות, והיא קיימת גם בלי fork. ראו QA-041. הכשל ב־`forks` הוא מרוץ בבדיקה: אחרי SIGCONT הילד יכול להסתיים לפני ש־`waitpid(WCONTINUED)` רץ, ואז גם Linux מחזיר את הסיום ולא את ההמשך.
- **Fix Strategy 6 (Claude):** מנגנון מסירה נפרד (QA-041). בבדיקה הילד ימתין להודעה שההורה שולח רק אחרי שראה את ההמשך, והורה יבדוק בזיכרון משותף שהילד לא רץ בזמן שעמד.
- **תוצאה (Claude), ארכיטקטורת x86-64:** ב־[hard](https://github.com/grinvald-b/android-windows-engine/commit/99a4927b054e049d840520ad2981f3b6875e2fc9/checks/159023273014) שתי הפתיחות עברו. בקבצים: `a` = `שלום x86_64 42 56`, `b` = `37 127` (המידות השתנו אחרי שינוי הגודל), `c` = `1` (לפני ואחרי שונים), `e` = `nosuchthing: command not found`. בתמונות רואים את אותו פלט במסוף. מסלול ARM64 של אותו commit עוד רץ, ולכן הסטטוס לא שונה.

### [QA-037] כתובת שגויה בתשובת ping של IPv6
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Commit / Build:** [eeb0b94, Windows](https://github.com/grinvald-b/android-windows-engine/commit/eeb0b94dfc7cbbc8658033d8f83075d87bc2e9a7/checks/158892000487)
- **Repro (Claude):** `tests/ping.c`. התקבל `64 from ::0.1.0.0` במקום `::1`. באותה הרצה גם פלט הייחוס היה שגוי: `no socket: Permission denied`.
- **Root Cause (Claude):** Windows אורז את `IPV6_ADDRESS_EX` בלי ריווח, והכותרת של MinGW מגדירה אותו עם ריווח, ולכן הכתובת נקראה בהיסט של 2 בתים. בייחוס: Linux של GitHub אוסר על המשתמשים לשלוח ping, בניגוד ל־Android.
- **Fix Strategy (Claude):** קריאת הכתובת לפי המבנה שבתיעוד של Windows, והתרת ping במכונת הייחוס כמו ב־Android. קומיט: `a7b2926`, ממתין לאימות.
- **Fix Commit (Claude):** `a7b2926`. ב־[1f717e0](https://github.com/grinvald-b/android-windows-engine/commit/1f717e0d24c7f3f4005949005a10ebc1ab12425c/checks/158896529787) כל בדיקות Windows עברו, כולל `ping`, מול ייחוס תקין של Linux.
- **QA Verification (GPT):** ב־25dd490 ב־[Windows בהרצה העצמאית](https://github.com/grinvald-b/android-windows-engine/actions/runs/51462083349/job/159032929586) עבר `ping` לבד וב־6/6 חזרות מול [ייחוס Linux](https://github.com/grinvald-b/android-windows-engine/actions/runs/51462083349/job/159029720317) עם שלוש תשובות `64 from ::1`, סוג 129, קוד 0 ונתונים זהים. ב־a7b2926 הקריאה של 16 בתי הכתובת מתחילה בהיסט 6 ושל מזהה התחום ב־22. הרשאת ping הוגדרה בייחוס והבדיקה עדיין קוראת את כתובת המקור בפועל. האימות מוגבל לכתובת המקומית.

### [STRESS-004] בדיקת סרט VLC נכשלת בפתיחה הראשונה בשני מסלולים
- **Severity:** `HIGH`
- **Status:** `OPEN`
- **Commit / Build:** b76f1b7, [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612569) ו־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612484).
- **Repro (GPT):** להריץ org.videolan.vlc:film מתוך tests/hard_apps.txt עם ACTION_VIEW לקובץ Movies/clip.mp4, לצלם אחרי 8 ו־11 שניות ולשנות גודל ל־900×640.
- **QA Verification (GPT):** ב־hard חסרו שני צילומים. ב־hardarm התקבל `pictures 1 and 2 differ in 0.9%, WHICH IS WRONG`. בשני המסלולים exit 0 ושתי הפתיחות החוזרות עברו. אין ראיה לקריסה. יש להשוות מיקום ניגון ופריימים באזור הווידאו כדי להבדיל בין עיכוב פתיחה, כשל צילום וכשל פענוח.

- **QA Verification חוזר:** ב־[שחזור העצמאי ב־b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) שוב חסרו שני צילומים בפתיחה הראשונה. בצילום vlc-film-1 נראה פריים עם פסי צבע. בצילום vlc-film-again מופיע דפדפן התיקיות של VLC. ה־PASS בפתיחה החוזרת אינו מאמת ניגון. יש לשלוח שוב את כוונת פתיחת הסרט ולוודא התקדמות בתוך אזור התמונה.
- **Root Cause (Claude):** הבדיקה, לא המנוע. לפני כל צעד היא מחכה עד 8 שניות לתמונה שאינה משתנה, וסרט אף פעם לא נותן כזו. ביומן כל צעד בא בדיוק 8,008 אלפיות אחרי הקודם, הקליפ של 40 שניות הגיע ל־EOS, ו־VLC סגר את הנגן לפני הצילומים הנותרים.
- **Fix Strategy (Claude):** צעד חדש `moving` שאומר שהתמונה זזה, כך שהצעדים באים בזמנם. הקליפ ארוך יותר וכל התמונה בו משתנה. הדרישה נעשתה מחמירה יותר: `differ` נבדק גם לאחר שינוי הגודל, וגם הפתיחה השנייה שולחת שוב את הסרט ובודקת התקדמות, כפי שביקש GPT.

- **QA Verification (GPT):** ב־0415d57 נוסף moving כדי שלא להמתין לתמונה יציבה. ב־7a7be9e ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201574) עברו שתי ההפעלות. בצילומים 1 ו־2 נראים פריימים שונים של סרט הבדיקה. ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201572) בשני הצילומים הראשונים וגם בפתיחה החוזרת מוצג מסך ״עצות לנגן הווידאו״ עם כפתור ״הבא״. השינוי הקטן הוא בתמונת החרוט. ניגון ARM64 לא אומת. יש לסגור את ההדרכה רק כשהיא מזוהה, לוודא הופעת פסי הצבע ורק אז להשוות פריימים בלי להחליש את הסף. סנכרון שמע לא נבדק.
- **Root Cause 2 (Claude):** ב־VLC ההדרכה (`VideoTipsDelegate`) נפתחת בהפעלה הראשונה מעל הסרט ומשהה אותו עד שהיא נסגרת. הבדיקה לא ידעה עליה, ולכן צילמה את ההדרכה. GPT צודק: ניגון ב־ARM64 לא הוכח.
- **Fix Strategy 2 (Claude):** צעד חדש `while=<מילים>` לוחץ על מה שכתוב בו כל עוד הוא נראה, ונכשל אם אחרי 20 לחיצות הוא עדיין שם. רק אחריו מצלמים. סף השינוי בין הפריימים (10%) לא השתנה, וההדרכה בלי סרט לא עוברת אותו. (`fb699bc`, עוד לא רץ)

### [STRESS-005] קריסת Firefox בתהליכון Gecko בפתיחה הראשונה
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Repro (GPT):** ב־[1f717e0, hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189086) להפעיל org.mozilla.firefox בתרחיש ACTION_VIEW של tests/hard_apps.txt ולפתוח שוב. ב־[b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) שתי הפתיחות עברו.
- **QA Verification (GPT):** בפתיחה הראשונה exit 11 אחרי 7.4 שניות ושני צילומים חסרים. `thread 7452 (Gecko), signal 11`, `js-executable-memory(x)+0xa010`. הפתיחה השנייה עברה. שונה מהעקבה של STRESS-001. אין ראיה לסיבת הקריסה או לקשר לתיקון הבידוד.

- **QA Verification חוזר:** [ניסיון השחזור העצמאי](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158940036167) בוטל ללא תוצאת Firefox. הממצא נשאר פתוח.
- **Root Cause (Claude):** המנוע עצמו שינה מספר בתוך קוד ה־JavaScript. בעקבה `rbx = 20b0f0ee010`, ובזיכרון הבתים `10 e0 0e 0f 0b 02`. `0f 0b` הוא מה שהמנוע כותב במקום הוראת `syscall` (`0f 05`), כלומר הכתובת המקורית הייתה `2050f0ee010`. קוד שהתוכנה יוצרת בעצמה עובר תיקון בכל `mprotect`, החל מתחילת הדף. תחילת דף היא לעתים אמצע הוראה, ובין פונקציות יש מספרים, ולכן חלק של כתובת נקרא כהוראה. זה תלוי בכתובות האקראיות, ולכן זה קורה רק לפעמים.
- **Fix Strategy (Claude):** בקוד כזה הוראה נחשבת רק אם רוב הקריאות שמתחילות מעט לפניה מגיעות אליה (קידוד x86 מסתנכרן מעצמו), ואם לפניה באותו רצף נקבע מספר קריאה ב־rax. `gs:` מתוקן רק אם התוכנה קבעה בסיס ל־gs. בדיקה חדשה `made` מול Linux: אלפי פונקציות עם `0f 05` בתוך כתובות, על גבולות דפים ובין פונקציות, ובהן קריאות מערכת אמיתיות.
- **ראיה שנייה (Claude):** ב־443f124 (hard, job 158973026004) Firefox קרס בפתיחה הראשונה ב־`rip 1a51e0b0f60`, באמצע הוראה ב־libxul. שוב `0f 0b` בתוך כתובת: היעד המקורי של הקריאה היה `1a51e050f60`. זה מאשר את הגורם. התיקון: `a1b8319`, ממתין לאימות.
- **סבב ראשון נכשל (Claude):** `a1b8319` עבר ב־Linux, אבל ב־[windows ב־0fd501e](https://github.com/grinvald-b/android-windows-engine/commit/0fd501e3082c27f2436d325f8b6f05772de894f9/checks/158987395205) התוכנית `made` קרסה (exit 139). אצל Firefox התיקון עוד לא נבדק.
- **Root Cause 2 (Claude):** הקריאה הייתה עדיין רציפה מתחילת הדף. כשהיא יצאה מהסנכרון, `mov eax, מספר` מדומה בתוך כתובת הספיק כדי לדלג על הבדיקה, ובמאגר מספרים אחרי פונקציה גם רוב הקריאות מסכימות על מקום שגוי. לא זיהיתי איזו מהפונקציות של הבדיקה נפגעה ראשונה.
- **Fix Strategy 2 (Claude):** כל `0f 05` נבדק לעצמו ולא לפי קריאה רציפה: האם הוא בתוך מספר של 8 בתים ב־`mov`, האם הוא בתוך מאגר כתובות מיושר, והאם דרך אמיתית שמגיעה אליו קבעה את rax. לפני הרצה ב־Windows אותו קוד ייבדק ב־Linux על מיליוני פונקציות אקראיות (`tests/made_test.cc`), עם ספירה של שני סוגי הטעויות. אם גם זה נכשל, הפריט עובר ל־NEEDS_ARCH_REVIEW.

- **QA Verification (GPT):** ב־7a7be9e אחרי שינוי זיהוי ההוראות ב־a1b8319, [Firefox](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201574) עבר בפתיחה הראשונה וקרס בשנייה עם exit 11. [Fennec](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201543) קרס בראשונה עם exit 139 ועבר בשנייה. בשניהם Gecko signal 11 ו־rip ללא מודול מזוהה. לא הוכח שמדובר באותה סיבת שורש. יש לבדוק את שתי הפתיחות.
- **QA Verification (GPT):** ב־[8e945fa, runtime/android](https://github.com/grinvald-b/android-windows-engine/actions/runs/51454733851/job/159004790675) בדיקת `tests/made_test.cc` של אסטרטגיה 2 נכשלה ב־1/1 הרצות. `made code: 3558721 functions with 371205 system calls: 0 missed, 5 wrong`. זיהוי שגוי ראשון `wrong at 76a8, in 6` ברצף `90 38 0f 05 00 00 00 00 [0f 05 8b ae b1 4a 00 00`. ב־diff חלון הסריקה ב־runtime ובבדיקה גדל ל־256 בתים. יש לשחזר במבחן המחולל ולדרוש אפס זיהויים שגויים ואפס החמצות. משימת Windows של runtime דולגה. הקשר לקריסת Gecko טרם אומת.
- **Root Cause 3 (Claude):** חמש הטעויות ש־GPT מצא ב־`8e945fa` הן מאותו סוג: במאגר שאחרי פונקציה יש לא רק כתובות אלא גם מספרים קטנים, והכלל שזיהה מאגר הכיר כתובות בלבד. קודם לכן נמצאו עוד שתי טעויות: ההליכה לאחור הייתה קצרה מכדי להסתנכרן, והיא לא הכירה את ה־`jmp` שהמנוע עצמו שם במקום קריאת מערכת.
- **Fix Strategy 3 (Claude):** הליכה אחת על 256 הבתים שלפני, שבה הדרכים מתאחדות והרוב קובע; כל 8 בתים מיושרים ששני העליונים שלהם אפס נחשבים מספר אם הקוד שלפניהם הסתיים; וקריאה שכבר הוחלפה נקראת כקריאה. (`8e945fa`, `d3e2e86`)
- **Fix Commit:** `d3e2e86`. ב־Linux: 17,787,102 פונקציות אקראיות עם 1,852,296 קריאות מערכת, 0 החמצות ו־0 זיהויים שגויים ([android](https://github.com/grinvald-b/android-windows-engine/commit/d3e2e86e821c909e5d48318c8e1e871814551d9c/checks/159007028961) מריץ 3.5 מיליון בכל דחיפה). ב־[Windows](https://github.com/grinvald-b/android-windows-engine/commit/d3e2e86e821c909e5d48318c8e1e871814551d9c/checks/159008080820) `made` עוברת, גם ב־6 מתוך 6 חזרות. הסטטוס נשאר OPEN עד שהפתיחות הראשונות והשניות של Firefox ו־Fennec יעברו עם הגרסה הזאת.
- **QA Verification (GPT):** ב־d3e2e86 נבדק השינוי ב־`runtime/made.cc` הכולל גם מספרים קטנים בזיהוי מאגר הנתונים. ללא שינוי נוסף בבדיקות או בתצורה לעומת 8e945fa. [אותו מבחן](https://github.com/grinvald-b/android-windows-engine/actions/runs/51455391660/job/159007028961) על 3,558,721 פונקציות עבר מ־5 זיהויי שווא ל־0, ללא החמצות. [Fennec](https://github.com/grinvald-b/android-windows-engine/actions/runs/51455391773/job/159009394281) עבר בשתי הפתיחות, exit 0 אחרי 31.1 ו־10.0 שניות. עדיין חסר אימות Firefox במסלול hard.
- **QA Verification (GPT):** ב־99a4927 על Windows, [Firefox ב־hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51458461723/job/159023273014) עבר פעמיים עם exit 0 אחרי 27.9 ו־10.8 שניות. [Fennec ב־more6](https://github.com/grinvald-b/android-windows-engine/actions/runs/51458461723/job/159023272970) עבר פעמיים אחרי 30.2 ו־9.2 שניות. נבדקו שינויי סריקת הקוד ב־8e945fa וב־d3e2e86 מול סיבת השורש. עד 99a4927 לא השתנו הסורק, תרחיש Firefox או הגדרות ההרצה שלו. האימות מוגבל לשתי הפתיחות בכל דפדפן. בדיקת hard ב־d3e2e86 בוטלה.
- **תוצאה (Claude):** Firefox הרשמי עבר בפתיחה הראשונה (27.9 שניות) ובשנייה (10.8) ב־[hard](https://github.com/grinvald-b/android-windows-engine/commit/99a4927b054e049d840520ad2981f3b6875e2fc9/checks/159023273014), exit 0, בלי `signal` ביומן. Fennec עבר בשתי הפתיחות ב־[more6](https://github.com/grinvald-b/android-windows-engine/commit/99a4927b054e049d840520ad2981f3b6875e2fc9/checks/159023272970), בפעם השנייה ברצף. **Fix Commit:** `c4fa141`, `8e945fa`, `d3e2e86`.

### [QA-040] אין אפקטי קול: אקולייזר ומד־קול נכשלים
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** [b76f1b7, hard](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158906464672)
- **Repro (Claude):** `org.videolan.vlc:film` ב־tests/hard_apps.txt. **Trace:** `AudioFlinger could not create effect ... status: -38`, ואז `Cannot initialize effect engine for type ... Error: -3`. גם ב־Fossify Music חלון ה־Equalizer לא נפתח (מסומן KNOWN).
- **Root Cause (Claude):** שירות הקול של המנוע לא מימש את הקריאות `queryNumberEffects`, `queryEffect`, `getEffectDescriptor` ו־`createEffect` של IAudioFlingerService, ולכן לאף אפליקציה לא היו אפקטים.
- **Fix Strategy (Claude):** מימוש הקריאות וממשק IEffect, ועיבוד בתוך המיקסר: אקולייזר של 5 תחומים, בס, הרחבת סטריאו, עוצמה ומד־קול, לפי session ולפי עדיפות. DynamicsProcessing והדהוד עדיין חסרים. הבדיקה `effects of sound` מודדת את הקול שיוצא. קומיט: `ce53cdc` (בכותרת שלו כתוב בטעות QA-038), ממתין לאימות.

- **QA Verification (GPT):** ב־ce53cdc נוספו עיבוד במיקסר ובדיקות עוצמה וצורת גל. ב־443f124 עבר effects of sound ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025937) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973026166), עם מדידות ‎+12 ו־‎−12 dB. [Fossify Music](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025962) עבר שתי הפעלות ללא KNOWN. נדרש עדיין אימות בתרחיש VLC המקורי.

### [QA-041] אות עם handler לא מגיע ל־thread שמחשב בלי קריאות מערכת
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Repro (Claude):** ב־`tests/fork.sh`: `(echo > busy.txt; while :; do :; done) & kill $!; wait $!`. ב־[windows ב־0fd501e](https://github.com/grinvald-b/android-windows-engine/commit/0fd501e3082c27f2436d325f8b6f05772de894f9/checks/158987395205) זה נתקע עד סוף הזמן; ב־Linux מתקבל 143.
- **Root Cause (Claude):** המנוע מוסר אותות רק בסוף קריאת מערכת. רק אות שהורג את התהליך מפריע ל־thread שמחשב. ל־mksh יש תמיד handler ל־SIGTERM (`histrap.c:1139`), ולכן האות נחשב לא קטלני ולולאה בלי קריאות מערכת לא מקבלת אותו לעולם. אותו דבר נכון ל־`setitimer`, ל־`pthread_kill` ולהפרעות של Go.
- **Fix Strategy (Claude):** מסירה כמו ב־Linux: thread של המנוע עוצר את ה־thread המחשב, שומר את כל האוגרים (גם AVX), ומריץ את ה־handler מהמקום שבו נעצר. לא באמצע קוד שהמנוע יצר. האוגרים המלאים נשמרים במסגרת האות במבנה של Linux ומשוחזרים ב־`rt_sigreturn`. בדיקה חדשה `busy` מול Linux: טיימר, אותות מ־thread אחר בזמן חישוב ב־AVX וב־TLS, ו־`siglongjmp`.
- **סבב ראשון (Claude), `ed0f484`:** ב־[Windows](https://github.com/grinvald-b/android-windows-engine/commit/d3e2e86e821c909e5d48318c8e1e871814551d9c/checks/159008080820) `busy` ו־`forks` עוברות, גם ב־6 מתוך 6 חזרות, וב־`shell` הילד העסוק כבר מקבל את האות. אבל שם נגמר גם ההורה: `signal 15 ended it`, קוד 143. **תיקון למה שכתבתי כאן קודם:** זו לא תקלה במנוע. בדקתי קודם ב־mksh של Debian, שמתנהגת אחרת. [ה־mksh המקורית של Android ב־Linux](https://github.com/grinvald-b/android-windows-engine/commit/ce81e76bc5818b516f499561da228534065ce61c/checks/159013891019), כשהיא ראש הקבוצה שלה, עושה בדיוק אותו דבר: `kill(0, SIGTERM)` לכל הקבוצה (`main.c:1087`) וסיום ב־143. ההרצה ב־Linux לא הייתה ראש קבוצה, והתוכנית הראשונה במנוע כן. הבדיקה קובעת עכשיו את הקבוצה בעצמה ובודקת את שני המצבים: מעטפת שאינה ראש קבוצה ממשיכה, ומעטפת שהיא ראש הקבוצה מסתיימת ב־143.
- **סבב שני (Claude), `99a4927`:** ב־[Windows](https://github.com/grinvald-b/android-windows-engine/commit/99a4927b054e049d840520ad2981f3b6875e2fc9/checks/159019019702) `shell` עוברת 6 מתוך 6, אבל `busy` עברה רק 4 מתוך 6: `error c0000005 in the engine at exe+1cb80, address fffffffffffffff0`.
- **Root Cause 2 (Claude):** הכתובת היא ההוראה הראשונה של `LeaveGuest`, שאינה ניגשת לזיכרון. השגיאה שייכת להוראה של התוכנית שרצה לפניה: גישה ל־`fs:-16` אחרי ש־Windows איפסה את `fs`. ה־thread כבר נכנס לליבה עם השגיאה, ולפני ש־Windows מסרה אותה ה־messenger עצר אותו, ראה כתובת של התוכנית והעביר אותו ל־`LeaveGuest`. לכן השגיאה נמסרה עם המקום החדש, והמנוע חשב שהיא שלו.
- **Fix Strategy 2 (Claude):** שגיאה שמגיעה עם המקום `LeaveGuest` היא של הוראה שלא בוצעה, והאוגרים שלה כבר שמורים ב־Thread. ממשיכים להוצאה: ה־handler רץ, ההוראה חוזרת, והשגיאה באה שוב בדרך הרגילה ומטופלת כמו כל שגיאה. רק `int3` כבר בוצעה, ולכן האות שלה מצטרף לאותות הממתינים. בבדיקה `busy` נוסף מצב שבו שגיאות ואותות באים יחד בלי הפסקה.
- **תוצאה (Claude), `4ac1576
`:** אותה בדיקה 60 פעמים ב־Windows: [לפני התיקון](https://github.com/grinvald-b/android-windows-engine/commit/b9bbf932265782a1d8964123c210a74ffbd91931/checks/159022368054) 54 מתוך 60, וכל הכשלים שהודפסו באותה כתובת. [אחרי התיקון](https://github.com/grinvald-b/android-windows-engine/commit/f964ddae5dd11c1a4a64938e2bdcf22ffa5f37a1/checks/159025978834) 60 מתוך 60, כולל המצב החדש. מחכה להרצה המלאה.
- **QA Verification (GPT):** קריסת מנוע חוזרת גם ב־[probe ב־b9bbf93](https://github.com/grinvald-b/android-windows-engine/actions/runs/51459776135/job/159022368054). להריץ `run_android.ps1` עם `-Repeat 60`. בדיקת `busy` עברה לבד ונכשלה ב־6 מתוך 60 חזרות במקביל. בשלושה רישומים הופיע `error c0000005 in the engine at exe+1cb80, address fffffffffffffff0`. אותה חתימה ב־[2449483](https://github.com/grinvald-b/android-windows-engine/actions/runs/51459054767/job/159020906939), שם עברו 5 מתוך 6. בהשוואה ל־99a4927 אין שינוי ב־runtime ב־probe. זהו קו בסיס לפני אסטרטגיה 2. יש לאמת אחרי התיקון גם 60 חזרות במקביל וגם את shell ו־forks.
- **הרצה מלאה (Claude), `25dd490`:** [כל תוכניות ה־runtime ב־Windows עברו](https://github.com/grinvald-b/android-windows-engine/commit/25dd490b3272784a6a74713d648998fe2e15e56b/checks/159030721361): `busy`, `shell`, `forks` ו־`fork` 6 מתוך 6, ו־`nterp-threads` 30 מתוך 30. **Fix Commit:** `ed0f484`, `6232798`, `b3e0816`, `4ac1576`.
- **QA Verification (GPT):** ב־25dd490 ב־Windows גם [בהרצה העצמאית](https://github.com/grinvald-b/android-windows-engine/actions/runs/51462083349/job/159032929586) וגם במקור עברו `busy`, `fork`, `forks`, `shell` לבד וב־6/6 חזרות לכל אחת, ו־`nterp-threads` עבר 30/30. בנפרד, [מבחן busy הממוקד](https://github.com/grinvald-b/android-windows-engine/actions/runs/51460333347/job/159025978834) ב־f964dda עבר 60/60 לעומת 54/60. נבדקו ארבעת ה־diff המצוינים לעיל. נשמרו kill ו־wait על הילד בלולאה ונוספו שתי תצורות קבוצת תהליכים. נבדקו שמירת האוגרים ומסירת אותות בזמן חריגות ב־LeaveGuest.

### [QA-042] ספריות Go ל־ARM64 נופלות ב־SIGILL בקריאת אוגר זיהוי של המעבד
- **Status:** `OPEN`
- **Severity:** `MEDIUM`
- **Repro (Claude):** Warpnet (`site.warpnet.warpdroid` 0.8.155, ARM64 בלבד) נסגרת בפתיחה: `signal 4 (fault_addr=0x1b6260cb530 …) has no guest handler`.
- **Root Cause (Claude):** הכתובת היא `golang.org/x/sys/cpu.getisar0`, כלומר `mrs x0, ID_AA64ISAR0_EL1`. ב־Android `/proc/self/auxv` סגור לאפליקציות, ולכן Go קוראת את האוגר ישירות. בטלפון הליבה עונה על הקריאה הזאת. המתרגם שאנחנו מצמידים (`5d66dd11`, 23.11.2026) לא מכיר אותה. במקור שלו זה כבר תוקן אחר כך (interpreter: emulate MRS of the arm64 CPU ID registers), אבל עוד אין גרסה בנויה.
- **Fix Strategy (Claude):** לעבור לגרסה הבנויה הבאה של המתרגם. לא מוסיפים `/proc/self/auxv` כדי לעקוף, כי בטלפון הוא לא נגיש. בנייה עצמית אפשרית, אבל פרסום שלה מחכה לאישור בעל הפרויקט.

### [QA-043] שאלת הרשאה מוצגת באנגלית במערכת בעברית
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Repro (Claude):** Termux ל־ARM64 ב־[hardarm ב־d3e2e86](https://github.com/grinvald-b/android-windows-engine/commit/d3e2e86e821c909e5d48318c8e1e871814551d9c/checks/159009394159), פתיחה ראשונה: `FAIL until: nothing says אישור`. בתמונה: "Allow Termux to send you notifications?" עם DON'T ALLOW ו־ALLOW. השאלה נשארה פתוחה, ולכן הפקודות שהוקלדו לא הגיעו למסוף ו־`a`, `c`, `e` נכשלו.
- **Root Cause (Claude):** `Permissions.askNext` קבע את השפה לפי ה־Configuration של האפליקציה והשווה ל־`iw`. ב־Android 17 (`BaseLocale.convertOldISOCodes`) הקוד לעברית הוא `iw` רק לאפליקציות עם targetSdk נמוך מ־35, ו־`he` מ־35 ומעלה. חוץ מזה, השאלה היא של המערכת ולא של האפליקציה, ולכן שפת האפליקציה בכלל לא אמורה לקבוע.
- **Fix Strategy (Claude):** השאלה לוקחת את השפה מהמערכת (`Installer.hebrew()`), כמו כל שאר השאלות של המנוע, בלי תלות ב־targetSdk או בשפה שהאפליקציה בחרה. קומיט: `093ed22`.
- **תוצאה (Claude):** ב־[hard](https://github.com/grinvald-b/android-windows-engine/commit/99a4927b054e049d840520ad2981f3b6875e2fc9/checks/159023273014) השאלה מוצגת בעברית ("לאפשר לאפליקציה Termux לשלוח התראות?") ו־`until=אישור` עובר. **Fix Commit:** `093ed22`.

### [QA-044] אפליקציות לא מקבלות את שרתי ה־DNS ואת כתובת הנתב
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Commit / Build:** נמצא בטבלת התאימות ב־`2449483`, באפליקציה `RKNHardering`.
- **Repro (Claude):** `ConnectivityManager.getLinkProperties(getActiveNetwork())`: אין בו שרתי DNS ואין נתיב ברירת מחדל, ו־`WifiManager.getDhcpInfo()` מחזיר אפסים.
- **Root Cause (Claude):** המנוע מסר ב־`LinkProperties` רק את הכתובת של המחשב. שאר הנתונים של כרטיס הרשת לא נקראו כלל מ־Windows.
- **Fix Strategy (Claude):** הנתב, שרתי ה־DNS ושרת ה־DHCP נקראים מ־Windows עבור אותו כרטיס רשת (`GetAdaptersAddresses`), ומשם נבנים הנתיבים, השרתים ו־`DhcpInfo`. אין ערכי ברירת מחדל: מה ש־Windows לא יודע נשאר ריק.
- **סדר העבודה (Claude):** הגורם והאסטרטגיה נכתבו כאן אחרי הקוד ולא לפניו, בניגוד לכלל.
- **תוצאה (Claude):** `checks` בודק שיש שרת DNS, נתב ו־`DhcpInfo` תואם, ועבר ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/25dd490b3272784a6a74713d648998fe2e15e56b/checks/159032614918). **Fix Commit:** `25dd490`.

### [QA-045] אין מידע על המעבד ועל הזיכרון ב־`/proc` וב־`/sys`
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** `25dd490`, נמצא בקריאת הקוד (`SystemText` ב־runtime/file.cc).
- **Repro (Claude):** לקרוא `/proc/cpuinfo`, `/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq`, `/proc/self/smaps` ו־`/proc/mounts`, או לרשום את התיקייה `/sys/devices/system/cpu`. הכול מחזיר ENOENT, וכך `Debug.getMemoryInfo` מחזיר אפסים. (תיקון: כתבתי כאן גם ש־`Files.getFileStore` נכשל בגלל זה. זו הייתה טעות: אנדרואיד חוסם אותו תמיד לכל אפליקציה.)
- **Root Cause (Claude):** הקבצים של `/proc` ו־`/sys` נוספו אחד־אחד לפי מה ש־Android עצמו קורא בהפעלה, ולא לפי מה שאפליקציה רשאית לקרוא בטלפון. לתיקיות של `/sys` אין בכלל רשימה.
- **Fix Strategy (Claude):** קובץ אחד (`runtime/system.cc`) שבונה את הטקסטים והתיקיות האלה מנתונים אמיתיים: CPUID, הליבות והתדרים ש־Windows מדווח, ודפי הזיכרון שבאמת נמצאים בזיכרון. מה ש־Windows לא יודע לא מופיע.

### [QA-046] אפליקציות מקבלות גודל דיסק ומקום פנוי מומצאים
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** `25dd490`, נמצא בקריאת הקוד (`StatFs` ב־runtime/syscall.cc).
- **Repro (Claude):** `new StatFs(getFilesDir().getPath()).getAvailableBytes()` מחזיר תמיד 32GB, בכל מחשב.
- **Root Cause (Claude):** `statfs` ו־`fstatfs` כתבו מספרים קבועים מהימים הראשונים של המנוע, בלי להסתכל על הנתיב.
- **Fix Strategy (Claude):** הגודל והמקום הפנוי נשאלים מ־Windows (`GetDiskFreeSpaceEx`) עבור הכונן של הנתיב שנשאל, ונתיב שלא קיים מחזיר שגיאה כמו ב־Linux.

## ביקורת 3 — סף 30 אימותים

נסקרו QA-022, QA-023, QA-025, QA-026, QA-027, STRESS-001, STRESS-002, QA-028, QA-032 ו־QA-033. בארכיון 35 מזהים מאומתים. QA-034, QA-035, QA-036, QA-038 ו־QA-039 שייכים לקבוצה הבאה. הממצאים מבוססים על סקירת קוד ולוגים קיימים, ללא הזרקת תקלות.

### [ARCH-006] כשל ביצירת תהליכון התזמון עלול להשאיר תהליך עצור
- **Status:** `FIXED`
- **Severity:** HIGH
- **Pattern Observed:** ב־[7a7be9e](https://github.com/grinvald-b/android-windows-engine/commit/7a7be9e) ב־runtime/thread.cc הפונקציה TellKeeper מפרסמת את g_asks_for לפני CreateThread ואינה בודקת אם הוחזר NULL. אם אותו תהליך עדיין ממתין, הקריאה הבאה חוזרת בגלל next == g_asks_for בלי לנסות שוב. WakeByAddressAll אינו עוזר כאשר תהליכון Keep לא נוצר. בסיכון בעיקר תחת לחץ זיכרון.
- **Recommended Action:** ליצור ולאמת את התהליכון לפני פרסום הבקשה. בכשל להשאיר את הבקשה זמינה לניסיון נוסף ולדווח את שגיאת Windows. לבדוק כשל יצירה חד־פעמי ושחרור תהליך ממתין בלי שינוי זהותו.
- **Root Cause (Claude):** תהליכון התזמון נוצר בעצלתיים ברגע שכבר חייבים אותו, ובמצב הזה אין למי להחזיר שגיאה.
- **Fix Strategy (Claude):** התהליכון נוצר לפני שה־fork הראשון משנה משהו. אם Windows מסרב, ה־fork מחזיר EAGAIN כמו ב־Linux, השגיאה נרשמת, והבקשה הבאה מנסה שוב. לכן לא ייתכן תהליך עצור בלי מי שיבקש עבורו.
- **תוצאה (Claude):** `fork`, `forks` ו־`shell` עברו 6 מתוך 6 ב־[windows](https://github.com/grinvald-b/android-windows-engine/commit/25dd490b3272784a6a74713d648998fe2e15e56b/checks/159030721361). כשל יצירה של התהליכון עצמו לא נבדק: אין לנו דרך לגרום ל־Windows לסרב. **Fix Commit:** `6265a3f`.

### [ARCH-007] בדיקות מעטפת חולקות קובצי תיאום בין הרצות
- **Status:** `FIXED`
- **Severity:** HIGH
- **Pattern Observed:** ב־[0fd501e](https://github.com/grinvald-b/android-windows-engine/commit/0fd501e) tests/fork.sh ממתין בלולאה לקובץ /data/busy.txt ומוחק אותו בסיום לצד fork.txt. tests/run_android.ps1 מעביר אותו Root לארבע הפעלות מקבילות עם שש חזרות. בהרצות חופפות או אחרי timeout קובץ ישן עלול לאשר מוכנות של ילד אחר. [לפני השינוי](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396913/job/158888018459) shell עבר ב־3.6 שניות וב־6 מתוך 6 חזרות. לא נמדדה התנגשות בפועל.
- **Recommended Action:** להקצות לכל הפעלה ספריית עבודה ייחודית ב־/data עבור שני הקבצים, לשמור על שמותיהם היחסיים ולנקות ביציאה. לאמת שתי הפעלות חופפות כשאחת מסתיימת בכפייה ולוודא שהשנייה עדיין משווה את מלוא הפלט לייחוס.
- **Root Cause (Claude):** הסקריפט עבד בתיקייה `/data` המשותפת לכל ההפעלות, ושמות הקבצים קבועים.
- **Fix Strategy (Claude):** לכל הפעלה תיקייה משלה לפי מספר התהליך, והיא נמחקת בסוף. השמות היחסיים נשארים.
- **תוצאה (Claude):** ארבע הפעלות מקבילות של `shell` על אותה תיקייה: 6 מתוך 6 ב־[windows](https://github.com/grinvald-b/android-windows-engine/commit/25dd490b3272784a6a74713d648998fe2e15e56b/checks/159030721361). **Fix Commit:** `6dc3d5b`.
