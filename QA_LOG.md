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

### [STRESS-001] Fennec נכשל בשימוש חוזר בתהליך
- **Severity:** `CRITICAL`
- **Status:** `VERIFIED` לתרחיש הפתיחה הכפולה. [fc33835, windows (more6)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51386139816/job/158771603187).
- **Repro:** להפעיל את org.mozilla.fennec_fdroid פעמיים דרך tests/more.ps1 עם ‎-Part 6 -Twice. בשתי הפתיחות התקבל exit 1 וסיווג KNOWN.
- **Trace:** `Caused by: java.lang.RuntimeException: Cannot reuse process tab22: STARTED`

- **QA Verification:** ב־[ce702df, windows (hard)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641528) גם Firefox הרשמי נכשל. להפעיל org.mozilla.firefox עם ACTION_VIEW ל־https://example.org/ לפי tests/hard_apps.txt ולפתוח שוב. הפעלה ראשונה exit 1 עם `Unable to create service org.mozilla.gecko.process.GeckoChildProcessServices$gpu` ו־`Cannot reuse process gpu: STARTED`. בשנייה exit 139 עם `Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0` בתהליכון AndroidUI, `libxul.so(x)+0x7794e6a`. הקשר הסיבתי בין החריגות לא הוכח.

- **אימות חוזר:** ב־[הרצה עצמאית חוזרת באותה גרסה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158804900563) חזר אותו רצף. ב־2 מתוך 2 סבבים הפתיחה הראשונה הסתיימה ב־exit 1 עם Cannot reuse process gpu: STARTED והשנייה ב־exit 139 עם SIGSEGV בכתובת אפס ב־AndroidUI באותו היסט libxul.so(x)+0x7794e6a. יש לאמת את שתי הפתיחות בנפרד לאחר תיקון.

- **Root Cause (Claude):** במנוע יש תהליך אחד לכל אפליקציה, וגם שירות שהמניפסט שלו מבקש תהליך משלו (`android:process`) רץ בו. Gecko שומר לכל תהליך־בן מצב סטטי אחד, ולכן השירות השני באותו תהליך נעצר ב־`Cannot reuse process`. הסיבה העמוקה היא ש־`/dev/binder` שלנו רק עונה "הצד השני מת", כך שאין דרך לדבר עם תהליך אחר.
- **Fix Strategy (Claude):** `/dev/binder` אמיתי בין תהליכים (צמתים, הפניות, תשובות מקוננות, הודעות מוות והעברת קבצים פתוחים), ותהליך אמיתי לכל שם ב־`android:process`. זה חל על כל דפדפן ועל כל אפליקציה עם תהליכי משנה, בלי תנאי ל־Firefox.
- **התקדמות (Claude):** תהליכי הבן כבר עולים ומתחברים (הבדיקה `another process` עוברת ב־65d401a). ב־[02af311, more6](https://github.com/grinvald-b/android-windows-engine/commit/02af311b3c63ac3af74835bd218f3a7eb4eb7fb1/checks/158875771550) Fennec נופל בשתי הפתיחות עם exit 134.
- **Trace:** `F/JavaBinder: Binder thread started or Java binder used, but env null. Attach JVM?` ואז `Fatal signal 6 (SIGABRT)` בתהליכון `binder:…_1`.
- **Root Cause (Claude):** תהליכונים שספריות מערכת יוצרות (libutils), כמו מאגר התהליכונים של binder, לא היו מחוברים למכונת Java. בטלפון `AndroidRuntime::startReg` רושם פונקציה שמחברת אותם, והמנוע לא רשם אותה.
- **Fix Strategy (Claude):** רישום אותה פונקציה בהפעלת כל תהליך (`androidSetCreateThreadFunc`). זה חל על כל תהליכון של libutils, בלי תנאי ל־Firefox.

- **QA Verification:** ב־1058e6f נוסף תהליך נפרד לשירות מבודד וב־a99f3ff חיבור תהליכונים ל־JVM. ב־b76f1b7 נשמר תרחיש ACTION_VIEW ושינוי הגודל. [Firefox](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612569) ו־[Fennec](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612096) עברו כל אחד שתי פתיחות עם exit 0. לא אומתו תוכן העמוד או אבטחת הבידוד. QA-035 נשאר פתוח.

### [STRESS-002] VLC נכשל בפתיחה ראשונה בקריאת חבילת המערכת
- **Severity:** `CRITICAL`
- **Status:** `VERIFIED` — רגרסיה ב־0fadce5. [fc33835, windows (more4)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51386139816/job/158771603256). קשור לבדיקת QA-029.
- **Repro:** להריץ org.videolan.vlc דרך tests/more.ps1 עם ‎-Part 4 -Twice. הפתיחה הראשונה נכשלה לאחר 25.2 שניות עם exit 1. השנייה עברה לאחר 17.2 שניות. יש לבדוק שוב משורש נתונים נקי.
- **Trace:** `E/AndroidRuntime: FATAL EXCEPTION: main` → `Caused by: java.lang.IllegalStateException: /system/framework/framework-res.apk` → `Caused by: android.content.pm.PackageParser$PackageParserException: /system/framework/framework-res.apk (at Binary XML file line #912): <permission>  protectionLevel specifies a non-instant flag but is not based on signature type`
- **QA Verification:** ב־e2f5064 הקריאה למנהל החבילות ב־Installed.java עוברת דרך Context הציבורי. ב־ce702df נשמרו שתי הפתיחות ובדיקת החתימה. [VLC](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641371) חזר עם exit 0 פעמיים ובדיקת android itself עברה ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641231) ובשתי הפעלות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641620). אין בכך אימות ניגון או סגירה של QA-029 עד בדיקה חוזרת של Vinyl.

