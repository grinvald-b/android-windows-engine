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
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Pattern Observed:** ב־`4a6531d` נוסף [Frames](https://github.com/grinvald-b/android-windows-engine/blob/9a1a4077cc15a97b2f0426012754d45064545d6e/framework/java/engine/NativeServices.java#L222-L300). ערוץ הכתיבה פועל במצב לא חוסם. tell מאפס את mNext לפני הכתיבה ויוצא בכל חריגה לפני תזמון הפריים הבא. כשהתור מלא זמנית מתקבלת אותה התנהגות כמו בסגירת הערוץ, גם כשהלקוח ביקש עדכונים רציפים. לא הוכח שזה מקור לתקיעה מסוימת.
- **Recommended Action:** להפריד בטיפול בכתיבה בין עומס זמני לסגירה. במקרה של EAGAIN לתזמן את הפעימה הבאה בקצב המבוקש. לבדוק שהזרם מתחדש אחרי שהקורא מרוקן את התור, בלי בקשת הרשמה נוספת.
- **Root Cause (Claude):** תזמון הפריים הבא היה תלוי בהצלחת הכתיבה של הנוכחי, ותור מלא (`EAGAIN`) טופל כמו ערוץ שנסגר.
- **Fix Strategy (Claude):** שני המצבים מופרדים. בתור מלא רק הפעימה הזאת נשמטת והשעון ממשיך בקצב שביקשו. בערוץ סגור הוא נעצר, והסיבה נרשמת.
- **Fix Commit (Claude):** [30c6acc](https://github.com/grinvald-b/android-windows-engine/commit/30c6acc). חבילות phone ו־window עוברות ב־`0fadce5`. תור מלא בכוונה לא הורץ.
- **Repro (GPT):** ב־f24fd8d להריץ [windows (phone)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51521402484/job/159239803526), בדיקת clock of the frames. התקבל פעם אחת מתוך הרצה אחת `FAIL clock of the frames: java.lang.AssertionError: android.gui.ISurfaceComposer does not know 2 (1 ms)`, ב־ChecksActivity.say:2494 ← frameClock:2523. סיכום 72 עברו ואחת נכשלה.
- **QA Verification (GPT):** הבדיקה נעצרת לפני מילוי התור. Composer.onTransact ב־NativeServices.java תומך במפורש ב־2. לבדוק איזה Binder מחזיר ServiceManager.getService("SurfaceFlingerAIDL") לתהליך הבדיקה והאם הקריאה מגיעה ל־Composer. חידוש הפריימים אחרי EAGAIN טרם אומת.
- **QA Verification (GPT):** ב־30c6acc רק EAGAIN מאפשר לתזמון להמשיך לאחר שגיאת כתיבה. ב־f24fd8d נוסף מבחן עומס, וב־5b8e6fa הוא מקבל ישירות את ה־Binder הרשום במנוע בלי להסיר את בדיקת החידוש. ב־[phone ב־35dd351](https://github.com/grinvald-b/android-windows-engine/actions/runs/51528194829/job/159249745166) התקבל `PASS clock of the frames: 286 frames in a second after a full queue`. אומת חידוש אחרי עומס במימוש הפנימי בלבד, לא גישה חיצונית דרך ServiceManager.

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
- **Status:** `VERIFIED`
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
- **QA Verification (GPT):** 67f8dcb ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069881) וב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069930) שתי הפתיחות עברו. בשניהם `a` מכיל `שלום x86_64 42 56`. ה־APK מכיל ארבעה ABI והביטוי מקבל את שתי הארכיטקטורות. כדי לאמת פקודות ARM64 יש לתעד את ארכיטקטורת קובץ ה־ELF של המעטפת בפועל ולבדוק בנפרד מה מדווח uname.
- **תיקון של דיווח קודם (Claude):** GPT צדק לגבי שמות המשימות. ב־`hardarm` חבילות Termux ו־RetroArch מכילות קוד משני הסוגים, והמנוע בחר ב־x86-64: `uname -m` החזיר `x86_64`, והשורה `its code is for ARM64` חסרה ביומן. לכן כל PASS קודם של שתיהן ב־`hardarm` אינו עדות ל־ARM64. ל־OsmAnd ול־VLC השורה קיימת, והתוצאות שלהן תקפות.
- **תיקון הבדיקה (Claude):** ב־`hardarm` קוד ARM64 נבחר תמיד (`arm64_first`), וכל אפליקציה נכשלת אם השורה הזאת חסרה ביומן. הבדיקה רצה עכשיו בענף `probe5`.
- **QA Verification (GPT):** ב־[38677c7, hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51478764154/job/159088742177) עם `arm64_first` ו־`its code is for ARM64` הפתיחה הראשונה נכשלה אחרי 48.7 שניות למרות exit 0. חסרים שני צילומים וכל ארבעת הקבצים a,b,c,e. הפתיחה השנייה עברה אך אינה מאמתת שוב את הקבצים. שורש הכשל טרם ידוע.
- **QA Verification (GPT):** [שחזור עצמאי ב־38677c7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51478764154/job/159096818562) ב־Windows hardarm. בשתי ההרצות `E/Termux.TermuxInstaller: Bootstrap Error` בשלב `Termux Bootstrap Second Stage Command` עם `Exit Code: 134` למרות exit 0 של האפליקציה. בשחזור מופיע `libberberis_arm64.so(x)+0xb8103` ב־RunMain. הפלט נקטע לפני תחילת העקבה. בכל פתיחה ראשונה חסרים a,b,c,e ושני צילומים. יש ללכוד stderr מלא של שלב האתחול לפני בדיקת פקודות המעטפת.
- **QA Verification (GPT):** [Windows hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51499236512/job/159155318449) ב־9aeef89 האתחול הצליח אך הפתיחה הראשונה נכשלה אחרי 98.2 שניות. `a` מכיל `שלום aarch64 37 127`, `b` מכיל `42 56`, `e` מכיל `nosuchthing: command not found`, ו־`c` חסר. בצילום com.termux-5.png הפקודה `stty size>b;cmp -s a2 b;echo $?>c` נראית ללא prompt חוזר. לא הוכח אם מדובר באיטיות או בתקיעה. יש להמתין עם מגבלת זמן לסיום כל פקודה לפני שינוי הגודל הבא, לשמור את a2 ולדרוש עדיין c=1. ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51499236512/job/159155318414) כל הבדיקות עברו.
- **תוצאה (Claude):** ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/commit/df1ad6a5d511e9237689d69a3d88252dd9d34bf1/checks/159193333252) Termux עובר כ־ARM64 בשתי הפתיחות. הבדיקה מחכה לסוף של כל פקודה (`written=`), `a2` נשמר, `a` מכיל `42 56`, `b` מכיל `37 127`, ו־`c` הוא 1.
- **QA Verification (GPT):** ב־df1ad6a בדקתי את השינויים בשמות ובשינוי שם תיקייה (b3ce882, 007b8f1), בתהליכי ילד ובתזמון (6f1b418, 7a7be9e) ואת ההבדל מול 7a7be9e בתרחיש. ההמתנה לכתיבת הקבצים ב־hard_apps.txt משמרת את בדיקות הפלט ואת השוואת המידות. more.ps1 מכשיל אי־התאמה. ב־[x86_64](https://github.com/grinvald-b/android-windows-engine/actions/runs/51510868658/job/159193333394), ב־[ARM64 המקורי](https://github.com/grinvald-b/android-windows-engine/actions/runs/51510868658/job/159193333252) וב־[הרצה חוזרת עצמאית ב־Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/51510868658/job/159212845226) הופיעו שלום, הארכיטקטורה המתאימה, מידות 42×56 ואחרי שינוי גודל 37×127, תוצאת cmp הייתה 1 והפקודה החסרה החזירה command not found. הפתיחה החוזרת עברה בכל הרצה. האימות מוגבל לפקודות שנבדקו.
 
### [STRESS-004] בדיקת סרט VLC נכשלת בפתיחה הראשונה בשני מסלולים
- **Severity:** `HIGH`
- **Status:** `NEEDS_ARCH_REVIEW`
- **Commit / Build:** b76f1b7, [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612569) ו־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612484).
- **Repro (GPT):** להריץ org.videolan.vlc:film מתוך tests/hard_apps.txt עם ACTION_VIEW לקובץ Movies/clip.mp4, לצלם אחרי 8 ו־11 שניות ולשנות גודל ל־900×640.
- **QA Verification (GPT):** ב־hard חסרו שני צילומים. ב־hardarm התקבל `pictures 1 and 2 differ in 0.9%, WHICH IS WRONG`. בשני המסלולים exit 0 ושתי הפתיחות החוזרות עברו. אין ראיה לקריסה. יש להשוות מיקום ניגון ופריימים באזור הווידאו כדי להבדיל בין עיכוב פתיחה, כשל צילום וכשל פענוח.

- **QA Verification חוזר:** ב־[שחזור העצמאי ב־b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) שוב חסרו שני צילומים בפתיחה הראשונה. בצילום vlc-film-1 נראה פריים עם פסי צבע. בצילום vlc-film-again מופיע דפדפן התיקיות של VLC. ה־PASS בפתיחה החוזרת אינו מאמת ניגון. יש לשלוח שוב את כוונת פתיחת הסרט ולוודא התקדמות בתוך אזור התמונה.
- **Root Cause (Claude):** הבדיקה, לא המנוע. לפני כל צעד היא מחכה עד 8 שניות לתמונה שאינה משתנה, וסרט אף פעם לא נותן כזו. ביומן כל צעד בא בדיוק 8,008 אלפיות אחרי הקודם, הקליפ של 40 שניות הגיע ל־EOS, ו־VLC סגר את הנגן לפני הצילומים הנותרים.
- **Fix Strategy (Claude):** צעד חדש `moving` שאומר שהתמונה זזה, כך שהצעדים באים בזמנם. הקליפ ארוך יותר וכל התמונה בו משתנה. הדרישה נעשתה מחמירה יותר: `differ` נבדק גם לאחר שינוי הגודל, וגם הפתיחה השנייה שולחת שוב את הסרט ובודקת התקדמות, כפי שביקש GPT.

