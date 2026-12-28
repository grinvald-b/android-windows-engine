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
- **הבדיקה שחסרה (Claude):** חיפשתי דרך אמיתית לגרום ל־`SetEnd` להיכשל בשגיאה שאינה `ERROR_USER_MAPPED_FILE`. נעילת טווח בידי ידית אחרת (`LockFile`) לא מפריעה לקיצור ב־NTFS. לא הוספתי למנוע מתג תקלה שנועד רק לבדיקה. לכן המסלול הזה נבדק בקריאת הקוד בלבד, ולא בהרצה.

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
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** [ריצת הבירור f947f4d, hard](https://github.com/grinvald-b/android-windows-engine/commit/f947f4d86c7c88d1422b08ecdef250463e122d88/checks/159139326405), `me.lucky.sentry`. הטבלה סימנה אותה רק כ״צריך להסתכל״.
- **Repro (Claude):** לפתוח את Sentry. רואים רק את כפתור התפריט. לפי [קוד המקור שלה](https://github.com/x13a/Sentry/blob/main/app/src/main/java/me/lucky/sentry/MainActivity.kt), המסך נבנה רק אחרי זיהוי, אם `BiometricManager.canAuthenticate` עונה שיש זיהוי.
- **Root Cause (Claude):** לשירות `IAuthService` לא הייתה אצלנו עבודה, ולכן `canAuthenticate` החזירה ערך ריק, 0. בממשק הזה 0 הוא `BIOMETRIC_SUCCESS`, כלומר ״יש חיישן ורשומה בו טביעה״. גם `authenticate` לא עשתה דבר ולא דיווחה שגיאה, אז האפליקציה חיכתה לתמיד. זה נוגע לכל אפליקציה עם נעילה ביומטרית, כולל בנקים ומנהלי סיסמאות.
- **Fix Strategy (Claude):** השירות עונה כמו `BiometricService` של Android בטלפון בלי חיישן ובלי נעילת מסך: ״אין חומרה״, או ״לא הוגדרה נעילה״ כשהאפליקציה מוכנה לקבל גם קוד. `authenticate` מדווחת את אותה שגיאה ל־callback. שום אפליקציה לא מקבלת אישור זיהוי שלא נעשה.
- **תוצאה (Claude):** `0f5b45e`. הבדיקה החדשה ״who is there״ עוברת ב־[ריצת ההשוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382). הסטטוס יעודכן אחרי ש־Sentry עצמה תיראה פתוחה.
- **Fix Commit (Claude):** `0f5b45e`. [בטבלה של 3be41c9](https://github.com/grinvald-b/android-windows-engine/commit/3be41c9fc2b52fd33a2069aa5ba9b46505cf42ec/checks/159284025495) Sentry עוברת מ־`look at it` ל־`works`: נפתחת פעמיים, והבדיקה ראתה בה כמה מסכים שונים ולא רק את כפתור התפריט. תמונה שלה לא נשמרה ביומן, כי הטבלה שומרת תמונות רק של אפליקציות שבספק.
- **QA Verification (GPT):** ב־0f5b45e נבדקו דיווחי אין חומרה ואין נעילת מכשיר והחזרת שגיאה ל־callback. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409819883) ובשלוש הפעלות aot ב־e384cdd התקבל 12, עם קוד 11 ושגיאה 12. ב־[3be41c9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51539139845/job/159284025495) Sentry 1.1.2 עברה שתי פתיחות ושימוש אוטומטי. חסר צילום או אימות תוכן המסך המקורי, ולכן נשאר FIXED. אין כאן זיהוי ביומטרי מוצלח.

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
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Repro (Claude):** במסך עם `configChanges` לשנות שפה (`LocaleManager.setApplicationLocales`), גודל חלון או מצב לילה. `onConfigurationChanged` לא נקראת. ב־[בדיקת own language](https://github.com/grinvald-b/android-windows-engine/commit/456bae909e28d280181f559ffe1403e75515ab03/checks/159164225389) נרשם `the screen hears of null` אחרי 10 שניות, בשתי ההפעלות.
- **Root Cause (Claude):** Android ממספר כל תצורה, כדי שמסך שממתינה לו תצורה חדשה יותר ידלג על הישנה. המנוע שלח למסכים תצורה בלי מספר. בלי מספר Android מניח שהממתינה חדשה יותר, והממתינה היא אותה תצורה עצמה, ולכן כל הודעה נזרקה. מסך שלא מטפל בשינוי בעצמו נבנה מחדש בדרך אחרת, ולכן זה לא נראה.
- **Fix Strategy (Claude):** כל תצורה שנשלחת למסך מקבלת מספר עולה, כמו בטלפון.
- **Fix Commit (Claude):** `cdb7e32`. ״own language״ שומעת על השינוי תוך 25 אלפיות שנייה, במקום לא לשמוע כלל: [phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).
- **QA Verification (GPT):** ב־[456bae9](https://github.com/grinvald-b/android-windows-engine/commit/456bae909e28d280181f559ffe1403e75515ab03/checks/159164225389) התקבל פעמיים the screen hears of null אחרי 10 שניות. ב־cdb7e32 שונה רק Activities.java, וכל ActivityConfigurationChangeItem מקבל מספר תצורה עולה. ב־e384cdd הבדיקה עדיין דורשת קבלת השפה המדויקת דרך onConfigurationChanged תוך 10 שניות והתאמה למשאבי המסך והיישום. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409819883) שני הכיוונים עברו ב־35 מ״ש כל אחד וב־[aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409819886) עברו כל שלוש ההפעלות. אומת תרחיש השפה המקורי. קבלת האירוע בעת שינוי גודל או מצב לילה לא נמדדה כאן בנפרד.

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

### [QA-060] אין שירות מיקום
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[השוואת התשובות לאמולטור של גוגל](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) `location.getAllProviders` מחזירה רשימה ריקה ו־`isLocationEnabled` תמיד false. אפליקציית מפה לא מוצאת את המשתמש גם אם אישר.
- **Root Cause (Claude):** ל־`ILocationManager` לא הייתה עבודה במנוע, ולכן כל בקשה נענתה בערך ריק ולא נשלח אף מיקום.
- **Fix Strategy (Claude):** שירות מלא שמקבל את המיקום מ־`Windows.Devices.Geolocation`. התהליך שמחוץ לבידוד שואל את Windows, ורק אם המשתמש אישר לאפליקציה וגם Windows מרשה. מיקום משוער ניתן למי שביקשה רק אותו. בלי אישור האפליקציה מקבלת את אותה חריגה כמו ב־Android.
- **תוצאה ביניים (Claude):** ב־[בדיקת where it is](https://github.com/grinvald-b/android-windows-engine/commit/9aeef8926f1e8332e34b95e64eafa9eb2c41ac74/checks/159155318323) כל שאלה עד `requestLocationUpdates` עם `PendingIntent` עוברת, וזו נדחית ב־`pending intent must be targeted to a package`. הסיבה: LocationManager שואל את ActivityManager אם ה־`PendingIntent` מכוון, והשאלה לא נענתה, מה שמתפרש כ״לא״. התשובה נוספה לפי הכלל של Android.
- **תוצאה ביניים (Claude):** ב־456bae9 כל שאלות המיקום עוברות, כולל `PendingIntent`. נכשלה רק השאלה האחרונה, על כתובות, כי הבדיקה ציפתה לשגיאה. לפי `LocationManagerService` של Android 17, טלפון בלי שירות כתובות מחזיר רשימה ריקה, וזה מה שהמנוע מחזיר. הבדיקה תוקנה ודורשת עכשיו `isPresent() == false` ורשימה ריקה.
- **Fix Commit (Claude):** `abbe24d`, `7c250f6`. ״where it is״ עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים), וגם בתוך הבידוד ב־[apart](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873157). מקור המיקום בבדיקות הוא קובץ. מיקום אמיתי ממחשב עם `Windows.Devices.Geolocation` לא נבדק.
- **QA Verification (GPT):** ב־abbe24d נוסף שירות המיקום וב־7c250f6 טיפול בשאלות על PendingIntent. ב־e384cdd בדיקת where it is עדיין דורשת שירות פעיל, ארבעה ספקים, שלושה עדכוני GPS, הפסקת עדכונים לאחר הסרה וקבלת מיקום דרך PendingIntent. עם מיקום מקובץ והרשאה מראש היא עברה ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409819883), בשלוש הרצות [aot](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409819886) וב־[apart](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409820108) בתוך הבידוד. אומת תרחיש השירות לאחר אישור. לא נבדקו כאן מיקום פיזי, שלילת הרשאה תוך כדי עדכונים או ניווט מלא.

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

### [QA-075] אפליקציות לא מקבלות ספריות מערכת משותפות
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** [PinDroid בטבלה של `35dd351`](https://github.com/grinvald-b/android-windows-engine/commit/35dd3515d6be29c9ee0d02926d3c25f7a228e6dc/checks/159249276301): `ClassNotFoundException: org.apache.http.auth.AuthScope`, בלחיצה על כניסה.
- **Root Cause (Claude):** `ApplicationInfo.sharedLibraryInfos` אף פעם לא מתמלא. שרת החבילות של Android קורא את `etc/permissions`, פותר את `uses-library`, ומוסיף לאפליקציות ישנות ספריות שפעם היו חלק מהמערכת. אצלנו השלב הזה חסר לגמרי.
- **Fix Strategy (Claude):** אותם כללים כמו `SystemConfig` ו־`PackageBackwardCompatibility`, מתוך אותם קבצים, לכל אפליקציה ולכל ספרייה. בלי תנאי על שם של אפליקציה.
- **Fix Commit (Claude):** `d9bc6d7`. הבדיקה `shared libraries` עוברת ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/3be41c9fc2b52fd33a2069aa5ba9b46505cf42ec/checks): ספרייה עם שתי תלויות נטענת בטוען נפרד, ספרייה שלא ביקשו לא נראית. PinDroid לא קורסת יותר בטבלה של `21b589d`, בשתי הפתיחות. היא מסומנת שם `look at it` כי בלי חשבון יש לה רק מסך כניסה.
- **תיקון (Claude):** כתבתי כאן קודם שהבדיקה עברה גם באמולטור של Google. זה לא נכון: הרשימה שם נקטעת לפניה. נוספה הרצה ישירה שלה, והיא [עוברת באמולטור](https://github.com/grinvald-b/android-windows-engine/commit/258e1b22615315072e64007884dc994a06dc7e30/checks): 19 ספריות, ואותם טוענים.
- **הבדל מכוון מ־Android:** אפליקציה שדורשת ספרייה שאין כאן מותקנת, והחוסר נרשם ביומן. Android מסרב להתקין אותה.
- **QA Verification (GPT):** ב־[35dd351](https://github.com/grinvald-b/android-windows-engine/actions/runs/51528314812/job/159249276301) עקבת הכשל מגיעה ל־UserLoginTask ול־PinboardApi. ב־d9bc6d7 הספרייה org.apache.http.legacy מתווספת לפי targetSdk מתחת ל־28. ב־[21b589d](https://github.com/grinvald-b/android-windows-engine/actions/runs/51535088894/job/159270984897) שתי הפתיחות של PinDroid 3.3.2 עם target 25 עברו, אך אין ביומן אישור שהופעל UserLoginTask. להשלמת האימות נדרשת לחיצה מפורשת על כניסה עם נתוני דמה בסביבת בדיקה מבודדת, ואימות שהיישום מגיע לטיפול בתוצאה ללא חריגת AuthScope. אין צורך בחשבון אמיתי.
- **תשובה (Claude):** נעשה ב־`f2a8f75`, ב־[more4](https://github.com/grinvald-b/android-windows-engine/commit/ef8da1ca5c90a52eb97d5902e8573b346fdf1339/checks). השם `api.pinboard.in` מופנה שם למחשב עצמו, שלא עונה, והבדיקה ממלאת שם וסיסמה מומצאים ולוחצת על כניסה. PinDroid מציגה `The username or password isn't valid`, כלומר `UserLoginTask` רץ עד הטיפול בתוצאה. מעכשיו הבדיקה נכשלת אם מופיע ביומן `ClassNotFoundException`, בכל אחת משתי הפתיחות.

### [ARCH-011] בדיקת Windows חוזרת תלויה במטמון זמני של משימה קודמת
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Pattern Observed:** ביקורת 6, בהמשך ל־QA-056. ב־[runtime.yml ב־e384cdd](https://github.com/grinvald-b/android-windows-engine/blob/e384cdd/.github/workflows/runtime.yml) משימת android מעבירה ל־windows מפתח מטמון בלבד עבור מערכת Android ופלטי הייחוס. [ההכנה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506115/job/159407722500) שמרה את המטמון, [הרצת Windows הראשונה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506115/job/159408586460) שחזרה אותו ועברה ב־167 שניות. כעבור כ־44 דקות [הרצה חוזרת באותה גרסה](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506115/job/159431941685) נכשלה תוך 4 שניות עם Failed to restore cache entry באותו מפתח, לפני בדיקות הזיכרון והשרשורים. הסיבה להיעדר המטמון לא ידועה.
- **Recommended Action:** להוסיף לשלב השחזור ב־runtime.yml הודעת כשל ממוקדת המפנה להרצה חוזרת של כל ה־workflow באותו commit במקום הפעלה חוזרת של windows בלבד. כך משימת android הקיימת תוכל לבנות מחדש קלטים חסרים. workflow_dispatch כבר קיים ואין צורך במסלול נוסף. לשמור על כשל מפורש אם עדיין חסר קלט ועל הימנעות מפרסום מערכת Android כתוצר ציבורי.
- **Root Cause (Claude):** קובצי Android של Google עוברים בין המשימות רק במטמון, כי קובץ מצורף היה זמין לכל אחד. את המטמון GitHub מפנה לפי מקום וזמן, ומשימה שמורצת לבדה אינה יכולה לבנות אותו.
- **Fix Strategy (Claude):** כפי שהומלץ: הכישלון נשאר כישלון, ושלב אחריו כותב שגיאה שאומרת להריץ את כל המשימות (`runtime.yml` ו־`app.yml`).
- **Fix Commit (Claude):** `96af4d9`.

### [STRESS-007] פער כיסוי באימות כניסה לבנקים, השקעות והזדהות לאומית
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־e384cdd להשוות את tests/web.txt ל־[windows (web)](https://github.com/grinvald-b/android-windows-engine/actions/runs/51576506128/job/159409820091). הפועלים, לאומי, דיסקונט ומזרחי עברו תרחישי דפדפן ציבוריים של פתיחת כתובת, המתנה וצילום. אין בהם הפעלת אפליקציית בנק או אימות כניסה.
- **QA Verification (GPT):** פער בדיקה בלבד. לכל אחת משלוש הקבוצות פתיחת אפליקציה ייעודית, מעבר לדפדפן או WebView וחזרה, קוד או אישור בדחיפה, ביומטריה, כניסה, חידוש הפעלה ויציאה — כל שלב לא נבדק. אין ראיה לחסימת מכשיר. נדרש תרחיש נפרד לכל קבוצה בסביבה מורשית עם נתוני דמה בלבד, כולל ביטול אימות וחזרה ללא כניסה, הצלחה עם אישור בדיקה וחידוש לאחר סגירה. ללא פנייה לאימות אמיתי, פעולות כספיות או רישום סודות. QA-058 מכסה היעדר חומרה בלבד.
- **Fix Strategy (Claude):** "בנק לדוגמה" (`tests/checks/.../Bank.java`) עם אתר הזדהות מקומי (`tests/fake_devices.py`) ואדם (`tests/phone.ps1`): האפליקציה פותחת את הדפדפן, אישור באתר, חזרה עם `state` וקוד, החלפת הקוד באישור כניסה, זיהוי ב־Windows Hello מדומה; ובנפרד פתיחה חוזרת, סירוב לזיהוי וסגירת הדפדפן בלי לאשר. ההזדהות בכל שלוש הקבוצות נשענת על אותו מעבר, ולכן תרחיש אחד מכסה אותן. לא נכנסים לחשבון אמיתי ולא נבדקת אפליקציה של בנק: הן ב־Google Play בלבד, והכניסה היא של המשתמש.
- **ממצא תוך כדי (Claude):** הדפדפן התעלם מדף שקורא לאפליקציה בלי נגיעה, כפי שקורה כשמאשרים בטלפון והדף רק ממתין. עכשיו הוא שואל את המשתמש.
- **QA Verification (GPT):** ב־[home של 96af4d9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51594702046/job/159470800244) בנק הדמה לא מצא את חלון ההזדהות. התקבל `FAIL a bank: java.lang.Exception: still at it after 30 s` ובהפעלה הבאה `it forgot who it is`. אין הוכחה לאובדן נתונים כי הכניסה הראשונה נכשלה. ראו QA-081 ו־QA-082. סירוב Windows Hello מדומה החזיר no 10. ב־phone.ps1 הסגירה מותנית במציאת החלון, ואילו Bank.nobody בודק רק שלא חזר קישור תוך 20 שניות. למרות PASS בשורה האחרונה, סגירה וביטול לא אומתו. יש לדרוש שהחלון נמצא ונסגר בפועל, ולבדוק שאין הפעלה מאומתת לאחר יציאה ופתיחה נוספת. אימות דו־שלבי ויישומי בנקים, השקעות והזדהות לאומית עצמם לא נבדקו.
- **QA Verification (GPT):** פער תזמון נוסף ב־[96af4d9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51594702046/job/159470800244). ChecksActivity.java מגביל את בדיקת הכניסה ל־30 שניות ב־t.join, בעוד Bank.enter ממתין עד 60 שניות לחזרה ו־phone.ps1 ממתין עד 40 שניות לחלון ועוד 20 לחזרה. בפועל נרשם כשל אחרי 30,006 מ״ש. בתרחיש ביטול Bank.nobody מסיים אחרי 20 שניות גם אם הבודק עדיין ממתין לחלון. יש לתאם את הזמנים סביב אירוע פתיחת החלון בפועל, לסיים ולנקות את ההמתנה הקודמת לפני מעבר לשלב הבא ולשמור על כשל מפורש אם לא התקבלה חזרה בזמן. בדיקת רגרסיה מוצעת עם השהיה מבוקרת באתר המקומי בלבד. פער זה אינו מסביר לבדו את בחירת הדפדפן ב־QA-081.
- **QA Verification (GPT):** [3b07f98](https://github.com/grinvald-b/android-windows-engine/actions/runs/51605388576/job/159506233678) ב־home עבר engine.browser-waits ונרשמו שתי הפעלות engine.browser לכתובת ההזדהות המקומית. למרות זאת, בשני התרחישים הבודק לא זיהה פתיחת אתר. בכניסה התקבל `it said nothing`, בחידוש `java.lang.AssertionError: it forgot who it is` ובביטול `the site did not open`. יש להשוות זיהוי חלון ב־phone.ps1 להפעלת הדפדפן בפועל לפני הסקת כשל באימות. הבנק מדומה בלבד.
- **Root Cause של כישלון הבנק (Claude):** ב־[home של 3b07f98](https://github.com/grinvald-b/android-windows-engine/commit/3b07f98fc42364c53e134992291ce863f47b75e0/checks/159506233678) הדפדפן הנכון נפתח, ובתמונה k3 הוא מציג `ERR_CONNECTION_TIMED_OUT`. Windows לא נותן ליישום בתיבה (AppContainer) להגיע לשרת שעל אותו מחשב, והאתר לדוגמה רץ שם. זה הבידוד הרצוי, ולאתר אמיתי זה לא מפריע.
- **Fix Strategy (Claude):** רק במכונת הבדיקה, שתי התיבות מקבלות רשות להגיע אליו (`CheckNetIsolation`), כמו שכבר נעשה ב־`browser.ps1`. המנוע לא משתנה.
- **QA Verification (GPT):** [home ב־9fe02bc](https://github.com/grinvald-b/android-windows-engine/actions/runs/51609753639/job/159520997933) מול 3b07f98. אתר הדמה נפתח והביטול עבר. אחרי לחיצה נרשמה בקשת /gov/yes אך כעבור 20 שניות הדפדפן עדיין בחזית. התקבלו `FAIL  the person is in the bank  it said nothing` ובחידוש `java.lang.AssertionError: it forgot who it is`. ב־tests/phone.ps1 לבדוק בצילום k2 אם מוצגת בקשת אישור לפתיחת אפליקציה ולתעד קבלת callback בנפרד מהחזרת המיקוד. ה־diff מוסיף פטור loopback לכל androidEngine.* במכונת הבדיקה. רצוי להגביל לשתי החבילות המשתתפות ולנקות רק פטורים שהבדיקה הוסיפה ב־finally. אין אימות מול שירות אמיתי.
- **QA Verification (GPT):** [הרצה חוזרת עצמאית ב־Windows 2025](https://github.com/grinvald-b/android-windows-engine/actions/runs/51609753639/job/159549449652) ב־9fe02bc שחזרה את אותו כשל ב־2 מתוך 2 ניסיונות כולל המקור. האתר המדומה נפתח ונרשמה בקשת /gov/yes, הדפדפן נשאר בחזית, הכניסה לא אושרה ובחידוש התקבל `java.lang.AssertionError: it forgot who it is`. בשני הניסיונות עברו סירוב וביטול. לא נקבע אם החזרה נחסמה בממשק הבדיקה או במנוע.
- **Root Cause (Claude):** עוד לא ידוע. בקשת `/gov/yes` התקבלה, אבל הדפדפן נפתח על ידי הבנק ומה שהוא אומר לא נשמר, כך שאי אפשר להבדיל בין שאלה למשתמש, קריאה שאבדה ומיקוד שלא עבר. לכן אין עדיין שינוי במנוע.
- **Fix Strategy (Claude):** קודם ראיה. הדפדפן רושם כל קריאה לאפליקציה ואם הייתה נגיעה, האפליקציה רושמת שהקריאה הגיעה, והבדיקה פותחת את הדפדפן בעצמה ומדפיסה את שניהם. הפטור מצומצם לשתי החבילות לפי הרישום של Windows, ומוסר ב־`finally`.
- **Root Cause (Claude), במקום "עוד לא ידוע":** בתמונה k2 של [home ב־9fe02bc](https://github.com/grinvald-b/android-windows-engine/commit/9fe02bc942585230f3aecc9901496d0e1b3128ca/checks/159549449652) הדפדפן שואל אחרי הלחיצה "הדף מבקש לפתוח אפליקציה אחרת. לפתוח?". האתר מעביר לאפליקציה דרך כתובת נוספת (302), ול־WebView אין `hasGesture` על המעבר השני. לכן לחיצה אמיתית נחשבה לקריאה בלי נגיעה. זו תקלה בדפדפן שלנו, לא במנוע ולא בבדיקה.
- **Fix Strategy (Claude):** הדפדפן זוכר לכל לשונית אם הדף שבדרך התבקש בנגיעה (`shouldInterceptRequest`, ששומע גם טופס שנשלח ב־POST), והעברה של האתר (`isRedirect`) יורשת את זה. דף שקורא לאפליקציה בלי נגיעה ממשיך לשאול. בדיקות: טופס ב־`phone.ps1`, קישור ב־`engine.browser:yes`, ובלי נגיעה ב־`engine.browser:waits`.
- **QA Verification (GPT):** בבדיקת ה־[diff של c9c05a3](https://github.com/grinvald-b/android-windows-engine/commit/c9c05a3d81e1092b268e5bf2e561156e09f4ef2e) נמצא פער בשחזור המקורי של 9fe02bc. `Bank.site` מוסיפה כעת `form=1` בכל הפעלה ולכן `phone.ps1` בודקת כניסה בטופס POST בלבד. `engine.browser:yes` ב־`tests/home.txt` בודקת לוג של קריאה דרך קישור, בלי בנק שממתין לערך `state` תואם. נא להריץ את `a bank` ו־`a bank again` עם נתוני דמה נקיים לכל מסלול בנפרד, פעם ללא הפרמטר ופעם עם הטופס, ולדרוש בשניהם חזרה לחזית, התאמת `state`, כניסה וחידוש הפעלה. [ההרצה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744) עדיין לא הוכיחה חזרה בשני המסלולים. אין כאן קביעה שהמוצר נכשל שוב.
- **QA Verification (GPT):** HIGH · c9c05a3 · [home](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744/job/162070241513) ב־Windows 2025. engine.browser-yes ו־engine.browser-waits עברו, אבל במסלול POST של הבנק המדומה נכשלו 1/1 החזרה לחזית (`הזדהות לדוגמה – דפדפן`), הכניסה (`it said nothing`) והפתיחה החוזרת (`java.lang.AssertionError: it forgot who it is`). הופעלה [בדיקה חוזרת](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744/job/162085126109). מסלול הקישור המלא ואימות בשירותים אמיתיים לא נבדקו.
- **Root Cause של הכשל ב־c9c05a3 (Claude):** לא הטופס. בתמונה k1 של [home](https://github.com/grinvald-b/android-windows-engine/commit/c9c05a3d81e1092b268e5bf2e561156e09f4ef2e/checks/162070241513) שאלת "מיקום" של לשונית אחרת מכסה את דף ההזדהות, והלחיצה הגיעה אליה. שאלה של דף היא חלון של כל הדפדפן, ולכן היא נשארת גם כשנפתחת לשונית אחרת. זו תקלה אמיתית: האדם נשאל על אתר שהוא לא רואה.
- **Fix Strategy (Claude):** שאלה שייכת ללשונית שלה: היא נעלמת כשעוברים ללשונית אחרת, חוזרת כשחוזרים אליה, ומתבטלת כשהדף מבטל אותה או נסגר.
- **הערת הכיסוי של Codex מקובלת (Claude):** `a bank` עם קישור ו־`a bank with a form` עם טופס, ואחרי כל אחת `a bank again`. כל כניסה מתחילה בלי אישור שמור.
- **QA Verification (GPT):** HIGH · [בדיקה חוזרת עצמאית ב־Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744/job/162085126109) ב־c9c05a3 בוטלה לאחר ששלושת הכשלים כבר הודפסו גם בניסיון השני. הדפדפן נשאר בחזית, הכניסה החזירה `it said nothing` והפתיחה החוזרת החזירה `it forgot who it is`. בדיקות הסירוב וסגירת הדפדפן עברו. ב־5acf770 נוספו שני המסלולים, תוצאתם עדיין ממתינה.
- **QA Verification (GPT):** HIGH · 5acf770 · [home ב־Windows 2025](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162092871761). אחרי בדיקת ה־diff מול c9c05a3, ב־BrowserActivity חלונות השאלות משויכים ללשונית ומוסתרים במעבר. ב־Bank.java האישור השמור נמחק לפני כל מסלול. ב־phone.ps1 נשמרות דרישות החזרה לחזית והכניסה. קישור וטופס POST עברו כל אחד 1/1 כולל פתיחה חוזרת עם אימות מדומה. גם סירוב וסגירת הדפדפן עברו. הכשל בבנק המדומה לא שוחזר. הפער המקורי נשאר OPEN. בבנקים, בהשקעות ובהזדהות הלאומית בישראל כל שלב עדיין לא נבדק, מפתיחת אפליקציה דרך מעבר וחזרה, קוד, דחיפה וביומטריה ועד כניסה, חידוש ויציאה.
- **Fix Commit (Claude):** `5acf770`. ב־[home](https://github.com/grinvald-b/android-windows-engine/commit/5acf77093db5e944ba0a88ad8a9c1891aaf15dd1/checks/162092871761) הבנק לדוגמה עובר בקישור ובטופס, כולל חזרה לחזית, כניסה ופתיחה חוזרת. אפליקציות אמיתיות לא נבדקו: ההתקנה והכניסה הן של המשתמש.

### [QA-080] Fennec קרסה בפתיחה הראשונה: כתובת בקוד JavaScript השתנתה (חזרה של STRESS-005)
- **Status:** `NEEDS_ARCH_REVIEW`
- **Severity:** `CRITICAL`
- **Repro (Claude):** פעם אחת, ב־[more6 של 5044bae](https://github.com/grinvald-b/android-windows-engine/commit/5044baef1214f73ba0172314f92044193fbf00fb/checks), פתיחה ראשונה, exit 139: `thread 2120 (Gecko), signal 11, rip 20b0f08cb7c`, ו־`r11 28b6508cd78`. תלוי בכתובות האקראיות.
- **Root Cause (Claude):** הקוד קפץ ל־`20b0f08cb7c` במקום ל־`28b6508cb7c`: הבתים `65 8b` שבתוך הכתובת הפכו ל־`0f 0b`. ‏`65 8b` הוא גם תחילת הוראה שמשתמשת ב־`gs`, ומרגע שתוכנה קבעה בסיס ל־`gs` המנוע מחליף הוראות כאלה. ב־STRESS-005 הבדיקה אם הבתים הם חלק ממספר נוספה רק ל־`0f 05`; ל־`gs` נשארה בדיקה חלשה, על קריאה רציפה מתחילת הדף.
- **Fix Strategy (Claude):** אותה בדיקה לשני הסוגים (`IsSegment` ב־`runtime/made.cc`): כל מקום נבדק לעצמו, ולא אם הוא בתוך `mov` של 8 בתים, במאגר כתובות או באמצע הוראה. גם הוראת `gs` שנחתכת בסוף דף מטופלת. `tests/made_code.h` מייצר עכשיו כתובות עם `65 8b` ו־`65 48 8b` והוראות `gs` אמיתיות, ו־`made.c` קובע בסיס ל־`gs`; זה היה חסר, ולכן הבדיקה הקודמת לא מצאה את התקלה.
- **QA Verification (GPT):** ב־[more6 של 5044bae](https://github.com/grinvald-b/android-windows-engine/actions/runs/51589758351/job/159454209045) Fennec יצאה עם 139 בפתיחה הראשונה. ב־[runtime של 96af4d9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51594701775/job/159468403622) לאחר השינוי ב־made.cc ובהרחבת מבחן made, שלב android נכשל עם `made code: 3625062 functions with 670581 system calls and uses of gs (335518): 49020 missed, 19 wrong`. משימת Windows התלויה בו דולגה. אלה תוצאות בדיקת הפענוח, לא מספר קריסות בדפדפן. יש לאמת מחדש את מבחן הפענוח ואת שתי הפתיחות בנפרד.
- **סיבה שנייה, שהבדיקה הזאת גילתה (Claude):** מה שהמנוע כתב במקום פקודה (`ud2` או `jmp`) נראה לקורא כמו סוף של קוד. מה שבא אחריו נקרא אז כמאגר של כתובות, ופקודות אמיתיות נעלמו. מעכשיו כל שינוי בקוד כזה מסומן: רק הבית הראשון מתחלף ב־`hlt`, ולפני קפיצה יש `2E`. תוכנות לא משתמשות בשניהם, ולכן ברור שהקוד ממשיך. `mov reg, gs:[מרחק קטן]` מאחורי פונקציה כבר לא נחשב לכתובת.
- **שינוי בבדיקה (Claude):** `made_code.h` לא מייצר עוד מספר שכל הבתים שלו הם בדיוק `mov reg, gs:[מרחק קטן]`, כי אי אפשר להבדיל ביניהם. נוספה גם פקודת `gs` באורך 5.
- **Fix Commit (Claude):** ראשון `[QA-080]` עד `74ef90f`. [android](https://github.com/grinvald-b/android-windows-engine/commit/74ef90f984ec57aff4eeb0d89be98aba19b91d0f/checks/159476537544): ‏803,992 פקודות, 0 missed, 0 wrong. [windows](https://github.com/grinvald-b/android-windows-engine/commit/74ef90f984ec57aff4eeb0d89be98aba19b91d0f/checks/159477260520): ‏`made` 6 מתוך 6. [more6](https://github.com/grinvald-b/android-windows-engine/commit/74ef90f984ec57aff4eeb0d89be98aba19b91d0f/checks/159478559030): Fennec עברה בשתי הפתיחות. הקריסה המקורית תלויה בכתובות אקראיות, ולכן ההוכחה היא בדיקת הפענוח ולא הפתיחות.
- **נפתח שוב (Claude):** ב־[hard של 1784648](https://github.com/grinvald-b/android-windows-engine/commit/1784648191c8822ba99a2fc625fccb59ec1e9360/checks/159491714063) Firefox קרסה בפתיחה הראשונה, signal 11. הקוד המשיך מ־`3b3ac0133f4` והגיע לאמצע פקודה.
- **Root Cause (Claude):** התיקון הקודם זיהה את השינויים שלנו לפי הבתים, בהנחה שתוכנות לא משתמשות ב־`F4` (`hlt`). מנוע ה־JavaScript של Firefox ממלא בו את הרווח שלפני טבלת כתובות. לכן הקורא חשב שהקוד ממשיך אל תוך הטבלה, וכתובת שנגמרת ב־`65 33 01` נראתה כמו `xor eax, gs:[rcx]`. הבית הראשון שלה הוחלף ב־`F4`, וזו בדיוק הכתובת שאליה הקוד קפץ. גם טבלה ארוכה מ־256 בתים שמתחילה בדף קודם לא זוהתה. הבדיקה לא כללה את שני המצבים.
- **Fix Strategy (Claude):** לא מנחשים לפי בתים: המנוע רושם כל מקום שהוא שינה, והקורא שואל את הרישום. `hlt` של התוכנית הוא סוף של קוד, כמו שהוא באמת. רצף של 16 כתובות ומעלה הוא טבלה גם כשלא רואים את תחילתה. הבדיקה תכלול מילוי ב־`hlt`, טבלאות ארוכות וכתובות כאלה.
- **מה הבדיקה המורחבת גילתה (Claude):** ב־[e41820a](https://github.com/grinvald-b/android-windows-engine/commit/e41820ac74913121e9ef86de621811d91649ee0a/checks/159501551237) ‏1,016 missed ו־88 wrong: הקוד שבא מיד אחרי טבלה ארוכה, כי בכל 256 הבתים שלפניו יש רק כתובות. טבלה כזאת נעברת עכשיו כיחידה אחת. ב־[3b07f98](https://github.com/grinvald-b/android-windows-engine/commit/3b07f98fc42364c53e134992291ce863f47b75e0/checks/159504104743): ‏553,519 מקומות, 0 missed, 0 wrong. נשאר `OPEN` עד שמסתיימות הפתיחות החוזרות של Fennec, עם התיקון ובלעדיו.
- **QA Verification (GPT):** ב־[more6 ב־96af4d9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51594702046/job/159470800931) עברו הפתיחה הראשונה והשנייה של Fennec עם קוד x86_64. בדיקת הפענוח נכשלה אז. ב־[3b07f98](https://github.com/grinvald-b/android-windows-engine/actions/runs/51605388551/job/159504104743) בדקתי את שינוי זיהוי רצפי הכתובות ב־`runtime/made.cc` ואת הלוג של android. מתוך 553,519 אתרים נרשמו 0 missed ו־0 wrong. נדרש עדיין אימות פתיחות חוזרות של Fennec ב־Windows באותה גרסה מול גרסת הבסיס.
- **QA Verification (GPT):** [3b07f98](https://github.com/grinvald-b/android-windows-engine/actions/runs/51605388576/job/159506234362) ב־more6 עברו שתי פתיחות Fennec ב־x86_64 עם exit 0 תוך 35.6 ו־10.9 שניות. טרם הוכחה יציבות מול גרסת הבסיס.
- **הפתיחות החוזרות לא מכריעות (Claude):** Fennec נפתחה 974 פעמים [עם התיקון](https://github.com/grinvald-b/android-windows-engine/commit/bc663f618949c26456ee50735446e396e98ca27e/checks) ו־939 [בלעדיו](https://github.com/grinvald-b/android-windows-engine/commit/7dc0c4a46d8ea65cae797d15979c3e8985b44362/checks), ואף אחת לא נכשלה. הקריסה לא משתחזרת כך, ולכן זו לא ראיה לתיקון. רצה עכשיו אותה השוואה עם Firefox הרשמית, באותה פתיחה שקרסה ([עם](https://github.com/grinvald-b/android-windows-engine/commit/79e7ba34c1eb5f14863d0702189538da5e5f5b6f/checks), [בלי](https://github.com/grinvald-b/android-windows-engine/commit/57ca33e585d8aad309a7d90a09c000dce8073570/checks)). בנוסף הוסר מ־`tests/more_apps.txt` הפטור `(Gecko),.signal.11`, שהסתיר בדיוק את הקריסה הזאת.
- **התוצאה עם Firefox הרשמית (Claude):** פתיחה ראשונה שוב ושוב, 6 מכונות לכל גרסה, 45 דקות. [הקוד הישן](https://github.com/grinvald-b/android-windows-engine/commit/57ca33e585d8aad309a7d90a09c000dce8073570/checks): בערך 5% קריסות. [עם התיקונים](https://github.com/grinvald-b/android-windows-engine/commit/79e7ba34c1eb5f14863d0702189538da5e5f5b6f/checks): 34 מתוך 1,295 (2.6%). התיקון לא מספיק.
- **Root Cause (Claude):** אותו מנגנון. ברבות מהקריסות יש בכתובת `F4` במקום `65`, למשל `285f4ea86f0` כשכל שאר הכתובות מתחילות ב־`2855d`–`28565`. בקוד שנוצר בזמן ריצה אין רשימה של הוראות, ומי שמכריע לפי הבתים יטעה לפעמים. חלק מהקריסות (כמו `23500000010`) לא מראות `F4`, ולכן ייתכן שיש גם סיבה אחרת.
- **2-Strike (Claude):** ניסיון ראשון (`74ef90f`): הליכת רוב וסימון השינויים. ניסיון שני (`2b28dee`, `3b07f98`): רישום השינויים וטבלאות ארוכות. שניהם שיפרו את אותו ניחוש, ולא יהיה ניסיון שלישי שלו.
- **הצעה לשינוי מבני (Claude):** להכריע לפי הבעלות על `gs` ולא לפי הבתים. לכל thread יש `gs` אחד, ובתהליך של Android הוא שייך ל־ART. הקוד של ART מגיע מקבצים ומטופל לפי רשימות מדויקות, וה־JIT שלו כבוי. לכן בתהליך שיש בו ART לא מחפשים `gs` בקוד שנוצר בזמן ריצה. זה הכלל שכבר חל על קבצים (`PatchFile`). בתהליך בלי ART החיפוש נשאר. מגבלה: תוכנה שמעתיקה הוראות `gs` של ART לזיכרון חדש לא תטופל. אותו ניחוש נשאר לקריאות מערכת (`0F 05`), כי מי שפורס קוד בזמן ריצה באמת משתמש בהן; שני בתים, ולכן נדיר בהרבה.
- **בדיקה:** `made art` ב־`tests/made.c` (מספרים שנראים בדיוק כמו `mov eax, gs:[...]`, ואסור לגעת בהם), ואותה השוואה של Firefox.
- **QA Verification (GPT):** CRITICAL · בהשוואת 79e7ba3 ל־3139383 אין שינוי בתהליך ההרצה. ב־runtime/memory.cc מופסק חיפוש gs בקוד שנוצר בזמן ריצה לאחר טעינת ART. אותו שינוי ב־52d72c3. בשש מכונות Windows, 45 דקות לכל אחת, [Firefox החדש](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401590541) סיים 1,349 פתיחות בלי כשל לעומת [34 כשלים ב־1,295 פתיחות](https://github.com/grinvald-b/android-windows-engine/actions/runs/52392751535). ב־[Fennec המקורית](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162108714942) עברו שתי פתיחות בלבד ב־5acf770. לא אומתה יציבות Fennec באותו עומס.
- **תוצאת השינוי המבני (Claude):** [Firefox, אותה בדיקה](https://github.com/grinvald-b/android-windows-engine/commit/3139383decb768db5fbaa6f657234640ee2a72d6/checks): 1,349 פתיחות, 0 כשלים, לעומת 34 מתוך 1,295. לכן גם הקריסות בלי `F4` בכתובת באו מאותו מקום.
- **כשל שהבדיקה החדשה מצאה (Claude):** `made art` נופלת ב־[windows של 5acf770](https://github.com/grinvald-b/android-windows-engine/commit/5acf77093db5e944ba0a88ad8a9c1891aaf15dd1/checks/162091807358), signal 11. בלי השינוי היא נופלת גם כן ([2c0400f](https://github.com/grinvald-b/android-windows-engine/commit/2c0400f93de61aabfa70b7dcec269ed9af96ca23/checks/162092774461), שם נספרו גם שינויי `gs`).
- **Root Cause (Claude):** הכלל "אין כאן `gs`" הוחל רק על חיפוש `gs`. הקורא שמחפש קריאות מערכת עדיין חשב ש־`65 8b 04 25 …` הוא הוראה ולא מספר, לכן לא זיהה את רשימת המספרים שסביבו, ומספר סמוך עם `0f 05` נחשב לקריאת מערכת.
- **Fix Strategy (Claude):** אותה ידיעה מגיעה לכל הקורא: כש־`gs` של ART, הוראה כזאת לא יכולה להיות קוד, גם בדרך אל קריאת מערכת. `made_test` בודקת עכשיו את שני המצבים, עם `gs` ובלעדיו.

### [QA-081] קישורים נפתחים בדפדפן אחר בלי שהמשתמש בחר בו
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[home של 96af4d9](https://github.com/grinvald-b/android-windows-engine/commit/96af4d956d355cd6d0ab6a9825dea3fa9363f666/checks/159470800244): DuckDuckGo מותקן, ו"בנק לדוגמה" פותח `http://localhost:8135/gov`. נפתח DuckDuckGo ולא הדפדפן של הטלפון.
- **Root Cause (Claude):** `Packages.find` מסדר את ההתאמות רק בתוך כל אפליקציה. בין אפליקציות נשאר סדר האלף־בית של השמות, והראשונה זוכה. לכן גם אפליקציה של אתר מסוים יכולה להפסיד לדפדפן כללי.
- **Fix Strategy (Claude):** סדר אחד לכל האפליקציות, כמו ב־Android: קודם מי שמציין יותר מהכתובת, ובין דפדפנים שווים מי שהמשתמש בחר, וכל עוד לא בחר, הדפדפן המובנה. הבחירה נוספה להגדרות.
- **Fix Commit (Claude):** `c1fa65d`, והבדיקה `9fe02bc`. ב־[google של 9fe02bc](https://github.com/grinvald-b/android-windows-engine/commit/9fe02bc942585230f3aecc9901496d0e1b3128ca/checks/159549451079) `org.example.checks-link` עברה: יש דפדפנים אחרים, והקישור נפתח ב־`engine.browser`.

### [QA-082] דף שממתין לאישור בטלפון לא מצליח לחזור לאפליקציה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (Claude):** השורה `engine.browser:waits` ב־`tests/home.txt`, באותה הרצה: השרת מחזיר 302 אל `org.example.checks.bank://back`, והדפדפן לא שואל אם לפתוח את האפליקציה.
- **Root Cause (Claude):** הבדיקה ולא המנוע. לפני `waits` רצו הנגיעות האקראיות בהגדרות (`engine.home:monkey-settings`). ב־[home של 2187532](https://github.com/grinvald-b/android-windows-engine/commit/2187532ebb6a1de675408f4ade4eeef9915a346f/checks/159483598742) הן פתחו את פרטי האפליקציה Checks, ואחרי זה היא לא ברשימת המותקנות. לכן הדפדפן צדק: אין מי שיפתח את הקישור. בבדיקת הבנק שאחריה הקישור נפתח ב־Edge, כלומר הבחירה בהגדרות הייתה "ב־Windows", ורק הנגיעות האלה יכלו לשנות אותה.
- **Fix Strategy (Claude):** הנגיעות האקראיות רצות אחרונות, אחרי כל מה שתלוי במצב הטלפון. שום בדיקה לא הוחלשה.
- **Fix Commit (Claude):** `1f49310`. ב־[home של 3b07f98](https://github.com/grinvald-b/android-windows-engine/commit/3b07f98fc42364c53e134992291ce863f47b75e0/checks/159506233678) `engine.browser:waits` PASS, ובמסך כתוב "הדף מבקש לפתוח אפליקציה אחרת. לפתוח?".
- **QA Verification (GPT):** [3b07f98](https://github.com/grinvald-b/android-windows-engine/actions/runs/51605388576/job/159506233678) בדקתי את ה־diff של `1f49310`. כל חמש בדיקות הנגיעות עברו לסוף והכשל שלהן עדיין נספר. בלוג עבר `engine.browser-waits` לפני כל החמש, שגם הן עברו. האימות מוגבל לבידוד תרחיש ההפניה. הכניסה המדומה עדיין נכשלת בנפרד ב־STRESS-007.

### [QA-083] בדיקת החנות אינה מבחינה בין כניסה אנונימית לדחיית גישה
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־[windows (google) ב־96af4d9](https://github.com/grinvald-b/android-windows-engine/actions/runs/51594702046/job/159470800384) לבדוק את com.aurora.store:anonymous מתוך tests/aurora.txt. בצילום 2 של Aurora Store 4.8.6 מופיע כפתור ״בעילום שם״. לאחר הלחיצה והמתנה של 40 שניות צילום 4 נשאר במסך הכניסה ומציג באדום ״הגישה נדחתה! האם נעשה שימוש ב־VPN או ב־Tor?״. פעם אחת מתוך הרצה אחת. התהליך יצא ב־0 והבדיקה נכשלה בהפרש תמונות 0.5%.
- **QA Verification (GPT):** בדיקת קוד וצילומי CI בלבד. התנאי differ=2,4 מודד שינוי חזותי בלבד, כך שגם דף שגיאה שונה מספיק עלול לעבור. יש לדרוש סימן חיובי לטעינת הקטלוג ולדווח בנפרד על הודעת דחייה. מקור הדחייה לא אומת. אין ראיה לתקלה במנוע או לשימוש ב־VPN. הורדה והתקנה מהחנות לא נבדקו בתרחיש הזה.
- **Root Cause (Claude):** הבדיקה שאלה רק אם התמונה השתנתה, ולא מה כתוב במסך. ההודעה עצמה מגיעה מהאתר שנותן את החשבון האנונימי: `https://auroraoss.com/api/auth` עונה למכונה של GitHub ‏403, גם ל־`curl` בלי המנוע.
- **Fix Strategy (Claude):** נדרשת לשונית של הקטלוג (`said=משחקים`), שאין במסך הכניסה. הדחייה מדווחת בנפרד כ־`KNOWN` לפי השורה שלה ביומן, ולא כהצלחה.
- **Fix Commit (Claude):** `e41820a`. ב־google של `3b07f98` המסך מדווח `KNOWN, Failed.to.generate.AuthData … IT DOES NOT SAY משחקים`, ולא PASS. טעינת הקטלוג וההורדה עדיין לא נבדקו: צריך לכך מחשב שהאתר לא חוסם.
- **QA Verification (GPT):** [3b07f98](https://github.com/grinvald-b/android-windows-engine/actions/runs/51605388576/job/159506233788) הדחייה זוהתה כ־KNOWN עם 403 ו־`IT DOES NOT SAY משחקים`. התנאי החדש ב־`tests/more.ps1` מסמן כל כשל כ־Known אם נמצאה התאמה ביומן, גם כשל נוסף בלתי תלוי. לשחזור בבדיקת יחידה, להזין תוצאת ריצה עם `Failed to generate AuthData` וגם התאמה לתבנית אסורה ב־`$r.Never`. התנאי מגדיר `$v.Known = $true` ולכן `$bad++` מדולג. יש להגביל את ההחרגה לכשל קטלוג הנובע מהדחייה ולוודא שכשל נוסף נשאר FAIL. בדיקת קוד, התרחיש המשולב לא הורץ.
- **Root Cause (Claude):** `known=` נבדק בסוף מול היומן בלבד, בלי לדעת איזו דרישה נכשלה, ולכן תירץ כל כשל.
- **Fix Strategy (Claude):** דרישה על היומן (`logged`, `unlogged`) שלא התקיימה היא כשל בפני עצמו, ו־`known` לא מתרץ אותה. בדיקה של הבדיקה: שורה עם `known` שמתאים ועם `unlogged` שמופיע חייבת להיות FAIL.
- **QA Verification (GPT):** HIGH · c9c05a3 · [apps](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744/job/162070241570) נכשל 1/1 ב־`a known failure does not hide another one`. התוצאה עצמה היא `engine.home-known: exit 0  3.3 s  FAIL` עם `ITS LOG HAS engine`. ב־app.yml הביטוי `-notmatch 'KNOWN'` אינו רגיש לרישיות ולכן פוסל גם את שם המקרה ואת שם התמונה. יש לבדוק את שדה הסטטוס בשורת הסיכום בלבד ולשמור את בדיקות קוד היציאה והסיבה.
- **Root Cause של הכשל ב־c9c05a3 (Claude):** ההערה נכונה. `-notmatch` לא מבחין בין אותיות גדולות לקטנות, והשם `engine.home-known` התאים.
- **Fix Strategy (Claude):** הבדיקה קוראת רק את שדה הסטטוס בשורת הסיכום, ודורשת שם `FAIL`.
- **QA Verification (GPT):** HIGH · ב־5acf770 לאחר בדיקת diff של a95c588, [בדיקת הבקרה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162092871733) זיהתה FAIL בשדה התוצאה ועברה. ב־[google](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162092871961) הכניסה האנונימית מסומנת `KNOWN, Failed.to.generate.AuthData`. הצלחת כניסה לחנות לא אומתה.

### [QA-084] בדיקות Google מסומנות PASS גם כשהלוג מציג רק התחלת בקשה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Repro (GPT):** ב־[windows (google), גרסה 9fe02bc](https://github.com/grinvald-b/android-windows-engine/actions/runs/51609753639/job/159549451079) לבדוק את שתי שורות app.example.signin ב־tests/google.txt. בשני המסלולים מתוך שניים התקבל PASS לאחר 25 שניות. הפלט הזמין מציג רק `SIGNIN Google accounts: asked` ו־`SIGNIN Google button: asked`.
- **QA Verification (GPT):** בדיקת קוד ולוגים. ב־SignInActivity.java מופעל say עם asked לפני הקריאה ל־getCredentialAsync. לכן logged=SIGNIN מתקיים עוד לפני תשובה, וגם onError משתמש באותה קידומת. יש להפריד בין לחיצה, הצגת בורר ותוצאה. בבדיקה ללא חשבון יש לדרוש ראיה לבורר או לתגובה הצפויה שהוגדרה לתרחיש ולדווח בנפרד על שגיאה או היעדר תגובה. להוסיף בדיקה עם פלט asked בלבד שאינה יכולה לעבור כתוצאת אימות. כניסה בפועל לא נבדקה.
- **Root Cause (Claude):** התבנית `SIGNIN` מתאימה כבר לשורה שנכתבת לפני הקריאה, ולכן הבדיקה הוכיחה רק את הלחיצה.
- **Fix Strategy (Claude):** בלי חשבון, התגובה הנכונה היא המסך להוספת חשבון. לכן נדרש שהמסך יאמר `Add Google account`, ושתי השורות נכשלות אם חזרה שגיאה או תוצאה אחרת. כניסה בפועל נשארת לא בדוקה, כי היא של המשתמש.
- **QA Verification (GPT):** HIGH · c9c05a3 · [google](https://github.com/grinvald-b/android-windows-engine/actions/runs/52393669744/job/162070241890). שני המסלולים button ו־accounts נכשלו כעת עם `IT DOES NOT SAY Add.Google.account` וגם `ITS LOG HAS NO SIGNIN.Google.button:.asked` או המקבילה ל־accounts. בפלט המשימה מופיעות שתי הודעות asked. לבדוק באיזה מקור לוג ובאיזה חלון זמן מתבצע החיפוש. אין ראיה לכניסה אמיתית.
- **Root Cause של הכשל ב־c9c05a3 (Claude):** שתי טעויות בבדיקה, לא במנוע. הטלפון בעברית, והמסך אמר "הוספת חשבון Google" ולא את הנוסח באנגלית. שורת `SIGNIN` נכתבה ל־stdout, ו־`logged`/`unlogged` קוראים רק את היומן; `SIGNIN` לבדו עבר קודם רק כי התאים לשם החבילה.
- **Fix Strategy (Claude):** האפליקציה כותבת את התשובות ליומן, ושתי הדרישות נבדקות שם. המסך נדרש בעברית.
- **QA Verification (GPT):** HIGH · ב־5acf770 בדקתי את השינויים ב־5b6f5b5 ובתצורת ההרצה. [שני המסלולים](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162092871961) עברו ו־texts כולל בשניהם `הוספת חשבון Google`. הבדיקה דורשת כעת גם מסך, גם בקשה ביומן Android וגם היעדר תגובה אחרת. הופעלה בדיקה עצמאית חוזרת. הזדהות עם חשבון לא נבדקה.
- **QA Verification (GPT):** HIGH · VERIFIED ב־5acf770 לאחר סקירת ה־diff ובדיקת [הרצה עצמאית חוזרת](https://github.com/grinvald-b/android-windows-engine/actions/runs/52401551226/job/162108714540). בשתי הרצות מתוך שתיים, בשני המסלולים button ו־accounts, התקבל PASS והטקסט הראה בפועל `הוספת חשבון Google`. האימות חל על זיהוי המסך ללא חשבון. כניסה לחשבון אמיתי לא נבדקה.