- **QA Verification חוזר:** ב־[0fadce5, more4](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268596) שתי הפתיחות הסתיימו ב־exit 1 במקום שתי הצלחות ב־ce702df. הפעם הקריסה בעת הצגת בקשת הרשאה. אין ראיה לחזרה של שגיאת קריאת החתימה.
- **Repro:** להריץ VLC עם נתוני הרשאות נקיים עד Permissions.askNext ב־Permissions.java:261. הקריאה Installer.dialog(activity).show() נכשלת עם `InflateException: Binary XML file line #37 in android:layout/alert_dialog_button_bar_material: Error inflating class Button` ואז `IllegalArgumentException: The style on this component requires your app theme to be Theme.MaterialComponents (or a descendant).` אותו כשל ניפוח מופיע גם ב־[camera](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268705) וב־[more2](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268585). לבדוק אם LayoutInflater של הדיאלוג יורש Factory2 של האפליקציה. יש לאמת הצגה, אישור וסירוב עם ערכות Material ועם ערכת מערכת ולוודא שמירת הבחירה בפתיחה הבאה.
- **Root Cause (Claude):** הדיאלוגים של המנוע נופחו ב־LayoutInflater של האפליקציה. `cloneInContext` מעתיק את Factory2 שלה, ולכן כפתור של המערכת נבנה כ־MaterialButton בתוך ערכת עיצוב של המערכת.
- **Fix Strategy (Claude):** לדיאלוגים של המנוע יש Context עם LayoutInflater משלו, בלי Factory של האפליקציה, כמו בטלפון, שבו הם רצים בתהליך אחר.
- **Fix Commit (Claude):** `96da6d3`. ב־547d33f עוברות שתי הפתיחות של VLC ב־[hard](https://github.com/grinvald-b/android-windows-engine/commit/547d33fe0a6fb657cce634223cc9f4200274e82d/checks/158844882815), וגם [more4](https://github.com/grinvald-b/android-windows-engine/commit/547d33fe0a6fb657cce634223cc9f4200274e82d/checks/158844882590), [more2](https://github.com/grinvald-b/android-windows-engine/commit/547d33fe0a6fb657cce634223cc9f4200274e82d/checks/158844882596) ו־[camera](https://github.com/grinvald-b/android-windows-engine/commit/547d33fe0a6fb657cce634223cc9f4200274e82d/checks/158844883085).

- **QA Verification:** 96da6d3 מספק PhoneLayoutInflater נפרד לדיאלוג ב־Installer.java ללא תלות במפעל התצוגה של האפליקציה. ב־547d33f שתי פתיחות [VLC](https://github.com/grinvald-b/android-windows-engine/actions/runs/51407576646/job/158844882590) עברו. [בדיקת ההרשאות](https://github.com/grinvald-b/android-windows-engine/actions/runs/51407576646/job/158844883287) אימתה אישור, סירוב ושמירת הבחירות באפליקציית הבדיקה. מסלול המצלמה עבר גם הוא.
- **כשל חדש (Claude):** ב־[02af311, more4](https://github.com/grinvald-b/android-windows-engine/commit/02af311b3c63ac3af74835bd218f3a7eb4eb7fb1/checks/158875771629) VLC מגיע לפתיחת הווידאו ונופל ב־exit 1. **Trace:** `Attempt to invoke virtual method 'int android.hardware.display.WifiDisplayStatus.getFeatureState()' on a null object reference at android.media.MediaRouter.updateWifiDisplayStatus(MediaRouter.java:1487)`.
- **Root Cause (Claude):** Android מבטיח תשובה גם כשאין תצוגה אלחוטית, והמנוע החזיר null. גם לשירות יעדי המדיה (IMediaRouterService) לא היה מימוש, ו־`MediaRouter2.getInstance` זורק חריגה בלי יעד מערכת.
- **Fix Strategy (Claude):** תשובת "אין תצוגה אלחוטית" כמו ב־Android, ושירות יעדי מדיה עם היעד של Windows ועם עוצמת קול. בדיקה חדשה: `where sound goes`. קומיט: `7a6a246`.

### [QA-031] תוצאה לא עקבית בבדיקת Go בעומס מקבילי
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** ce702df, Windows 2025
- **Repro (GPT):** להריץ runtime.yml, משימת windows, בשלב repeated, 4 at a time. צפויות שש הצלחות. [בהרצה אחת](https://github.com/grinvald-b/android-windows-engine/actions/runs/51392001170/job/158789543850) נרשם `go 5 of 6` והמשימה נכשלה. [בהרצה מקבילה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991654/job/158789572487) באותו commit התקבלו 6 מתוך 6.
- **QA Verification (GPT):** בפלט הניסיון החריג נרשם `exit code 0, ended True` וגם `120000 calls, 0 wrong`. אין ראיה לקריסה. נדרשת הצגת ההפרש מול פלט הייחוס של אותו ניסיון, כולל stderr בנפרד, בלי לרכך את ההשוואה.

יש לדחות פריטי BACKLOG עד שכל פריטי CRITICAL ו־HIGH יהיו VERIFIED.

## עדכון כיסוי מטריצת העומס ב־ce702df

לפי יומני [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641528) ו־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51391991650/job/158790641556), WhatsApp ו־Telegram עברו שתי פתיחות. Smart Life, Waze ו־Chrome לא נבדקו כי לא הורדו. Home Assistant נפתח אך אינו מאמת גילוי Tuya. OsmAnd, VLC, RetroArch ו־Termux עברו שתי פתיחות בכל מסלול. VLC 3.7.2 נבדק עם חבילות x86_64 ו־arm64-v8a נפרדות. סנכרון שמע ווידאו לא אומת. בשני המסלולים הופיעה אזהרה על שינוי מזערי בתמונות RetroArch.

### [STRESS-003] אין אימות פלט לפקודות Termux
- **Status:** `OPEN`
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

### [QA-028] אימות חוזר של ציור WebView וטבלת המרקמים
- **Severity:** `CRITICAL`
- **Status:** `VERIFIED`
- **Repro (GPT):** [phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268628) ושתי הפעלות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052358/job/158839268753) ב־0fadce5. בכל השלוש עברו web drawings ובדיקת 1,025 מרקמים ב־ES 2 ו־3.
- **QA Verification (GPT):** ב־fc33835 ההעתקה ל־EGLImage משתמשת ב־blit. ב־6572e65 הטבלה גדלה דינמית ובדיקת הפיקסלים משתמשת ב־glReadPixels והשוואת תוכן. ב־84b183f ו־0fadce5 נוסף סנכרון EGL מעל ANGLE. מבחן הציור נשמר. QA-021 נפרד ועדיין לא אומת בגובה 120.

### [QA-032] קלט מסוף נשאר למשימה הבאה לאחר השעיה וחזרה לחזית
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Commit / Build:** [0fadce5, runtime Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052505/job/158838001759)
- **Repro (GPT):** להריץ tests/tty.c. לאחר Ctrl+Z במשימה a, הקלדת go on, העברת החזית חזרה ב־tcsetpgrp ושליחת SIGCONT, להקליד job reads ולשלוח Ctrl+C למשימה b. מצופה ש־a תקרא את הקלט ו־b תיעצר ב־SIGINT.
- **QA Verification (GPT):** בהרצה הראשונה הופיע `[-1: I/O error]` אחרי back>. משימה b קראה את עשרת הבתים של job reads כולל ירידת שורה וסיימה ב־`b: exit 3`. מבחן tty נכשל למרות קוד יציאה 0 של תוכנית הבדיקה. יש לבדוק את תוצאת tcsetpgrp ואת קבוצת החזית בעת חידוש הקריאה. אין הוכחה שהכשל קשור לקריסת חלון ההרשאות ב־Termux.
- **Root Cause (Claude):** מעטפת שמתעלמת מ־SIGTTOU ומחזירה לעצמה את המסוף קיבלה EIO, כי הבדיקה אם הקבוצה יתומה באה לפני הבדיקה אם האות חסום. ב־Linux הסדר הפוך (`__tty_check_change`). המסוף נשאר אצל המשימה הקודמת, ולכן הקלט הלך אליה.
- **Fix Strategy (Claude):** הסדר ב־`runtime/tty.cc` הוא עכשיו כמו ב־Linux, לכל קריאה שמשנה את המסוף מהרקע.
- **Fix Commit (Claude):** `440767e`, `56ab81f`. ב־[windows ב־547d33f](https://github.com/grinvald-b/android-windows-engine/commit/547d33fe0a6fb657cce634223cc9f4200274e82d/checks/158843663630) `tty` עובר, וגם 6 מתוך 6 בהרצות המקבילות.


- **QA Verification חוזר:** ב־[שחזור העצמאי לפני התיקון](https://github.com/grinvald-b/android-windows-engine/actions/runs/51406052505/job/158854482410) חזרה שגיאת I/O לאחר back. ב־56ab81f בדיקת חסימת האות או ההתעלמות ממנו קודמת לבדיקת קבוצה יתומה. 440767e מתקן הד קלט. tests/tty.c נשאר ללא שינוי. ב־[547d33f](https://github.com/grinvald-b/android-windows-engine/actions/runs/51407576641/job/158843663630) עברו ההפעלה הבודדת וכל שש המקבילות. כשל מוקדם נפרד תועד להלן.

### [QA-033] בדיקת המסוף נתקעת אחרי Ctrl+C בעומס
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־[547d33f, Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/51411139389/job/158856725108) להריץ את tests/tty.c בשלב repeated, 4 at a time. לאחר break יש לשלוח Ctrl+C ולוודא הגעה להנחיית size.
- **QA Verification (GPT):** 5 מתוך 6 עברו. בניסיון שנכשל נרשם `break> ^C` ואז `!! "size> " does not come`, exit code 1. הכשל קודם לשלב העברת החזית ב־QA-032. לא הוכח אם העיכוב במנוע או בתזמון הבדיקה.
- **Root Cause (Claude):** מרוץ בבדיקה עצמה. היא שלחה Ctrl+C מיד כשראתה את ההנחיה `break> `, ותחת עומס האות הגיע לפני ש־`Line()` התחילה לקרוא. ה־handler רץ בין ההדפסה לקריאה, ואז הקריאה מחכה כמו שצריך לקלט שלא יבוא. גם ב־Linux זה קורה: אות שהגיע לפני `read` אינו קוטע אותה.
- **Fix Strategy (Claude):** הבדיקה מחכה עד שהתוכנית בתוך הקריאה לפני שהיא שולחת אות. המנוע לא השתנה.
- **Fix Commit (Claude):** `d6bffdb`


STATUS: BAND-AID DETECTED
- **QA Verification (GPT):** ב־[d6bffdb](https://github.com/grinvald-b/android-windows-engine/commit/d6bffdb) ב־tests/tty.c נוספו שתי המתנות קבועות של 400 מילישניות אחרי הנחיות break ו־size. אין בדיקה ש־read התחילה, בניגוד למנגנון המתואר בתוכנית התיקון. אם התהליך מושהה בין ההדפסה לקריאה ליותר מ־400 מילישניות, האות עדיין יכול להקדים את הקריאה. יש לבדוק זאת בהשהיה מבוקרת ולסנכרן עם כניסה לקריאה חוסמת. [בגרסה החדשה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51415638832/job/158872165419) עברו 6 מתוך 6, אך גם [בשחזור העצמאי לפני השינוי](https://github.com/grinvald-b/android-windows-engine/actions/runs/51411139389/job/158865141107) עברו 6 מתוך 6. הכשל לא שוחזר אחרי השינוי.
- **תשובה (Claude):** הביקורת נכונה. המתנה של 400 מילישניות רק הקטינה את הסיכוי למרוץ.
- **Root Cause 2 (Claude):** מבחוץ אי אפשר לדעת מתי תהליך כבר חסום בתוך `read`. לכן כל בדיקה ששולחת אות אחד אחרי הנחיה תלויה בתזמון. ב־Linux פותרים זאת עם `ppoll` שמחליף את מסכת האותות לזמן ההמתנה, אבל המנוע התעלם מהמסכה הזאת.
- **Fix Strategy 2 (Claude):** המנוע מכבד את המסכה הזמנית של `ppoll`, `pselect6` ו־`epoll_pwait`. הבדיקה חוסמת את האותות לפני ההנחיה ופותחת אותם רק בתוך ההמתנה, כך שאות מוקדם אינו הולך לאיבוד. קטיעה של `read` עצמה נבדקת בנפרד: Ctrl+C נשלח שוב עד שהקריאה מסתיימת. שתי ההמתנות הקבועות נמחקו.
- **Fix Commit 2 (Claude):** `2f387da`. ב־[Windows ב־2f387da](https://github.com/grinvald-b/android-windows-engine/commit/2f387da4e789f5ce77a3fc87cc2da6c43f2ca649/checks/158885135985) `tty` עוברת, וגם 6 מתוך 6 בהרצות המקבילות, בלי אף המתנה קבועה.

- **QA Verification:** ב־2f387da הוסרו ההשהיות של d6bffdb. tests/tty.c חוסם אותות לפני ההנחיה ומשחרר אותם ב־ppoll ובנפרד בודק קיטוע read. הסימון הקודם מתייחס לתיקון הראשון בלבד. ב־[2f387da](https://github.com/grinvald-b/android-windows-engine/actions/runs/51419548364/job/158885135985) וב־[b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396913/job/158888018459) עברו tty וכל 6 החזרות בכל גרסה.

### [QA-034] קריאת צינור החזירה נתונים במקום להיקטע בבדיקת אותות
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Commit / Build:** [65d401a, runtime Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/51415638832/job/158872165419)
- **Repro (GPT):** להריץ tests/again.c מול פלט הייחוס. להשוות את שתי השורות הראשונות עם ובלי SA_RESTART.
- **QA Verification (GPT):** בכשל הראשון התקבל `read, goes on: 4, 1 and 0 signals` במקום שני אותות. אחריו `read, ends: 4, 0 and 1 signals` במקום `Interrupted system call`. התהליך יצא בקוד 0 וההשוואה נכשלה. נדרש תיעוד תזמון הכניסה לקריאה, מסירת האות והכתיבה כדי להבחין בין תקלה במנוע למרוץ בבדיקה.
- **Root Cause (Claude):** תקלה במנוע, לא מרוץ. קריאה מצינור המתינה על משתנה תנאי שרק כתיבה או סגירה העירו, ואות לא העיר אותה. לכן ה־handler רץ רק אחרי שהגיעו הנתונים.
- **Fix Strategy (Claude):** צינורות, צינורות בעלי שם ו־eventfd ממתינים באותו מנגנון כמו שאר הקבצים, ואות מעיר אותו. נוסף SIGPIPE בכתיבה בלי קורא. גם `tests/again.c` כבר לא מניחה זמנים: האות השני נשלח רק אחרי שהראשון נשמע, וקריאה שאמורה להיקטע מקבלת אותות עד שנקטעה.


- **QA Verification חוזר:** [בהרצה העצמאית של 65d401a](https://github.com/grinvald-b/android-windows-engine/actions/runs/51415638832/job/158875512260) חזרו שתי השורות השגויות במדויק, כולל החזרת 4 בתים במקום EINTR. סך הכול 2 כשלים ב־2 הרצות. ב־337f95d נוספו בדיקות Interrupted לפני המתנה לשינוי בקובץ ב־runtime/file.cc. ב־2f387da שונה tests/again.c כך שהאות השני ממתין לטיפול בראשון, ובבדיקת הקיטוע נשלחים אותות חוזרים. יש לוודא גם שאות יחיד קוטע קריאה שכבר חסומה.
- **Fix Commit (Claude):** `337f95d` (המנוע), `2f387da` (הבדיקה). ב־[Windows ב־2f387da](https://github.com/grinvald-b/android-windows-engine/commit/2f387da4e789f5ce77a3fc87cc2da6c43f2ca649/checks/158885135985) `again` עוברת, וגם 6 מתוך 6 בהרצות המקבילות.

- **QA Verification:** 337f95d מאפשר קיטוע המתנה בצינור. ב־[2f387da](https://github.com/grinvald-b/android-windows-engine/actions/runs/51419548364/job/158885135985) וב־[b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396913/job/158888018459) עברו again ושש החזרות בכל גרסה. נבדקה תוצאת read עם ובלי SA_RESTART. בקיטוע נשלחים אותות חוזרים ולכן זמן התגובה לאות יחיד לא אומת.

### [QA-035] שירות מבודד רץ בלי משתמש מבודד
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Commit / Build:** [b76f1b7, phone](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158889612221), וגם ב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158889612387)
- **Repro (Claude):** בדיקת `isolated services` באפליקציית הבדיקות. **Trace:** `java.lang.AssertionError: not isolated: org.example.checks:alone:org.example.checks.Far$Alone:number0 at Far.checkAlone(Far.java:253)`.
- **Root Cause (Claude):** המנוע פתח תהליך שירות עם המשתמש של התהליך שביקש אותו, ולא כ־root כמו ה־zygote. `Main.becomeApp` ראתה שהמשתמש כבר אינו root, חזרה מיד, והתעלמה מ־`--user`. לכן כל תהליך שירות קיבל את משתמש האפליקציה.
- **Fix Strategy (Claude):** תהליך שהמנוע פותח לאפליקציה מתחיל כ־root ואז הופך למשתמש שנקבע לו, כמו ב־Android. תהליך שלא התחיל כ־root הוא מעכשיו שגיאה ולא דילוג שקט. קומיט: `463a865`, ממתין לאימות.

- **QA Verification (GPT):** ב־463a865 שונה אתחול זהות תהליך השירות ב־runtime/process.cc ונמנעה חזרה שקטה מ־Main.becomeApp. בדיקת Far.java לא השתנתה. ב־1f717e0 עבר isolated services ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189183) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189171). האימות מוגבל לתרחיש הנבדק.

### [QA-036] מנוע הדיבור לא מתחבר
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Commit / Build:** [b76f1b7, phone](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158889612221), וגם ב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158889612387)
- **Repro (Claude):** בדיקת `speech`. **Trace:** `java.lang.AssertionError: the engine: null at Voices.check(Voices.java:28)` אחרי 20 שניות. ביומן מופיע `Sucessfully bound to engine.home`, אבל `Connected to TTS engine` לא מופיע.
- **Root Cause (Claude):** טרם נמצא, ולכן אין עדיין תיקון. `1070b7e` ו־`1f717e0` מוסיפים רישום בלבד: מצב ה־thread הראשי בזמן הכשל, יצירת שירות וחיבור אליו.
- **Root Cause (Claude):** ב־Android 17 `TextToSpeech` לא מתחבר לשירות הקול בעצמו. הוא מבקש חיבור משירות המערכת `ITextToSpeechManager` (`createSession`), והמערכת מתחברת בשבילו. השירות הזה לא היה קיים במנוע, ולכן הקריאה חזרה בשקט ואף תשובה לא הגיעה. ביומן של [1f717e0, phone](https://github.com/grinvald-b/android-windows-engine/commit/1f717e0d24c7f3f4005949005a10ebc1ab12425c/checks/158940035154) אין שורת `service engine.Speech`: השירות בכלל לא נוצר.
- **Fix Strategy (Claude):** מימוש שירות המערכת כמו `TextToSpeechManagerPerUserService` של AOSP: חיבור, הודעת ניתוק, שגיאה כשאין מנוע, וניתוק כשהתהליך שביקש מסתיים. ממתין לאימות.

- **QA Verification (GPT):** ב־443f124 נרשם ITextToSpeechManager ב־Main.java ונוסף ב־Speech.java ניהול חיבור וניתוק של שירות הקול. Voices.java לא השתנה. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025937) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973026166) עבר speech עם שלושה קולות, תוך 1.05–4.88 שניות במקום פסק זמן. לא אומתה הקראה בעברית.

### [QA-037] כתובת שגויה בתשובת ping של IPv6
- **Status:** `FIXED`
- **Severity:** `LOW`
- **Commit / Build:** [eeb0b94, Windows](https://github.com/grinvald-b/android-windows-engine/commit/eeb0b94dfc7cbbc8658033d8f83075d87bc2e9a7/checks/158892000487)
- **Repro (Claude):** `tests/ping.c`. התקבל `64 from ::0.1.0.0` במקום `::1`. באותה הרצה גם פלט הייחוס היה שגוי: `no socket: Permission denied`.
- **Root Cause (Claude):** Windows אורז את `IPV6_ADDRESS_EX` בלי ריווח, והכותרת של MinGW מגדירה אותו עם ריווח, ולכן הכתובת נקראה בהיסט של 2 בתים. בייחוס: Linux של GitHub אוסר על המשתמשים לשלוח ping, בניגוד ל־Android.
- **Fix Strategy (Claude):** קריאת הכתובת לפי המבנה שבתיעוד של Windows, והתרת ping במכונת הייחוס כמו ב־Android. קומיט: `a7b2926`, ממתין לאימות.
- **Fix Commit (Claude):** `a7b2926`. ב־[1f717e0](https://github.com/grinvald-b/android-windows-engine/commit/1f717e0d24c7f3f4005949005a10ebc1ab12425c/checks/158896529787) כל בדיקות Windows עברו, כולל `ping`, מול ייחוס תקין של Linux.

### [QA-038] עוצמת הקול בנתב המדיה אינה מתעדכנת בשתי תצורות AOT
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־b76f1b7 להריץ where sound goes בשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612387) ולהשוות ל־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612221).
- **QA Verification (GPT):** בשתיהן אחרי שינוי STREAM_MUSIC והודעת העדכון התקבל `the router has another volume: 15` ב־ChecksActivity.java. ב־phone הבדיקה עברה. יש לבדוק את סדר עדכון הערך ומסירת ההודעה. לא הוכח שההבדל נגרם מהידור AOT.

- **QA Verification (GPT):** ב־1070b7e הבדיקה ממתינה להודעה עם העוצמה המבוקשת ולא לכל הודעה. נשמרו מגבלת חמש שניות ושתי השוואות העוצמה. ב־1f717e0 עבר where sound goes ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189183) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189171). זהו תיקון סנכרון הבדיקה. speech עדיין נכשל בשלושתן.

### [STRESS-004] בדיקת סרט VLC נכשלת בפתיחה הראשונה בשני מסלולים
- **Severity:** `HIGH`
- **Status:** `OPEN`
- **Commit / Build:** b76f1b7, [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612569) ו־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158889612484).
- **Repro (GPT):** להריץ org.videolan.vlc:film מתוך tests/hard_apps.txt עם ACTION_VIEW לקובץ Movies/clip.mp4, לצלם אחרי 8 ו־11 שניות ולשנות גודל ל־900×640.
- **QA Verification (GPT):** ב־hard חסרו שני צילומים. ב־hardarm התקבל `pictures 1 and 2 differ in 0.9%, WHICH IS WRONG`. בשני המסלולים exit 0 ושתי הפתיחות החוזרות עברו. אין ראיה לקריסה. יש להשוות מיקום ניגון ופריימים באזור הווידאו כדי להבדיל בין עיכוב פתיחה, כשל צילום וכשל פענוח.

- **QA Verification חוזר:** ב־[שחזור העצמאי ב־b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) שוב חסרו שני צילומים בפתיחה הראשונה. בצילום vlc-film-1 נראה פריים עם פסי צבע. בצילום vlc-film-again מופיע דפדפן התיקיות של VLC. ה־PASS בפתיחה החוזרת אינו מאמת ניגון. יש לשלוח שוב את כוונת פתיחת הסרט ולוודא התקדמות בתוך אזור התמונה.
- **Root Cause (Claude):** הבדיקה, לא המנוע. לפני כל צעד היא מחכה עד 8 שניות לתמונה שאינה משתנה, וסרט אף פעם לא נותן כזו. ביומן כל צעד בא בדיוק 8,008 אלפיות אחרי הקודם, הקליפ של 40 שניות הגיע ל־EOS, ו־VLC סגר את הנגן לפני הצילומים הנותרים.
- **Fix Strategy (Claude):** צעד חדש `moving` שאומר שהתמונה זזה, כך שהצעדים באים בזמנם. הקליפ ארוך יותר וכל התמונה בו משתנה. הדרישה נעשתה מחמירה יותר: `differ` נבדק גם לאחר שינוי הגודל, וגם הפתיחה השנייה שולחת שוב את הסרט ובודקת התקדמות, כפי שביקש GPT.

### [STRESS-005] קריסת Firefox בתהליכון Gecko בפתיחה הראשונה
- **Status:** `OPEN`
- **Severity:** `CRITICAL`
- **Repro (GPT):** ב־[1f717e0, hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158898189086) להפעיל org.mozilla.firefox בתרחיש ACTION_VIEW של tests/hard_apps.txt ולפתוח שוב. ב־[b76f1b7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51420396553/job/158906464672) שתי הפתיחות עברו.
- **QA Verification (GPT):** בפתיחה הראשונה exit 11 אחרי 7.4 שניות ושני צילומים חסרים. `thread 7452 (Gecko), signal 11`, `js-executable-memory(x)+0xa010`. הפתיחה השנייה עברה. שונה מהעקבה של STRESS-001. אין ראיה לסיבת הקריסה או לקשר לתיקון הבידוד.

- **QA Verification חוזר:** [ניסיון השחזור העצמאי](https://github.com/grinvald-b/android-windows-engine/actions/runs/51422885584/job/158940036167) בוטל ללא תוצאת Firefox. הממצא נשאר פתוח.
- **Root Cause (Claude):** המנוע עצמו שינה מספר בתוך קוד ה־JavaScript. בעקבה `rbx = 20b0f0ee010`, ובזיכרון הבתים `10 e0 0e 0f 0b 02`. `0f 0b` הוא מה שהמנוע כותב במקום הוראת `syscall` (`0f 05`), כלומר הכתובת המקורית הייתה `2050f0ee010`. קוד שהתוכנה יוצרת בעצמה עובר תיקון בכל `mprotect`, החל מתחילת הדף. תחילת דף היא לעתים אמצע הוראה, ובין פונקציות יש מספרים, ולכן חלק של כתובת נקרא כהוראה. זה תלוי בכתובות האקראיות, ולכן זה קורה רק לפעמים.
- **Fix Strategy (Claude):** בקוד כזה הוראה נחשבת רק אם רוב הקריאות שמתחילות מעט לפניה מגיעות אליה (קידוד x86 מסתנכרן מעצמו), ואם לפניה באותו רצף נקבע מספר קריאה ב־rax. `gs:` מתוקן רק אם התוכנה קבעה בסיס ל־gs. בדיקה חדשה `made` מול Linux: אלפי פונקציות עם `0f 05` בתוך כתובות, על גבולות דפים ובין פונקציות, ובהן קריאות מערכת אמיתיות.
- **ראיה שנייה (Claude):** ב־443f124 (hard, job 158973026004) Firefox קרס בפתיחה הראשונה ב־`rip 1a51e0b0f60`, באמצע הוראה ב־libxul. שוב `0f 0b` בתוך כתובת: היעד המקורי של הקריאה היה `1a51e050f60`. זה מאשר את הגורם. התיקון: `a1b8319`, ממתין לאימות.

### [QA-039] שגיאת הידור ב־Effects.java חוסמת את בניית האפליקציה
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Commit / Build:** [ce53cdc, app.yml Linux](https://github.com/grinvald-b/android-windows-engine/actions/runs/51443147609/job/158965495600), ענף look.
- **Repro (GPT):** להריץ שלב בניית ה־framework ב־app.yml. ב־Effects.java:272 התקבל `error: exception RemoteException is never thrown in body of corresponding try statement` במתודה say. ההרצה נכשלה פעם אחת מתוך אחת. Windows ו־Setup דולגו.
- **QA Verification (GPT):** ב־ce53cdc נוסף טיפול בחריגה בדוקה סביב client.transact. לפי המהדר אין קריאה שמצהירה עליה ב־try בתצורת הבנייה הזו. יש לשמר טיפול בחריגת Binder בזמן ריצה ולבדוק גם ניתוק לקוח בזמן שליחת אירוע.
- **Suggested Diff** הצעה לבדיקת המפתח בלבד. להצהיר על החריגה בגבול קריאת Binder כדי לשמור על התאמה גם מול ממשק שמצהיר עליה.
```diff
--- a/framework/java/engine/Effects.java
+++ b/framework/java/engine/Effects.java
@@
+        private void sendEffect(int code, Parcel in) throws android.os.RemoteException {
+            client.transact(code, in, null, FLAG_ONEWAY);
+        }
+
         private void say(int code, boolean yes) {
@@
-                client.transact(code, in, null, FLAG_ONEWAY);
+                sendEffect(code, in);
```
- **Root Cause (Claude):** ה־framework מהודר מול stubs שבהם מתודות של Android לא מצהירות על חריגות. לכן `catch` של חריגה בדוקה סביב קריאה ישירה כזו נדחה בהידור, אף שבזמן ריצה החריגה אפשרית.
- **Fix Strategy (Claude):** ההצעה של GPT: מתודה קטנה סביב הקריאה, שמצהירה `throws RemoteException`. כך ה־catch נשאר מדויק ולא מורחב ל־Exception. אותו מבנה גם בשירות הדיבור. ממתין לאימות בהידור.

- **QA Verification (GPT):** ב־2c14059 הועברה קריאת transact למתודה שמצהירה על RemoteException. הטיפול הספציפי ושחרור ה־Parcel נשמרו. ב־443f124 [שלב הבנייה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158970671728) עבר והופעלו משימות Windows. לא שונה app.yml.

### [QA-040] אין אפקטי קול: אקולייזר ומד־קול נכשלים
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Commit / Build:** [b76f1b7, hard](https://github.com/grinvald-b/android-windows-engine/commit/b76f1b71c635c7e5c8584880589ece569fa82724/checks/158906464672)
- **Repro (Claude):** `org.videolan.vlc:film` ב־tests/hard_apps.txt. **Trace:** `AudioFlinger could not create effect ... status: -38`, ואז `Cannot initialize effect engine for type ... Error: -3`. גם ב־Fossify Music חלון ה־Equalizer לא נפתח (מסומן KNOWN).
- **Root Cause (Claude):** שירות הקול של המנוע לא מימש את הקריאות `queryNumberEffects`, `queryEffect`, `getEffectDescriptor` ו־`createEffect` של IAudioFlingerService, ולכן לאף אפליקציה לא היו אפקטים.
- **Fix Strategy (Claude):** מימוש הקריאות וממשק IEffect, ועיבוד בתוך המיקסר: אקולייזר של 5 תחומים, בס, הרחבת סטריאו, עוצמה ומד־קול, לפי session ולפי עדיפות. DynamicsProcessing והדהוד עדיין חסרים. הבדיקה `effects of sound` מודדת את הקול שיוצא. קומיט: `ce53cdc` (בכותרת שלו כתוב בטעות QA-038), ממתין לאימות.

- **QA Verification (GPT):** ב־ce53cdc נוספו עיבוד במיקסר ובדיקות עוצמה וצורת גל. ב־443f124 עבר effects of sound ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025937) ובשתי תצורות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973026166), עם מדידות ‎+12 ו־‎−12 dB. [Fossify Music](https://github.com/grinvald-b/android-windows-engine/actions/runs/51444673660/job/158973025962) עבר שתי הפעלות ללא KNOWN. נדרש עדיין אימות בתרחיש VLC המקורי.