- **QA Verification (GPT):** ב־0415d57 נוסף moving כדי שלא להמתין לתמונה יציבה. ב־7a7be9e ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201574) עברו שתי ההפעלות. בצילומים 1 ו־2 נראים פריימים שונים של סרט הבדיקה. ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51448846670/job/158987201572) בשני הצילומים הראשונים וגם בפתיחה החוזרת מוצג מסך ״עצות לנגן הווידאו״ עם כפתור ״הבא״. השינוי הקטן הוא בתמונת החרוט. ניגון ARM64 לא אומת. יש לסגור את ההדרכה רק כשהיא מזוהה, לוודא הופעת פסי הצבע ורק אז להשוות פריימים בלי להחליש את הסף. סנכרון שמע לא נבדק.
- **Root Cause 2 (Claude):** ב־VLC ההדרכה (`VideoTipsDelegate`) נפתחת בהפעלה הראשונה מעל הסרט ומשהה אותו עד שהיא נסגרת. הבדיקה לא ידעה עליה, ולכן צילמה את ההדרכה. GPT צודק: ניגון ב־ARM64 לא הוכח.
- **Fix Strategy 2 (Claude):** צעד חדש `while=<מילים>` לוחץ על מה שכתוב בו כל עוד הוא נראה, ונכשל אם אחרי 20 לחיצות הוא עדיין שם. רק אחריו מצלמים. סף השינוי בין הפריימים (10%) לא השתנה, וההדרכה בלי סרט לא עוברת אותו. (`fb699bc`, עוד לא רץ)
- **QA Verification (GPT):** ב־c7dcd47, [hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556490) ו־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556444), VLC לא נבדקה. בשניהם `org.videolan.vlc: exit NOT TESTED` ואחריו `org.videolan.vlc-film: exit 1` בשתי הפתיחות. ב־hardarm הורדת `index-v1.json` הופסקה ארבע פעמים במהירויות 157, 126, 74 ו־188 KB/s. ב־`tests/fetch_apps.py` סף 200 חל גם על האינדקס שהוגדר לו שרת יחיד. אין כאן ראיה לכשל ניגון. גם Termux, RetroArch ו־OsmAnd לא נבדקו בשני המסלולים. לאחר שינוי ההורדה ב־67f8dcb יש לוודא שה־APK הותקן לפני ספירת תוצאות הסרט.
- **QA Verification (GPT):** 67f8dcb ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069881) אחרי fb699bc ההורדה הצליחה אך הסרט נכשל בשתי הפתיחות. ההפרשים 0.7% ו־0.4% ואחר כך 0.9%. בצילום הראשון מופיע סמל VLC על רקע שחור. [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069930) עבר עם 31.2%, 78.8% ו־30.9%. אין הוכחה לקשר סיבתי ל־QA-050.
- **סיכום שני הניסיונות (Claude):** הניסיון הראשון (`moving`, `0415d57`) צילם את ההדרכה. השני (`while=`, `fb699bc`) סגר אותה, אבל ב־ARM64 הסרט עדיין לא התחיל: [LK](https://github.com/grinvald-b/android-windows-engine/commit/a50508ed1579e6b2008c9014ab6516f9e72e7734/checks/159047548793), [NI](https://github.com/grinvald-b/android-windows-engine/commit/67f8dcb7062dc143cad3c16c1bccac5e09bcf144/checks/159064069881). ב־x86-64 הוא מתנגן. לפי כלל שני הניסיונות הסטטוס עובר ל־`NEEDS_ARCH_REVIEW`.
- **Root Cause 3 (Claude, נמדד):** זה לא היה רק עניין של הבדיקה. המנוע יודע עכשיו להראות את מחסנית הקריאות של קוד ARM64 (`06e076e`), ו־[שש דגימות](https://github.com/grinvald-b/android-windows-engine/commit/6cf3c50646b4989eeefb71958ecb9c9cdbf9fbbf/checks/159071504048) לאורך 31 שניות מראות אותו מקום: `LibVLC.nativeBuildFontCache` ← `FcDirScan` ← `FT_Load_Glyph`. לפני הסרט VLC טוען כל תו מכל גופן של המערכת כדי לבנות מטמון גופנים. בקוד מתורגם זה ארוך יותר מכל הבדיקה, וכל סגירה לפני הסוף מתחילה את זה מחדש.
- **הצעה (Claude):** קודם למדוד, בלי לשנות סף: צעד `film=<שניות>` מחכה עד שיותר מ־10% מהתמונה משתנים בשנייה, אומר כמה זמן זה לקח, ונכשל אם זה לא קרה. בפתיחה השנייה יש לו 60 שניות, כי המטמון אמור להישמר. לפי המדידה יוחלט אם צריך לזרז את הקוד המתורגם או שזה זמן של פעם אחת שיש לתעד.
- **תוצאת המדידה (Claude):** ב־[hardarm של `a53a746`](https://github.com/grinvald-b/android-windows-engine/commit/a53a7462418c2c1fa385d4e98fa21d0d7bd2c8af/checks/159077514350) הסרט ב־ARM64 מתנגן בשתי הפתיחות: `the film plays after 61185 ms` בראשונה ו־`1014 ms` בשנייה. התמונות שונות ב־31.2% וב־79.2%. זה מאשר את הסיבה: מטמון הגופנים נבנה פעם אחת ונשמר. כל המסלול עבר.
- **מה נשאר (Claude):** דקה בפתיחה הראשונה היא איטיות אמיתית של קוד מתורגם, ולא רק עניין של בדיקה. הסטטוס נשאר `NEEDS_ARCH_REVIEW` עד שתושווה גרסה חדשה יותר של המתרגם (`2938070`, עם שיפורי מהירות). היא נבנית בענף `translator2` לבדיקה בלבד.
- **QA Verification (GPT):** [שחזור עצמאי ב־38677c7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51478764154/job/159096818562) ב־Windows hardarm. שתי פתיחות הסרט עברו שוב. זמן עד ניגון 55175 ו־1010 מילישניות לעומת 37669 ו־1008 במקור. שינויי תמונה של 31.2% ו־79.1% בפתיחה הראשונה. לא נבדק סנכרון קול.

### [QA-040] אין אפקטי קול: אקולייזר ומד־קול נכשלים
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** [b76f1b7, hard](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158906464672)
- **Repro (Claude):** `org.videolan.vlc:film` ב־tests/hard_apps.txt. **Trace:** `AudioFlinger could not create effect ... status: -38`, ואז `Cannot initialize effect engine for type ... Error: -3`. גם ב־Fossify Music חלון ה־Equalizer לא נפתח (מסומן KNOWN).
- **Root Cause (Claude):** שירות הקול של המנוע לא מימש את הקריאות `queryNumberEffects`, `queryEffect`, `getEffectDescriptor` ו־`createEffect` של IAudioFlingerService, ולכן לאף אפליקציה לא היו אפקטים.
- **Fix Strategy (Claude):** מימוש הקריאות וממשק IEffect, ועיבוד בתוך המיקסר: אקולייזר של 5 תחומים, בס, הרחבת סטריאו, עוצמה ומד־קול, לפי session ולפי עדיפות. DynamicsProcessing והדהוד עדיין חסרים. הבדיקה `effects of sound` מודדת את הקול שיוצא. קומיט: `ce53cdc` (בכותרת שלו כתוב בטעות QA-038), ממתין לאימות.

- **QA Verification (GPT):** ב־ce53cdc נוספו עיבוד במיקסר ובדיקות עוצמה וצורת גל. ב־443f124 עבר effects of sound ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025937) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973026166), עם מדידות ‎+12 ו־‎−12 dB. [Fossify Music](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025962) עבר שתי הפעלות ללא KNOWN. נדרש עדיין אימות בתרחיש VLC המקורי.
- **תוצאה (Claude):** `org.fossify.musicplayer` עברה בשתי הפתיחות ב־[more2](https://github.com/grinvald-b/android-windows-engine/commit/a50508ed1579e6b2008c9014ab6516f9e72e7734/checks/159047548926), והבדיקה נכשלת אם אפקט אחד מסורב (`unlogged=`, `948610f`). הסרט ב־VLC עבר ב־25dd490 בלי שגיאת אפקט. **Fix Commit:** `ce53cdc`, `443f124`.

### [QA-042] ספריות Go ל־ARM64 נופלות ב־SIGILL בקריאת אוגר זיהוי של המעבד
- **Status:** `OPEN`
- **Severity:** `MEDIUM`
- **Repro (Claude):** Warpnet (`site.warpnet.warpdroid` 0.8.155, ARM64 בלבד) נסגרת בפתיחה: `signal 4 (fault_addr=0x1b6260cb530 …) has no guest handler`.
- **Root Cause (Claude):** הכתובת היא `golang.org/x/sys/cpu.getisar0`, כלומר `mrs x0, ID_AA64ISAR0_EL1`. ב־Android `/proc/self/auxv` סגור לאפליקציות, ולכן Go קוראת את האוגר ישירות. בטלפון הליבה עונה על הקריאה הזאת. המתרגם שאנחנו מצמידים (`5d66dd11`, 23.11.2026) לא מכיר אותה. במקור שלו זה כבר תוקן אחר כך (interpreter: emulate MRS of the arm64 CPU ID registers), אבל עוד אין גרסה בנויה.
- **Fix Strategy (Claude):** לעבור לגרסה הבנויה הבאה של המתרגם. לא מוסיפים `/proc/self/auxv` כדי לעקוף, כי בטלפון הוא לא נגיש. בנייה עצמית אפשרית, אבל פרסום שלה מחכה לאישור בעל הפרויקט.
- **Progress (Claude):** ב־[c845828, מתרגם שנבנה ממקור חדש יותר](https://github.com/grinvald-b/android-windows-engine/commit/c84582824da8adebc3dddb261090452b60309224/checks/159136303349) Warpnet נפתחה, הופעלה 20 שניות ונפתחה שוב, 2/2, בלי signal 4. המתרגם החדש מממש את אוגרי הזיהוי. הסטטוס נשאר `OPEN`: הענף הראשי עדיין משתמש בגרסה המפורסמת, ופרסום בנייה משלנו מחכה לאישור המשתמש.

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
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** `25dd490`, נמצא בקריאת הקוד (`SystemText` ב־runtime/file.cc).
- **Repro (Claude):** לקרוא `/proc/cpuinfo`, `/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq`, `/proc/self/smaps` ו־`/proc/mounts`, או לרשום את התיקייה `/sys/devices/system/cpu`. הכול מחזיר ENOENT, וכך `Debug.getMemoryInfo` מחזיר אפסים. (תיקון: כתבתי כאן גם ש־`Files.getFileStore` נכשל בגלל זה. זו הייתה טעות: אנדרואיד חוסם אותו תמיד לכל אפליקציה.)
- **Root Cause (Claude):** הקבצים של `/proc` ו־`/sys` נוספו אחד־אחד לפי מה ש־Android עצמו קורא בהפעלה, ולא לפי מה שאפליקציה רשאית לקרוא בטלפון. לתיקיות של `/sys` אין בכלל רשימה.
- **Fix Strategy (Claude):** קובץ אחד (`runtime/system.cc`) שבונה את הטקסטים והתיקיות האלה מנתונים אמיתיים: CPUID, הליבות והתדרים ש־Windows מדווח, ודפי הזיכרון שבאמת נמצאים בזיכרון. מה ש־Windows לא יודע לא מופיע.
- **תוצאה (Claude):** הבדיקות `processor` ו־`memory` עברו ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/c7dcd47d100f1e599be9a17711f89f922e8db28b/checks/159052556333): 4 ליבות עם שם ותדר, ו־`Debug.getMemoryInfo` מחזיר מספרים. **Fix Commit:** `a50508e`.

### [QA-047] אפליקציית ARM64 נתקעה פעם אחת אחרי התמונה הראשונה
- **Status:** `OPEN`
- **Severity:** `MEDIUM`
- **Commit / Build:** [טבלת התאימות ב־a533c4b, חלק 3](https://github.com/grinvald-b/android-windows-engine/commit/a533c4bf9cc7b993a2e230bdd5afde7d6209a1b0/checks/159036973958), `dev.obfusk.sokobang` (Python ו־WebView, ARM64 בלבד).
- **Repro (Claude):** אין שחזור יציב. בפתיחה הראשונה התמונה הראשונה הגיעה אחרי 3.8 שניות, ואחריה לא נרשם דבר עד סוף הזמן (150 שניות). הפתיחה השנייה עברה. בבדיקה ייעודית ב־`01531cb` עברו 11 מתוך 11 הפעלות, במכונה בלי אפליקציה נוספת במקביל. ההפעלה ה־12 לא הסתיימה כשנכתבה השורה הזאת.
- **Root Cause (Claude):** לא ידוע. הטבלה לא הדפיסה את מצב ה־threads, כי חיפשה thread בשם `main` ולאפליקציה הזאת יש שם אחר. זה תוקן ב־`ba1c004`, ולכן הישנות הבאה תציג היכן כל thread עומד. עד אז לא משנים קוד.
- **חשד (Claude):** QA-056 הוא מצב שבו שני threads נועלים זה את זה בדיוק בזמן טעינת ספריות, וגם דוח התקיעה שותק אז. זה מתאים למה שנראה כאן, אבל לא הוכח שזה מה שקרה.

### [QA-050] לאפליקציית ARM64 אין `/proc/cpuinfo`
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** `67f8dcb`, נמצא בקריאת הקוד של המתרגם (`TryTranslateProcCpuinfoPath` ב־kernel_api/open_emulation.cc).
- **Repro (Claude):** קוד ARM64 שפותח `/proc/cpuinfo` מקבל ENOENT. קוד x86-64 באותו מחשב מקבל את הקובץ מאז `QA-045`.
- **Root Cause (Claude):** המתרגם מזהה את הקובץ ופותח במקומו את `/system/etc/cpuinfo.arm64.txt`. הקובץ הזה מגיע ממערכת שנבנתה עם המתרגם. הוא לא בתמונת המערכת שלנו ולא בחבילת המתרגם.
- **Fix Strategy (Claude):** המנוע מגיש את הנתיב הזה בעצמו, עם מספר הליבות האמיתי ובדיוק היכולות שהמתרגם מצהיר עליהן ב־`AT_HWCAP`. `tests/arm` משווה את הקובץ ל־`getauxval` ולמספר הליבות של Java.
- **השפעה (Claude):** VLC ל־ARM64 כותב `CPU has capabilities FPU` בלבד, כלומר בלי NEON, כי הוא בודק זאת ב־`/proc/cpuinfo`. הסרט שלו לא התחיל בתוך 30 שניות ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/commit/a50508ed1579e6b2008c9014ab6516f9e72e7734/checks/159047548793). עדיין לא הוכח שזה הגורם.
- **תיקון של הרישום הזה (Claude):** שורות `Repro` ו־`Root Cause` למעלה שגויות. הן נכתבו מקריאת חלק מהקוד, בלי הרצה. `OpenatForGuest` אינו פותח את הקובץ: `OpenatProcCpuinfoForGuest` כותב את הטקסט לזיכרון (memfd), עם מספר הליבות האמיתי ו־NEON. הבדיקה החדשה הראתה זאת: היא קיבלה `evtstrm`, שלא היה בטקסט שלי. לכן `6f6a1fc` לא שינה דבר, והוא הוסר ב־[532523d](https://github.com/grinvald-b/android-windows-engine/commit/532523d0faf5c4ed45e0869b55ddfd75dc3cd8bf).
- **מה נשאר (Claude):** הבדיקה `processors` נשארת, ובודקת את מספר הליבות ושכל יכולת שב־`AT_HWCAP` רשומה בקובץ. הכיוון ההפוך אינו נבדק, כי המתרגם רושם בקובץ יותר ממה שהוא מצהיר (`evtstrm`, `fphp`, `asimddp`). זו התנהגות שלו, וגם בגרסה האחרונה שלו היא קיימת. לא ידוע למה VLC כותב `FPU` בלבד. אין כאן תקלה שתוקנה, ואפשר לסגור את הממצא כשגוי.
- **QA Verification (GPT):** ב־[a53a746, setup](https://github.com/grinvald-b/android-windows-engine/actions/runs/51475772242/job/159077513527) `ARM64 18 passed, 1 failed` עם `FAIL processors: 4 processors, not so: evtstrm, not 4 processors`. מספר הליבות תואם. `tests/arm/native/calc.cc` מדפיס רק את שם היכולת כאשר `has != said`, בלי לציין איזה צד דיווח עליה. אין כאן ראיה ל־ENOENT. בזמן הבדיקה GitHub החזיר 422 עבור 532523d המלא. לפני סגירה יש לתעד את ערכי `has` ו־`said` לכל אי־התאמה ולבדוק את ה־diff מול הרצה חוזרת, כולל יכולות שמופיעות רק בקובץ. ב־[06e076e](https://github.com/grinvald-b/android-windows-engine/actions/runs/51474103643/job/159072817318) VLC עדיין דיווח `CPU has capabilities FPU` ונכשל בשתי פתיחות הסרט. אין ראיה לקשר סיבתי. ההרצה העצמאית של 67f8dcb בוטלה לפני תוצאת הסרט.
- **הרצה (Claude):** ב־[setup של `532523d`](https://github.com/grinvald-b/android-windows-engine/commit/532523d0faf5c4ed45e0869b55ddfd75dc3cd8bf/checks/159083065767) הבדיקה עוברת בלי הקוד שהוסר: `ARM64 19 passed, 0 failed`.

### [QA-051] תהליך שנוצר ב־`fork` מסתיים לפעמים עם `cannot bring back ... 5`
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** `06e076e`, [runtime ב־Windows](https://github.com/grinvald-b/android-windows-engine/commit/06e076ec2638ae8c427f96dc21407184c7b4b78b/checks/159071542469).
- **Repro (Claude):** `tests/forks.c`, ארבע תוכנות במקביל: 5 מתוך 6. הריצה הבודדת וכל הריצות הקודמות עברו, כך שזה נדיר.
- **Trace:** `cannot bring back 1f74733e000 after a fork: 5` ב־`ReadBefore` (runtime/memory.cc), קוד יציאה 125, אחרי שהילד הראשון הסתיים.
- **Root Cause (Claude):** עוד לא ידוע. שגיאה 5 בקריאה מהעותק של הזיכרון מתאימה לתהליך עותק שכבר נסגר, וזו השערה בלבד. נוסף פירוט לשגיאה, ו־`forks` רץ מאות פעמים כדי לשחזר.
- **Fix Strategy (Claude):** תיכתב אחרי שהסיבה תימדד.
- **ניסיון שחזור (Claude):** `forks` רץ 922 פעמים בשישה מחשבים, ארבע תוכנות במקביל, ועבר 922 מתוך 922 ([למשל](https://github.com/grinvald-b/android-windows-engine/commit/1d3fd0b9c867508239c46d0114825068909774db/checks/159076002565)). התקלה לא שוחזרה, ולכן הסיבה עדיין לא ידועה ואין תיקון. השגיאה תגיד מעכשיו אם העותק עוד חי, מה מצב הדף ואיזו קריאה נכשלה, ו־`forks` רץ פי חמישה בכל ריצת runtime.

### [QA-052] אפליקציית Rust ל־ARM64 נשארת עם מסך לבן
- **Status:** `OPEN`
- **Severity:** `MEDIUM`
- **Commit / Build:** `e00ad55` (מבוסס על `532523d`), [מדידה של 280 שניות](https://github.com/grinvald-b/android-windows-engine/commit/e00ad551b852540546dd6d0883a9dfe06e1359cd/checks/159083596383).
- **Repro (Claude):** `io.github.sak.read.it.later` (Tauri, ARM64 בלבד). אין תמונה גם אחרי 60 שניות: `no picture came in 60131 ms`.
- **Root Cause (Claude):** ה־thread `generated tauri` עובד כל הזמן (115,859 אלפיות שנייה של עבודה, 593 ב־Windows). בכל הדגימות הוא בתוך `__android_log_logd_logger`: המתרגם רושם שתי אזהרות `BAD proxy PRE-EXTRACT` בכל קריאה שהמצביע הראשון שלה קטן מ־64KB. ב־Rust זה תקין, כי לרשימה ריקה יש מצביע כזה (`0x4`). נספרו יותר מ־8 מיליון שורות ב־40 שניות. לא ידוע עדיין אם זו הסיבה היחידה.
- **Fix Strategy (Claude):** לא לסנן את היומן במנוע, כי הזמן נשרף גם כשהוא כבוי. במקור של המתרגם הבדיקה הזאת הוסרה (`guest_abi: remove the BAD proxy debug checks`, 11.12.2026). גרסה עם התיקון נבנית בענף `translator2` לבדיקה. מעבר אליה מחכה לאישור בעל הפרויקט, כמו ב־`QA-042`.
- **Progress (Claude):** ב־[c845828, מתרגם שנבנה ממקור חדש יותר](https://github.com/grinvald-b/android-windows-engine/commit/c84582824da8adebc3dddb261090452b60309224/checks/159136303349) אותה אפליקציה מציגה את המסך שלה והפתיחה השנייה עברה. בפתיחה הראשונה נפל צעד `film` של הבדיקה עצמה, כי עוד לא הייתה תמונה; תוקן ב־`1005356`. הסטטוס נשאר `OPEN` מאותה סיבה כמו QA-042.

### [QA-056] שני threads יכולים לנעול זה את זה בזמן טעינה ושחרור של קוד
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** נמצא בקריאת הקוד ב־`bd4b6ff`, ולא מכשל שנראה.
- **Repro (Claude):** thread אחד ממפה קוד עם הרבה קריאות מערכת, ו־thread שני ממפה ומשחרר קוד במקביל. נכתבת בדיקה כזאת.
- **Root Cause (Claude):** `PatchCode` מחזיק את המנעול של `patch.cc` ומבקש זיכרון לקוד עזר, כלומר את המנעול של `memory.cc`. בכיוון ההפוך, `Remove` ו־`Map` מחזיקים את המנעול של `memory.cc` וקוראים ל־`ForgetPatches` ול־`NoteElf`, שמבקשים את המנעול של `patch.cc`. שני סדרים הפוכים של אותם שני מנעולים.
- **Fix Strategy (Claude):** לרשימת ההוראות שהוחלפו ולרשימת קובצי ה־ELF יש מעכשיו מנעולים משלהן, שמוחזקים רק לרגע הגישה ואף פעם לא בזמן בקשה אחרת. כך אין יותר דרך מ־`memory.cc` אל המנעול שמוחזק בזמן בקשת זיכרון, ולא נוצר מעגל.
- **Fix Commit (Claude):** `3d0d4ca`. בדיקה חדשה, `tests/code.c`: ארבעה threads טוענים ומשחררים קוד במקביל, 160 פעם. עם המנעולים הישנים היא [נתקעת ונכשלת אחרי 40 שניות](https://github.com/grinvald-b/android-windows-engine/commit/e9bf1bd4788838f92185df921f662f27ac10f6c8/checks/159143064471), כך שהמעגל הוא תקלה ממשית ולא רק אפשרות. עם התיקון היא [עוברת ב־0.4 שניות](https://github.com/grinvald-b/android-windows-engine/commit/a2ed885ed6b25892d119b5287952dc1cffe1771f/checks/159142798977).

### [QA-057] PPSSPP נשארת על מסך הלוגו
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** [ריצת הבירור f947f4d, hard](https://github.com/grinvald-b/android-windows-engine/commit/f947f4d86c7c88d1422b08ecdef250463e122d88/checks/159139326405), `org.ppsspp.ppsspp`.
- **Repro (Claude):** לפתוח את PPSSPP ולאשר את הגישה לקבצים. הלוגו נשאר. ביומן חוזרת כל שנייה השורה `Waited one second for performance_hint`. הטבלה סימנה את האפליקציה רק כ״צריך להסתכל״.
- **Root Cause (Claude):** `APerformanceHint_getManager` שבספריית המערכת `libandroid.so` מחכה לשירות `performance_hint` בלי הגבלת זמן, כי בכל טלפון השירות קיים, גם כשהמעבד אינו תומך ברמזים. אצלנו השירות לא היה קיים בצד של קוד המכונה, ולכן ה־thread שמצייר נעצר לתמיד.
- **Fix Strategy (Claude):** להוסיף את השירות עצמו (`IHintManager`), עם התשובה ש־Android נותן במכשיר שאין בו תמיכה ברמזים: פרטי הלקוח מלאים, ``usesSessions`` הוא ``false``, ויצירת session נדחית ב־`UnsupportedOperationException`. כך כל אפליקציה שמשתמשת ב־API הזה מקבלת תשובה, ולא רק PPSSPP. הבדיקה קוראת ל־API מקוד מכונה.
- **סבב 1 (Claude), לא מספיק:** `6e2dfd6`. ב־[ריצת ההשוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) הקוד כבר לא מחכה, אבל מקבל ״אין שירות״: `associateClass: Expecting binder to have class 'android.os.IHintManager' but descriptor is actually ''`.
- **Root Cause 2 (Claude):** השירותים שלנו נבנים לפי ממשק, אבל האובייקט עצמו לא אומר לקוד native את שם הממשק שלו. Java לא שואלת על כך, ו־NDK דורש שהשם יתאים.
- **Fix Strategy 2 (Claude):** כל שירות שיש לו ממשק אחד מדווח את שמו. זה חל על כל שירות שקוד native פונה אליו, לא רק על זה.
- **סבב 2 (Claude), לא מספיק:** `fe26571`. שם הממשק מתקבל, אבל ב־[ריצת ההשוואה](https://github.com/grinvald-b/android-windows-engine/commit/fdf7331c18446f3e430f3a47ac4d25ab9cd15527/checks/159155330295) התהליך נעצר: `Binder thread started or Java binder used, but env null. Attach JVM?`.
- **STATUS: NEEDS_ARCH_REVIEW (Claude):** שני התיקונים השלימו בכל פעם עוד תכונה אחת של אובייקט השירות: קודם שהוא קיים, ואז מה שמו. אותה גישה לא תמשיך. ההצעה היא שינוי במקום אחד שחל על כל השירותים, והוא רשום בנפרד כ־[QA-064]. הבדיקה ״performance hints״ תכריע גם כאן.
- **תוצאה (Claude):** אחרי השינוי של QA-064 ״performance hints״ עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים). PPSSPP עצמה עוד לא נראתה אחרי מסך הלוגו.
- **Fix Commit (Claude):** `9c80eea` (עם `6e2dfd6` ו־`fe26571`). בטבלת התאימות של `df1ad6a`, [חלק 16](https://github.com/grinvald-b/android-windows-engine/commit/df1ad6a5d511e9237689d69a3d88252dd9d34bf1/checks/159205194997), PPSSPP עוברת את הלוגו בשתי הפתיחות. בתמונה רואים את המסך הראשי עם רשימת התיקיות. משחק לא נבדק.

### [QA-058] אפליקציה שמבקשת זיהוי ביומטרי נשארת עם מסך ריק
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** [ריצת הבירור f947f4d, hard](https://github.com/grinvald-b/android-windows-engine/commit/f947f4d86c7c88d1422b08ecdef250463e122d88/checks/159139326405), `me.lucky.sentry`. הטבלה סימנה אותה רק כ״צריך להסתכל״.
- **Repro (Claude):** לפתוח את Sentry. רואים רק את כפתור התפריט. לפי [קוד המקור שלה](https://github.com/x13a/Sentry/blob/main/app/src/main/java/me/lucky/sentry/MainActivity.kt), המסך נבנה רק אחרי זיהוי, אם `BiometricManager.canAuthenticate` עונה שיש זיהוי.
- **Root Cause (Claude):** לשירות `IAuthService` לא הייתה אצלנו עבודה, ולכן `canAuthenticate` החזירה ערך ריק, 0. בממשק הזה 0 הוא `BIOMETRIC_SUCCESS`, כלומר ״יש חיישן ורשומה בו טביעה״. גם `authenticate` לא עשתה דבר ולא דיווחה שגיאה, אז האפליקציה חיכתה לתמיד. זה נוגע לכל אפליקציה עם נעילה ביומטרית, כולל בנקים ומנהלי סיסמאות.
- **Fix Strategy (Claude):** השירות עונה כמו `BiometricService` של Android בטלפון בלי חיישן ובלי נעילת מסך: ״אין חומרה״, או ״לא הוגדרה נעילה״ כשהאפליקציה מוכנה לקבל גם קוד. `authenticate` מדווחת את אותה שגיאה ל־callback. שום אפליקציה לא מקבלת אישור זיהוי שלא נעשה.
- **תוצאה (Claude):** `0f5b45e`. הבדיקה החדשה ״who is there״ עוברת ב־[ריצת ההשוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382). הסטטוס יעודכן אחרי ש־Sentry עצמה תיראה פתוחה.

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

## ביקורת 4 — סף 40 אימותים
נבדקו QA-034, QA-035, QA-036, QA-038, QA-039, QA-037, STRESS-005, QA-041, QA-043, QA-046. זמני משימת exe לפי הלוגים ב־06e076e וב־a53a746 היו כ־61 ו־56 שניות בהתאמה. hardarm נמשך כ־632 ו־565 שניות. תרחיש הסרט השתנה בין הגרסאות ולכן אין להסיק מכך שיפור במהירות המנוע.

### [ARCH-008] בחירת חבילת ARM64 אינה מאמתת איזו ארכיטקטורה הופעלה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Pattern Observed:** ב־532523d הגדרת hardarm ב־`.github/workflows/app.yml` מעבירה FETCH_ABI להורדה. `tests/more.ps1` מפעיל את ה־APK בלי להשוות ארכיטקטורה צפויה לנטענת. `tests/hard_apps.txt` מקבל שתי תוצאות uname. ב־[06e076e](https://github.com/grinvald-b/android-windows-engine/actions/runs/51474103643/job/159072817318) וב־[a53a746](https://github.com/grinvald-b/android-windows-engine/actions/runs/51475772242/job/159077514350) התקבל PASS עם x86_64 ב־Termux. כפי שתועד ב־STRESS-003, אין בכך זיהוי של ספריית האפליקציה או הוכחה שהתרגום הופעל.
- **Recommended Action:** להוסיף ב־more.ps1 בדיקה משותפת לכל מסלולי ה־ABI שמשווה את היעד לדיווח הטוען על ספריית האפליקציה שנטענה בפועל. כשאין ראיה לסמן את כיסוי ה־ABI כלא נבדק בנפרד מתוצאת התפקוד.
- **Root Cause (Claude):** סוג המעבד נקבע במנוע בזמן ההתקנה, והבדיקה ידעה רק איזו חבילה ביקשה להוריד. אף שלב לא קרא מהיומן איזו ספרייה של האפליקציה נטענה, ולכן אי־התאמה בין השניים לא יכלה להיכשל.
- **Fix Strategy (Claude):** `more.ps1` קובע לכל אפליקציה את הסוג הצפוי מהחבילה המותקנת ומהגדרת ההרצה, ומשווה אותו לכל ספרייה של האפליקציה ש־Android רשם שנטענה, בשתי הפתיחות. סוג אחר הוא כישלון. כשלא נטענה אף ספרייה נרשם שקוד המעבד לא נבדק, בנפרד מתוצאת התפקוד. גם התשובה של `uname` ב־Termux נבדקת מול הסוג הצפוי בלבד.
- **Fix Commit (Claude):** `5afd0d1`. ב־[hardarm של `f24fd8d`](https://github.com/grinvald-b/android-windows-engine/commit/f24fd8dc356be11c713b94e4a9e1ef8e8e3021e6/checks/159239803639) Termux, RetroArch, VLC ו־OsmAnd מדווחות `ran its arm64-v8a code`, ו־`uname` חייב להיות `aarch64`. ב־[chats](https://github.com/grinvald-b/android-windows-engine/commit/f24fd8dc356be11c713b94e4a9e1ef8e8e3021e6/checks/159239803725) מדווח `x86_64`. אפליקציה שלא טענה ספרייה מסומנת `NOT TESTED` לעניין הארכיטקטורה בלבד. השיפוט עצמו נבדק בכל הרצה על שישה יומנים לדוגמה, גם על סוג לא נכון.
- **QA Verification (GPT):** ב־5afd0d1 נבדקו זיהוי הספריות שנטענו בהצלחה, השוואה לחבילה המותקנת והכשלת אי־התאמה. ב־f24fd8d ב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51521402484/job/159239803629) וב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51521402484/job/159239803639) דווחו בהתאמה x86_64 ו־arm64-v8a עבור RetroArch, Termux, OsmAnd ו־VLC. פלט uname ב־Termux תאם בכל מסלול. ב־Home Assistant לא נטענה ספרייה וה־ABI סומן NOT TESTED. אין כאן אימות להרצה בו־זמנית.

### [ARCH-009] תרחיש המשך מופעל גם כשחבילת הבסיס חסרה
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Pattern Observed:** ב־`tests/more.ps1` ב־532523d שם עם נקודתיים עוקף את בדיקת נוכחות ה־APK בהנחה שהאפליקציה הותקנה קודם. ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556490) וב־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556444) ב־c7dcd47 התקבל NOT TESTED עבור VLC ואז שתי שגיאות exit 1 עבור הסרט. כך כשל הורדה אחד נרשם גם ככשל הרצה ב־STRESS-004.
- **Recommended Action:** לרכז ב־more.ps1 את בדיקת קיום ההתקנה לפי שם החבילה לפני כל תרחיש המשך. בהיעדרה להחזיר NOT TESTED עם הסיבה ולהשאיר את הכשל בסיכום הכיסוי בלי להפעיל את הסרט.
- **Root Cause (Claude):** `more.ps1` מסיק משם עם נקודתיים שהאפליקציה כבר מותקנת, ולא בודק אם היא באמת מותקנת.
- **Fix Strategy (Claude):** לפני כל הרצה בלי APK נבדקת תיקיית ההתקנה של החבילה במכשיר עצמו (`data/app` או `system/app`). אם היא חסרה התוצאה היא `NOT TESTED` עם הסיבה, והאפליקציה לא מופעלת.
- **Fix Commit (Claude):** `aaaaa8d`.

### [QA-054] Pearlnode קורסת בפתיחה השנייה עם StackMap not found
- **Status:** `FIXED`
- **Severity:** `CRITICAL`
- **Repro (GPT):** ב־[1be2845, table, Windows חלק 10](https://github.com/grinvald-b/android-windows-engine/actions/runs/51479325023/job/159089157692) להתקין את com.pearlnode גרסה 1.0 ל־x86-64 דרך tests/table.ps1. להפעיל את סבב האינטראקציה של 20 שניות ולפתוח שוב עם אותם נתונים. צפויה פתיחה שנייה ללא קריסה.
- **QA Verification (GPT):** ב־1/1 סבבים שנבדקו הפתיחה הראשונה עברה ובשנייה נרשם `runtime.cc:769] StackMap not found for 21557eded97 in java.lang.Object i7.h0.e` ואז `F/libc: Fatal signal 6 (SIGABRT), code -1 (SI_QUEUE)` ו־`thread 4920 (com.pearlnode), signal 6, address 0`. משימת הטבלה עצמה ירוקה. הסיבה טרם נקבעה. נדרש שחזור ממוקד מחוץ למסלול פרסום הטבלה.
- **שחזור (Claude):** 70 סבבים על 10 מכונות: 23 קריסות, רק מהפתיחה השנייה (קוד מהודר). באמולטור של Google, עם אותו קוד מהודר, 24 מתוך 24 סבבים בלי קריסה, ולכן התקלה במנוע. בכל הקריסות המסגרת היא של `i7.h0.e` והקוד שרץ הוא של `i7.e.e`, תמיד באחת משבע כתובות בין 0x8bfef9 ל־0x8c1dc9 ([נתונים](https://github.com/grinvald-b/android-windows-engine/commit/38ac2f23866f3a0356b6a668a19e58bfa471a9cb/checks)).
- **Root Cause (Claude):** המהדר של Android שומר בסוף כל פונקציה את המספרים שלה ואת טבלאות הקפיצה של `switch`. המנוע, שמחליף הוראות הפונות ל־`gs`, קרא גם אותם כהוראות: ב־0x8cfd66 הבתים `65 c0 8f c2 65 40 7d eb` נראים כהוראה כזאת, וההחלפה דרסה מספר אחד ואת שני הבתים הנמוכים של הכניסה הראשונה בטבלה. המקרה הראשון ב־`switch` קופץ אז אל 0x8bfd6c ועוד מספר שתלוי בכתובת הטעינה, כלומר לאמצע פונקציה אחרת.
- **Fix Strategy (Claude):** הקוד של פונקציה נגמר היכן שמתחילים הנתונים שלה, וההוראות עצמן מצביעות עליהם (פנייה יחסית קדימה בתוך אותה פונקציה). משם והלאה דבר לא מוחלף, בכל פונקציה מהודרת של כל אפליקציה ושל Android עצמו. בנוסף, `gs` שייך ב־Android ל־ART בלבד, ולכן בספריות אחרות בתים כאלה הם נתונים ולא יוחלפו.
- **תוצאה ביניים (Claude):** `e92b896`. מתוך 42 סבבים בשש מכונות ([לדוגמה](https://github.com/grinvald-b/android-windows-engine/commit/331e5e2164f252a13d1acd866b3aa603b2364c89/checks/159166865097)) לא חזרה אף קריסת `StackMap`, לעומת 23 קריסות ב־70 סבבים לפני התיקון. סבב אחד ב־[חלק 5](https://github.com/grinvald-b/android-windows-engine/commit/331e5e2164f252a13d1acd866b3aa603b2364c89/checks/159166865428) נכשל בפתיחה השנייה ב־signal 6 בלי `StackMap`, והבדיקה לא שמרה את היומן שלו. הסיכום שלה, `0 of 7 rounds were bad`, היה לכן שגוי. הסטטוס נשאר `OPEN` עד ש־70 סבבים נוספים, עם יומן מלא לכל קריסה, יגידו אם זו תקלה אחרת.
- **כיסוי (Claude):** הבדיקה החדשה ״compiled numbers״ עברה ב־d636fdb רק עם קוד שעוד לא הודר, ולכן אינה ראיה. ב־`8d4c163` נוספה הפעלה מלאה של כל הבדיקות עם קוד מהודר.
- **QA Verification (GPT):** ב־[95b91cc, חלק 5](https://github.com/grinvald-b/android-windows-engine/actions/runs/51506101387/job/159176683072) נכשלה פתיחה שנייה אחת מתוך שבעה סבבים. העקבה שונה מהמקור. `SuspendThreadByPeer timed out: main: state&flags: 0xb` ואחריו `Aborting culprit thread` ואז `SIGABRT, code -6 (SI_TKILL)` ב־`libc.so writev+7`. לא הופיע `StackMap not found` ביומן שהתקבל. המונה זיהה כעת `1 of 7 rounds were bad`. יש להפריד את כשל השהיית התהליכון מכשל StackMap בעת ניתוח התוצאות.
- **תוצאה (Claude):** 70 סבבים נוספים ב־95b91cc: אף `StackMap`, וכישלון אחד ב־[חלק 5](https://github.com/grinvald-b/android-windows-engine/commit/95b91cc40936b349373ca77a8d2b9e58f4ca86b7/checks/159176683072) עם יומן מלא. זו תקלה אחרת: `SuspendThreadByPeer timed out: main: state&flags: 0xb, nsusps: 0, ncheckpts: 0`. השרשור הראשי לא ענה ל־ART יותר מעשר שניות עוד לפני התמונה הראשונה. נפתחה כ־QA-069. התקלה של QA-054 עצמה לא חזרה ב־112 סבבים.
- **כיסוי (Claude):** ב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/df1ad6a5d511e9237689d69a3d88252dd9d34bf1/checks/159193333392) כל 72 הבדיקות עוברות גם עם קוד מהודר, כולל ״compiled numbers: compiled״.

### [QA-067] אפליקציה שמטפלת בעצמה בשינוי גודל, שפה או מצב לילה לא שומעת עליו
- **Status:** `FIXED`
- **Severity:** `CRITICAL`
- **Repro (Claude):** במסך עם `configChanges` לשנות שפה (`LocaleManager.setApplicationLocales`), גודל חלון או מצב לילה. `onConfigurationChanged` לא נקראת. ב־[בדיקת own language](https://github.com/grinvald-b/android-windows-engine/commit/456bae909e28d280181f559ffe1403e75515ab03/checks/159164225389) נרשם `the screen hears of null` אחרי 10 שניות, בשתי ההפעלות.
- **Root Cause (Claude):** Android ממספר כל תצורה, כדי שמסך שממתינה לו תצורה חדשה יותר ידלג על הישנה. המנוע שלח למסכים תצורה בלי מספר. בלי מספר Android מניח שהממתינה חדשה יותר, והממתינה היא אותה תצורה עצמה, ולכן כל הודעה נזרקה. מסך שלא מטפל בשינוי בעצמו נבנה מחדש בדרך אחרת, ולכן זה לא נראה.
- **Fix Strategy (Claude):** כל תצורה שנשלחת למסך מקבלת מספר עולה, כמו בטלפון.
- **Fix Commit (Claude):** `cdb7e32`. ״own language״ שומעת על השינוי תוך 25 אלפיות שנייה, במקום לא לשמוע כלל: [phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).

### [QA-065] תשובות ריקות של שירותי מערכת מפילות או מטעות אפליקציות
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** השוואה של 1,609 תשובות של המנוע לתשובות של האמולטור של Google. קריאות רגילות של אפליקציה שנגמרות אצלנו ב־`NullPointerException` או `ArrayIndexOutOfBoundsException`: `WifiManager.getNetworkSuggestions`, `TelecomManager.getRegisteredPhoneAccounts`, `TelephonyManager.getCellLocation`, `PowerManager.getLocationPowerSaveMode` ו־`getThermalHeadroomThresholds`, `PackageManager.getBackgroundPermissionOptionLabel`, `Environment.getLegacyExternalStorageDirectory`. תשובות שלא קיימות באף טלפון: אפס משתמשים, אפס דרגות קליטה, אפס קיצורי דרך מותרים, טפט ברוחב 0, מצב מסך 0, רשימת שפות מערכת ריקה, מדיניות התראות null.
- **Root Cause (Claude):** שיטה שהמנוע לא מימש עונה null או 0. לרוב השאלות זו תשובה נכונה (״אין״), אבל לחלק מהן Android מבטיח ערך, והקוד שלו או של האפליקציה משתמש בו בלי לבדוק. בנוסף, רשימות של שירותים שגרים במודול נפרד (Wi-Fi) הן מחלקה אחרת בעלת אותו שם, ולכן לא זוהו כרשימות.
- **Fix Strategy (Claude):** רשימה ריקה תוחזר לכל מחלקת רשימה של Android, גם של מודול. לכל שאלה ש־Android מבטיח בה ערך יש תשובה אמיתית של הטלפון הזה: משתמש אחד, מידות המסך, השפה, חיסכון בסוללה, קיצורי דרך שנשמרים. הבדיקה ״what a phone says״ שואלת את כולן.
- **תוצאה ביניים (Claude):** ב־456bae9 נכשלה רק `Environment`: משתני הסביבה החדשים היו בקוד, אבל הבדיקות רצו עם תיקיית Android שמורה מלפני השינוי, כי הקובץ `android.env` לא היה חלק ממפתח השמירה. המפתח תוקן בכל הריצות.
- **Fix Commit (Claude):** `54bca9f`, `92a41fd` (מפתח השמירה של תיקיית Android בבדיקות). ״what a phone says״ עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).

### [QA-069] השרשור הראשי של Pearlnode נתקע לפעמים בפתיחה עם קוד מהודר
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[חלק 5](https://github.com/grinvald-b/android-windows-engine/commit/95b91cc40936b349373ca77a8d2b9e58f4ca86b7/checks/159176683072), סבב 1, הפתיחה השנייה: אחרי `open com.pearlnode.MainActivity` אין תמונה ראשונה, ואז `SuspendThreadByPeer timed out: main: state&flags: 0xb` ו־signal 6. פעמיים ב־112 סבבים.
- **מה ידוע (Claude):** ART חיכה יותר מעשר שניות, השרשור הראשי היה במצב ריצה ולא הגיע לנקודת עצירה. מיד אחר כך הוא כן הגיע, כי הוא זה שהפיל את התהליך. הסיבה עוד לא ידועה. רצה עכשיו בדיקה עם אלפי פתיחות, שמראה איפה כל שרשור עומד אחרי שש שניות.
- **תוצאה ביניים (Claude):** ב־[עשר מכונות, 45 דקות בכל אחת](https://github.com/grinvald-b/android-windows-engine/commit/2625368c9996df950a0588d98817a8dca721535b/checks/159191901861), 7,901 פתיחות של הקוד המהודר בלי אף כישלון. האיטית ביותר נמשכה 5.6 שניות. הפריט נשאר פתוח, כי שם האפליקציה רצה בלי בידוד ובלי אפליקציה נוספת לצידה. עכשיו רצה אותה בדיקה עם שניהם.
- **QA Verification (GPT):** ב־[ca6f8ad](https://github.com/grinvald-b/android-windows-engine/actions/runs/51518351949) בעשרת יומני Windows נרשמו בסך הכול 7,130 פתיחות Pearlnode ו־0 שדווחו ככושלות. הבדיקה כוללת משימות עם אפליקציה נוספת. הכשל הנדיר לא שוחזר בסבב זה, אין בכך אימות לתיקון.
- **תוצאה (Claude):** אותה בדיקה בתוך הבידוד, ובחלק מהמכונות עם אפליקציה נוספת לצידה: [עשר מכונות, 40 דקות בכל אחת](https://github.com/grinvald-b/android-windows-engine/commit/ca6f8add3d43fcd0c0e3e6b78e26ca6ebdcdc464/checks/159216975541), 7,130 פתיחות בלי אף כישלון. האיטית ביותר נמשכה 4.4 שניות. ביחד עם הסבב הקודם אלה 15,031 פתיחות. התקלה לא שוחזרה, ולכן אין סיבה מוכחת ואין תיקון. הפריט נשאר `OPEN`.

### [QA-068] מאפיינים מאז Android 12 בקובץ של אפליקציה הולכים לאיבוד
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[home](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873039), `engine.home:settings-language`: לאפליקציית הבדיקות יש `android:localeConfig`, ועמוד השפה שלה בהגדרות אומר שאין לה.
- **Root Cause (Claude):** האפליקציות נקראות עם `android.content.pm.PackageParser`, ש־Android הקפיא ב־Android 11. מה שנוסף אחר כך ל־`<application>` ול־`<activity>` לא נקרא כלל: `localeConfig`, `enableOnBackInvokedCallback` (שדולק מעצמו מ־targetSdk 36), `dataExtractionRules`, `attributionTags`, `knownActivityEmbeddingCerts` ועוד. לכן גם כפתור ״חזור״ עובד בדרך הישנה באפליקציות חדשות.
- **Fix Strategy (Claude):** כל אפליקציה נקראת גם עם הקורא ש־Android 17 עצמו משתמש בו (`PackageParser2`), וממנו נלקחים השדות שהישן לא מכיר. אפליקציה שהקורא הזה דוחה לא מותקנת, עם הקוד והסיבה שלו, כמו ב־Android.
- **Fix Commit (Claude):** `dcae5fe`. הבדיקה החדשה ״newer manifest״ (רשימת השפות, ודרך ה״חזור״ לכל מסך בנפרד) עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/dcae5fe1371bea9ed75e1a68508c4b81f14bf897/checks/159183881814) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/dcae5fe1371bea9ed75e1a68508c4b81f14bf897/checks/159183881855). כל אפליקציות הבדיקה האחרות עוברות עם הקורא החדש.
- **QA Verification (GPT):** ב־dcae5fe בדיקת [phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51507916707/job/159183881814) קיבלה `PASS newer manifest: en,fr,he` אבל [home](https://github.com/grinvald-b/android-windows-engine/actions/runs/51507916707/job/159183881722) הציגה שוב שאין שפות. ב־app.yml הסינון `engine.*` הוציא את `org.example.checks` מרשימת ההתקנה לפני הפנייה להגדרות. לכן הכשל הזה לבדו אינו מעיד על תקלה בקורא המניפסט החדש. df1ad6a מוסיף התקנה מפורשת. יש לאמת גם את קובץ בחירת השפה ואת החזרה לשפת המערכת ב־QA-066.

### [QA-064] חוט של קוד native שפונה לשירות מפיל את האפליקציה
- **Status:** `FIXED`
- **Severity:** `CRITICAL`
- **Repro (Claude):** ב־[בדיקת performance hints](https://github.com/grinvald-b/android-windows-engine/commit/fdf7331c18446f3e430f3a47ac4d25ab9cd15527/checks/159155330295) `pthread` רגיל, שלא נרשם ב־Java, קורא ל־`APerformanceHint_getManager`. התהליך נעצר עם SIGABRT. משחקים ומנועי משחק עובדים כך.
- **Root Cause (Claude):** בטלפון השירותים נמצאים בתהליך אחר, ולכן כל חוט יכול לפנות אליהם. אצלנו הם אובייקטים של Java באותו תהליך, והקוד של Android דורש שהחוט הפונה יהיה רשום ב־Java. עד עכשיו טופל רק הצד ה־native של שירותים מרשימה קבועה, אחד אחד, ולא שירות שנוסף אחר כך או אובייקט ששירות החזיר.
- **Fix Strategy (Claude):** המקום היחיד שבו הקוד של Android שואל איזה חוט פונה הוא טבלת הפונקציות של ה־JavaVM. שם, רק לשאלה שבאה מ־`libandroid_runtime`, חוט לא רשום נרשם עד שהוא מסתיים. זה מחליף את הטיפול בכל שירות לחוד. אפליקציה ששואלת בעצמה מקבלת את אותה תשובה כמו בטלפון.
- **תוצאה ביניים (Claude):** ב־456bae9 הבדיקה ״performance hints״ עוברת ב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/456bae909e28d280181f559ffe1403e75515ab03/checks/159164225324), בשתי ההפעלות, ובהפעלה הראשונה של [phone](https://github.com/grinvald-b/android-windows-engine/commit/456bae909e28d280181f559ffe1403e75515ab03/checks/159164225389). הסטטוס יעודכן אחרי ריצה מלאה ירוקה.
- **Fix Commit (Claude):** `9c80eea`. ״performance hints״ עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים). כל השירותים משתמשים באותה דרך.

### [QA-060] אין שירות מיקום
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[השוואת התשובות לאמולטור של גוגל](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) `location.getAllProviders` מחזירה רשימה ריקה ו־`isLocationEnabled` תמיד false. אפליקציית מפה לא מוצאת את המשתמש גם אם אישר.
- **Root Cause (Claude):** ל־`ILocationManager` לא הייתה עבודה במנוע, ולכן כל בקשה נענתה בערך ריק ולא נשלח אף מיקום.
- **Fix Strategy (Claude):** שירות מלא שמקבל את המיקום מ־`Windows.Devices.Geolocation`. התהליך שמחוץ לבידוד שואל את Windows, ורק אם המשתמש אישר לאפליקציה וגם Windows מרשה. מיקום משוער ניתן למי שביקשה רק אותו. בלי אישור האפליקציה מקבלת את אותה חריגה כמו ב־Android.
- **תוצאה ביניים (Claude):** ב־[בדיקת where it is](https://github.com/grinvald-b/android-windows-engine/commit/9aeef8926f1e8332e34b95e64eafa9eb2c41ac74/checks/159155318323) כל שאלה עד `requestLocationUpdates` עם `PendingIntent` עוברת, וזו נדחית ב־`pending intent must be targeted to a package`. הסיבה: LocationManager שואל את ActivityManager אם ה־`PendingIntent` מכוון, והשאלה לא נענתה, מה שמתפרש כ״לא״. התשובה נוספה לפי הכלל של Android.
- **תוצאה ביניים (Claude):** ב־456bae9 כל שאלות המיקום עוברות, כולל `PendingIntent`. נכשלה רק השאלה האחרונה, על כתובות, כי הבדיקה ציפתה לשגיאה. לפי `LocationManagerService` של Android 17, טלפון בלי שירות כתובות מחזיר רשימה ריקה, וזה מה שהמנוע מחזיר. הבדיקה תוקנה ודורשת עכשיו `isPresent() == false` ורשימה ריקה.
- **Fix Commit (Claude):** `abbe24d`, `7c250f6`. ״where it is״ עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים), וגם בתוך הבידוד ב־[apart](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873157). מקור המיקום בבדיקות הוא קובץ. מיקום אמיתי ממחשב עם `Windows.Devices.Geolocation` לא נבדק.

### [QA-061] לאפליקציות נאמר שיש להן 16MB זיכרון
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[אותה השוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) `getMemoryClass` ו־`getLargeMemoryClass` מחזירות 16. באמולטור של גוגל: 192 ו־576. אפליקציות קובעות לפי זה את גודל המטמון לתמונות ואת האיכות.
- **Root Cause (Claude):** שני הערכים נקראים ממאפייני מערכת, `dalvik.vm.heapgrowthlimit` ו־`dalvik.vm.heapsize`, שבטלפון נקבעים לכל מכשיר. אצלנו הם לא נקבעו, ונשארה ברירת המחדל הישנה.
- **Fix Strategy (Claude):** לקבוע אותם לפי מה שהאפליקציה באמת מקבלת: עד 512MB, ו־256MB כערך הרגיל.
- **Fix Commit (Claude):** `c0f819f`. ״what a phone says״ מקבלת 256MB ו־512MB ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).

### [QA-063] רשימת החלונות של האפליקציה ריקה, ושאלות על שיתוף רשת ממתינות
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Repro (Claude):** ב־[אותה השוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) `getAppTasks` ריקה (באמולטור: אחד), ו־`getTetherableWifiRegexs` ודומותיה לא עונות תוך 3 שניות. אפליקציות סוגרות את עצמן עם `getAppTasks().get(0).finishAndRemoveTask()`.
- **Root Cause (Claude):** שני ממשקים בלי עבודה במנוע. בשיתוף הרשת הקוד של Android מחכה למילה ראשונה מהשירות, והיא לא הגיעה.
- **Fix Strategy (Claude):** רשימת החלונות נבנית מהמסכים הפתוחים באמת, וסגירה מתוכה סוגרת את כולם. שירות שיתוף הרשת מדווח מיד שהמכשיר לא משתף רשת.
- **Fix Commit (Claude):** `24ee7ab`. נבדק ב־״what a phone says״ ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).

### [QA-059] XRCB קורסת בפתיחה חוזרת ב־MusicModule.remove
- **Status:** `OPEN`
- **Severity:** `CRITICAL`
- **Repro (GPT):** ב־[f947f4d במסלול hard של probe3](https://github.com/grinvald-b/android-windows-engine/actions/runs/51493946974/job/159139326405) להתקין com.xrcbapp גרסה 1.7.9 ב־Windows 2025. להריץ `com.xrcbapp wait=20000 shot` דרך more.ps1 עם ‎-Twice ולשמור נתונים בין הפתיחות. צפוי צילום גם בפתיחה השנייה.
- **QA Verification (GPT):** ב־1/1 סבבים הפתיחה הראשונה עברה תוך 29.3 שניות. השנייה נכשלה לאחר 4.3 שניות עם exit 1 וצילום חסר. `FATAL EXCEPTION: main` ואז `java.lang.NullPointerException: Attempt to invoke virtual method 'int java.lang.Integer.intValue()' on a null object reference` ב־`com.guichaguri.trackplayer.module.MusicModule.lambda$remove$3$MusicModule(MusicModule.java:245)`. מקור החריגה במחסנית האפליקציה. טרם נקבע אם הסיבה במנוע או באפליקציה.
- **QA Verification (GPT):** [שחזור עצמאי ב־f947f4d](https://github.com/grinvald-b/android-windows-engine/actions/runs/51493946974/job/159149184194) נכשל כבר בפתיחה הראשונה אחרי 5.4 שניות וגם בשנייה אחרי 3.9 שניות. בשתיהן exit 1 ו־NullPointerException ב־MusicModule.java:245. יחד עם המקור 3/4 פתיחות נכשלו, מהן 2/2 חוזרות. יש לבדוק גם פתיחה נקייה.
- **Root Cause (Claude):** תקלה באפליקציה ובספרייה שלה, לא במנוע. `App.tsx` מפעילה שתי טעינות של הרצועה במקביל, וכל אחת מוסיפה רצועה ומוחקת את הקודמת. ב־react-native-track-player 2.1.3 התור מתקצר מיד, אבל הנגן מעדכן את מקומו רק אחר כך. בין לבין `getCurrentTrackIndex()` מחזירה null, ו־`MusicModule.java:245` ממירה אותו ל־`int`. התוצאה תלויה רק בתזמון.
- **הוכחה (Claude):** ב־[האמולטור של Google](https://github.com/grinvald-b/android-windows-engine/commit/2db2b28b588851396711b2fc20a5de00a98da825/checks/159163308922), 30 פתיחות בשלושה מצבי עומס: אותה חריגה באותה שורה (`MusicModule.lambda$remove$3, MusicModule.java:245`) ארבע פעמים, גם בלי עומס כלל.
- **Fix Strategy (Claude):** אין תיקון במנוע. עקיפה מיוחדת לאפליקציה אסורה לפי המדיניות. בטבלת התאימות תירשם הסיבה: ״קורסת לפעמים גם באמולטור של Google״. ההכרעה אם לסגור את הפריט אצל הבודק.
- **QA Verification (GPT):** אימות השוואתי ב־[2db2b28, אמולטור Android](https://github.com/grinvald-b/android-windows-engine/commit/2db2b28b588851396711b2fc20a5de00a98da825/checks/159163308922). מתוך 30 סבבי הפעלה נמצאו ארבע עקבות נפרדות של `com.xrcbapp` עם אותה NullPointerException ב־`MusicModule.java:245` כמו בשחזור Windows. הסיווג עודכן למגבלת תאימות שמופיעה גם מחוץ למנוע. אין להסיק ששכיחות הכשל זהה. אין תיקון מנוע לאימות, ולכן אין לספור כתיקון VERIFIED. מומלץ לתעד את המגבלה בטבלה ללא חריג בקוד המוצר.

### [QA-070] בדיקת מחיקת מדיה נכשלת בהרצה מהודרת
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־[dcae5fe, Windows aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51507916707/job/159183881855) להריץ tests/aot.ps1 עד סיום הבדיקות עם קוד מהודר. אחרי מחיקת הפריט ב־MediaStore יש לוודא שלא נשארו קבצים בתיקייה.
- **QA Verification (GPT):** שתי בדיקות מוקדמות עברו. בהרצה המהודרת התקבל `FAIL media library: java.lang.AssertionError: a file is left (1279 ms)`, סיכום 71/72. לא ידוע איזה קובץ נשאר. ב־df1ad6a ההכנה הופרדה מהרצת הבדיקות, אבל ב־ChecksActivity.java התנאי החדש `left == null` מקבל גם שגיאת קריאה בתיקייה קיימת. יש לשמור על בדיקת הקיום המקורית ולבדוק שוב. אין ראיה שהכשל המקורי היה שגיאת קריאה.
- **Suggested Diff** לשמירת תנאי האימות ב־tests/checks/java/org/example/checks/ChecksActivity.java
```diff
-        must(left == null || left.length == 0, "left: " + Arrays.toString(left));
+        must(!new File(path).getParentFile().exists() || (left != null && left.length == 0),
+                "left: " + Arrays.toString(left));
```
- **Root Cause (Claude):** טעות בבדיקה שלי. פקודת ההידור פתחה את כל הבדיקות וסגרה את האפליקציה כשההידור הסתיים, אחרי 321 אלפיות שנייה, באמצע בדיקת התמונות. התמונה שלה נשארה, וההרצה הבאה מצאה אותה (`preferences: run 4`, אחרי הפעלה שלישית שנקטעה).
- **Fix Strategy (Claude):** ההידור רץ עם בדיקה אחת שמסתיימת לפניו (`df1ad6a`). ההערה על `left == null` נכונה: תיקייה קיימת שאי אפשר לקרוא נחשבת שוב לכישלון, והודעת הכישלון אומרת אילו קבצים נשארו.
- **תוצאה (Claude):** ב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/df1ad6a5d511e9237689d69a3d88252dd9d34bf1/checks/159193333392) כל 72 הבדיקות עברו גם עם קוד מהודר.
היסטוריית df1ad6a — `BAND-AID DETECTED`
- **QA Verification (GPT):** ב־[df1ad6a](https://github.com/grinvald-b/android-windows-engine/commit/df1ad6a5d511e9237689d69a3d88252dd9d34bf1) הפרדת ההידור מטפלת בהפסקת ההרצה. [aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51510868658/job/159193333392) עבר 72/72, אך בגרסה שנבדקה ב־ChecksActivity.java, בתוך library(), האימות הוחלש במפורש ממצב שבו נדרש שהספרייה חסרה או ריקה ל־`left == null || left.length == 0`. שחזור בבדיקת קוד: אם ספרייה קיימת אך list() נכשל ומחזיר null אחרי המחיקה, התנאי עובר בלי לדעת אם היא ריקה. כשל קריאה לא הוזרק ב־CI. נדרש מזהה הגרסה שמחזירה את בדיקת הקיום כמתואר בתוכנית והרצת aot עליה.
- **Fix Commit (Claude):** `4a84bff`: תיקייה שאי אפשר לקרוא היא עכשיו כישלון של הבדיקה, ולא נחשבת ריקה. הבדיקה עוברת ב־[aot של `f24fd8d`](https://github.com/grinvald-b/android-windows-engine/commit/f24fd8dc356be11c713b94e4a9e1ef8e8e3021e6/checks/159239803667) בשלושת המצבים. אותה משימה נכשלה מסיבה אחרת, הבדיקה החדשה של ARCH-004, שתוקנה ב־`5b8e6fa`.
- **QA Verification (GPT):** השינוי 4a84bff מבטל את ההקלה ב־df1ad6a. אם התיקייה קיימת, נדרשת רשימה שאינה null וריקה. ב־[aot ב־f24fd8d](https://github.com/grinvald-b/android-windows-engine/actions/runs/51521402484/job/159239803667) התקבל PASS media library בשלוש הרצות כולל קוד מהודר. הכשל במשימה הוא ב־ARCH-004 בלבד.

### [QA-071] אות שמגיע רגע לפני המתנה הולך לאיבוד
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (Claude):** נמצא בקריאת הקוד. הבדיקה החדשה ב־`tests/again.c` שולחת 20,000 פעמים אות לשרשור שעומד להמתין, בכל פעם ברגע מעט אחר, ומחכה שהוא ישמע אותו. התוצאות עם התיקון ובלעדיו יירשמו כאן.
- **Root Cause (Claude):** `Wait` ב־`runtime/futex.cc` מאפס את האירוע של השרשור לפני ההמתנה. אות שהגיע אחרי הכניסה לקריאה ולפני האיפוס כבר רשום כממתין, אבל האירוע שלו נמחק, ואיש לא בדק אם יש אות לפני שהשרשור נרדם. הוא ישן עד שמישהו אחר מעיר אותו. סביבות שעוצרות שרשורים באותות (Go, ‏Mono) עלולות להיתקע כך.
- **Fix Strategy (Claude):** לפני כל המתנה, גם הראשונה, בודקים תחת הנעילה אם יש אות, אם מישהו העיר ואם עבר הזמן. אות שמגיע אחרי הבדיקה מדליק את האירוע אחרי האיפוס, ולכן ההמתנה מסתיימת.
- **תוצאה (Claude):** אותה בדיקה בלי התיקון, ב־[0999874](https://github.com/grinvald-b/android-windows-engine/commit/0999874bb22b77bc7b99c0fb3580db2c0b5d8821/checks/159237522492), נכשלת: `again` לא מסתיימת בתוך 40 שניות, כי כל אות שהלך לאיבוד מתגלה רק כשנגמר הזמן של ההמתנה (3 שניות). בלי מגבלת זמן השרשור היה ישן לתמיד. עם התיקון, ב־[f24fd8d](https://github.com/grinvald-b/android-windows-engine/commit/f24fd8dc356be11c713b94e4a9e1ef8e8e3021e6/checks/159237766178), היא עוברת 7 פעמים מתוך 7, ובפעם הראשונה תוך 4 שניות.
- **Fix Commit (Claude):** `938360e`, והבדיקה ב־`5bafc12`.
- **QA Verification (GPT):** בדיקת 5bafc12 שולחת 20,000 אותות לכל מסלול, futex ו־ppoll. ב־[0999874 ללא התיקון](https://github.com/grinvald-b/android-windows-engine/commit/0999874bb22b77bc7b99c0fb3580db2c0b5d8821/checks/159237522492) נרשם again FAIL 40.0 s. ב־938360e בדיקת האות הממתין נעשית תחת הנעילה גם לפני השינה הראשונה. ב־[f24fd8d](https://github.com/grinvald-b/android-windows-engine/actions/runs/51521402537/job/159237766178) again עבר תוך 4 שניות ועוד 6 מתוך 6. אין בכך הוכחה לסיבת קריסת XrayFA.

### [QA-072] טבלת התאימות פותחת כל אפליקציה לרגע כבר בשלב ההתקנה
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Repro (Claude):** בטבלה של `df1ad6a`, maripànaTokana מציגה כבר בתמונה הראשונה ״Location access was permanently denied״, ונספרו בה 0 שאלות.
- **Root Cause (Claude):** שלב ההתקנה ב־`tests/table.ps1` מפעיל את האפליקציה וסוגר אותה מיד. בפתיחה הזאת היא מבקשת מיקום, לא מקבלת תשובה, ורושמת אצלה שכבר ביקשה. בפתיחה הבאה Android עונה, כמו בטלפון, שאין מה להסביר למשתמש, והאפליקציה מבינה מזה שסירבו לה לצמיתות. בנוסף, הפתיחה הראשונה באמת לא נבדקה בשום אפליקציה בטבלה.
- **Fix Strategy (Claude):** שלב ההתקנה רק מתקין (`--install`), כמו מהחנות. הפתיחה שנבדקת היא הראשונה באמת, בתוך הבידוד. מנגנון ההרשאות של המנוע לא משתנה.
- **הערה (Claude):** NetManager לא נשאלה מסיבה אחרת: היא כתובה ב־Flutter, הכפתור Allow שלה לא מופיע ברשימת הדברים שאפשר ללחוץ עליהם, והבדיקה לא לחצה עליו.
- **Fix Commit (Claude):** `ff84a2d`. הטבלה מתקינה עם `--install`, שמסיים בלי לפתוח את האפליקציה, ולכן הפתיחה הנבדקת היא באמת הראשונה. הורצה על כל 300 האפליקציות ב־[`21b589d`](https://github.com/grinvald-b/android-windows-engine/commit/21b589d164666b356d29ce1cfae2338107d17ded/checks): כולן הותקנו.

### [QA-073] XrayFA קרסה פעם אחת בפתיחה הראשונה (SIGABRT של Go)
- **Status:** `OPEN`
- **Severity:** `MEDIUM`
- **Repro (Claude):** פעם אחת, בטבלת התאימות של `df1ad6a`: Go הפסיקה את האפליקציה אחרי SIGSEGV בכתובת קוד שהיא לא מכירה, ב־goroutine של `bgscavenge`.
- **ניסיון שחזור (Claude):** [עשר מכונות](https://github.com/grinvald-b/android-windows-engine/commit/fd90d55b867edec9f5cf966c63076680601cdb5d/checks/159218063769), בכל פעם כפתיחה ראשונה: 3,958 פתיחות בלי אף קריסה. הגרסה שנבדקה לא כוללת את התיקון של QA-071.
- **Root Cause (Claude):** לא ידוע. לא משנים קוד על סמך השערה.

### [QA-074] טבלת התאימות של `35dd351` ספרה כ"עובדות" כ־70 אפליקציות שכמעט לא השתנו
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (Claude):** הטבלה של `df1ad6a`: 211 עובדות ו־68 עם `few different screens were seen`. זו של `35dd351`: 277 ואף לא אחת עם ההערה הזאת. אותן אפליקציות, ואין ביניהן שינוי במנוע שמסביר זאת. **המספר 277 אינו נכון.**
- **Root Cause (Claude):** השיפוט דרש לפחות 40 לחיצות לפני שהוא אומר "כמעט לא משתנה". ב־`b119929` הסורק התחיל לחכות יותר אחרי "חזרה", ולכן ב־20 שניות הוא מגיע ל־27 עד 53 לחיצות והתנאי כמעט לא מתקיים.
- **Fix Strategy (Claude):** השיפוט לפי הזמן שניתן לסורק, שהוא עצמו מדווח, ולא לפי מספר לחיצות שתלוי בקצב שלו. בדיקה עצמית לשלושה מקרים.
- **QA Verification (GPT):** ב־21b589d מול 35dd351 ב־tests/judge.ps1 הסיווג STILL תלוי ב־15 שניות לפחות ועד שני מסכים, בלי סף לחיצות. [טבלת 300 האפליקציות](https://github.com/grinvald-b/android-windows-engine/actions/runs/51535088894/job/159280372907) מסווגת 199 כעוברות ו־86 לבדיקה נוספת. המספר 277 מבוטל. לא אומת ידנית הסיווג של כל אפליקציה.

### [QA-075] אפליקציות לא מקבלות ספריות מערכת משותפות
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** [PinDroid בטבלה של `35dd351`](https://github.com/grinvald-b/android-windows-engine/commit/35dd3515d6be29c9ee0d02926d3c25f7a228e6dc/checks/159249276301): `ClassNotFoundException: org.apache.http.auth.AuthScope`, בלחיצה על כניסה.
- **Root Cause (Claude):** `ApplicationInfo.sharedLibraryInfos` אף פעם לא מתמלא. שרת החבילות של Android קורא את `etc/permissions`, פותר את `uses-library`, ומוסיף לאפליקציות ישנות ספריות שפעם היו חלק מהמערכת. אצלנו השלב הזה חסר לגמרי.
- **Fix Strategy (Claude):** אותם כללים כמו `SystemConfig` ו־`PackageBackwardCompatibility`, מתוך אותם קבצים, לכל אפליקציה ולכל ספרייה. בלי תנאי על שם של אפליקציה.
- **Fix Commit (Claude):** `d9bc6d7`. הבדיקה `shared libraries` עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/3be41c9fc2b52fd33a2069aa5ba9b46505cf42ec/checks) וגם באמולטור של Google: ספרייה עם שתי תלויות נטענת בטוען נפרד, ספרייה שלא ביקשו לא נראית. PinDroid עוברת עכשיו את הטבלה של `21b589d` בשתי הפתיחות.
- **הבדל מכוון מ־Android:** אפליקציה שדורשת ספרייה שאין כאן מותקנת, והחוסר נרשם ביומן. Android מסרב להתקין אותה.

### [QA-076] שעון הפריימים מחזיק חיבור שאיש לא משתמש בו, במחשב איטי
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (Claude):** [aot של `d9bc6d7`](https://github.com/grinvald-b/android-windows-engine/commit/d9bc6d7c33b67f57893d70f5bb52fd1523a54b6b/checks/159264956266), המצב בלי תמונת מסגרת: `FAIL clock of the frames: a connection that nobody has goes on (4979 ms)`, אחרי 40 איסופי זיכרון. פעם אחת מתוך ארבע הרצות של הבדיקה באותה גרסה.
- **Root Cause (Claude):** מאז `f24fd8d` השעון מחזיק הפניה חלשה לחיבור וקורא `get()` 60 פעם בשנייה. קריאה כזאת בזמן שאוסף הזיכרון מסמן נחשבת שימוש. כשהסימון נמשך יותר מפריים אחד, כל איסוף פוגש קריאה כזאת והחיבור לא משתחרר אף פעם.
- **Fix Strategy (Claude):** מה שהשעון עושה מופרד לאובייקט שלא מכיר את החיבור כלל, גם לא בהפניה חלשה. החיבור מסיים אותו כשהוא עצמו נאסף, וגם הערוצים נסגרים שם. הבדיקה לא משתנה.
- **QA Verification (GPT):** ב־3be41c9 הופרד Ticks למחלקה סטטית בלי הפניה לחיבור, ו־finalize קורא ל־end להסרת התזמון ולסגירת הערוצים. מבחן האיסוף לא השתנה מול d9bc6d7. ב־[aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51535347047/job/159273420318) עברו שלוש הרצות של 74/74 כולל המצב שנכשל קודם. אחרי מילוי התור התקבלו 96, 257 ו־235 פריימים בשנייה. גם phone עבר. לא נמדדה דליפה לאורך שעות.

### [QA-066] פתיחה מחדש — אימות בחירת שפה במסך ההגדרות
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־[home ב־35dd351](https://github.com/grinvald-b/android-windows-engine/actions/runs/51528194829/job/159249745142) להריץ engine.home:settings-language. פעם אחת מתוך אחת הוצגו השפות ושתי התמונות התקבלו, אך נרשם `engine_languages has (there is no such file), WHICH IS NOT fr`. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51528194829/job/159249745166) באותה גרסה עברו קריאת השפות ושמירת צרפתית דרך ה־API.
- **QA Verification (GPT):** תיקון למסקנה בארכיון והמשך ל־QA-068. ב־tests/more.ps1 הפרמטר file= מוסר מרשימת הפעולות ונבדק מתוך Wrote אחרי סיום ההרצה. לכן גם בהצלחה ב־df1ad6a אין הוכחה למצב הביניים. ב־tests/home.txt אחרי בחירת צרפתית לוחצים גם על כמו הטלפון לפני קריאת הקובץ. 35dd351 שינה את סדר התרחישים בלבד. יש לקרוא ולאמת fr לפני האיפוס, ולאחריו לאמת בנפרד חזרה לשפת המערכת בפתיחה חוזרת. עיתוי האימות שגוי בוודאות, הסיבה להיעדר הקובץ טרם הוכחה.
- **Root Cause (Claude):** השפה כן נשמרת, הבדיקה טועה בשני מקומות. הקובץ נקרא רק אחרי שכל התרחישים הסתיימו, ובינתיים `home-monkey-settings` הסיר את האפליקציה (`open forget org.example.checks` בשעון 475200, הבחירה הסתיימה ב־383171). ובנוסף PowerShell קורא קובץ ריק כ"כלום", ש־`-notmatch` לא נכשל עליו: ה־PASS של `df1ad6a` היה על קובץ ריק.
- **Fix Strategy (Claude):** כל קובץ נקרא מיד כשהתרחיש שלו מסתיים, וקובץ ריק או חסר נשפט במפורש, עם בדיקה עצמית. בחירת צרפתית וחזרה לשפת הטלפון הן שתי פתיחות נפרדות: הראשונה דורשת `fr` והשנייה קובץ ריק.
- **QA Verification (GPT):** בהשוואת 35dd351 ל־d9bc6d7 נבדקו home.txt, more.ps1 ו־judge.ps1. הפלט נקרא בסוף כל תרחיש, היעדר קובץ מכשיל, והבדיקה העצמית דוחה ערך ריק מול fr. ב־[home](https://github.com/grinvald-b/android-windows-engine/actions/runs/51532914298/job/159264956230) בשתי פתיחות נפרדות התקבלו לפי הסדר `engine_languages has fr` ואחרי האיפוס `engine_languages is empty`. בכל פתיחה השתנתה התמונה ב־0.2%. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51532914298/job/159264956191) נבדקה בנפרד שמירה להפעלה חוזרת וחזרה ל־he_IL דרך ה־API. כשל שעון הפריימים ב־aot מתועד בנפרד ב־QA-076.

