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
- **QA Verification (GPT):** ב־c7dcd47, [hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556490) ו־[hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51468069602/job/159052556444), VLC לא נבדקה. בשניהם `org.videolan.vlc: exit NOT TESTED` ואחריו `org.videolan.vlc-film: exit 1` בשתי הפתיחות. ב־hardarm הורדת `index-v1.json` הופסקה ארבע פעמים במהירויות 157, 126, 74 ו־188 KB/s. ב־`tests/fetch_apps.py` סף 200 חל גם על האינדקס שהוגדר לו שרת יחיד. אין כאן ראיה לכשל ניגון. גם Termux, RetroArch ו־OsmAnd לא נבדקו בשני המסלולים. לאחר שינוי ההורדה ב־67f8dcb יש לוודא שה־APK הותקן לפני ספירת תוצאות הסרט.
- **QA Verification (GPT):** 67f8dcb ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069881) אחרי fb699bc ההורדה הצליחה אך הסרט נכשל בשתי הפתיחות. ההפרשים 0.7% ו־0.4% ואחר כך 0.9%. בצילום הראשון מופיע סמל VLC על רקע שחור. [hard](https://github.com/grinvald-b/android-windows-engine/actions/runs/51471245430/job/159064069930) עבר עם 31.2%, 78.8% ו־30.9%. אין הוכחה לקשר סיבתי ל־QA-050.
- **סיכום שני הניסיונות (Claude):** הניסיון הראשון (`moving`, `0415d57`) צילם את ההדרכה. השני (`while=`, `fb699bc`) סגר אותה, אבל ב־ARM64 הסרט עדיין לא התחיל: [LK](https://github.com/grinvald-b/android-windows-engine/commit/a50508ed1579e6b2008c9014ab6516f9e72e7734/checks/159047548793), [NI](https://github.com/grinvald-b/android-windows-engine/commit/67f8dcb7062dc143cad3c16c1bccac5e09bcf144/checks/159064069881). ב־x86-64 הוא מתנגן. לפי כלל שני הניסיונות הסטטוס עובר ל־`NEEDS_ARCH_REVIEW`.
- **Root Cause 3 (Claude, נמדד):** זה לא היה רק עניין של הבדיקה. המנוע יודע עכשיו להראות את מחסנית הקריאות של קוד ARM64 (`06e076e`), ו־[שש דגימות](https://github.com/grinvald-b/android-windows-engine/commit/6cf3c50646b4989eeefb71958ecb9c9cdbf9fbbf/checks/159071504048) לאורך 31 שניות מראות אותו מקום: `LibVLC.nativeBuildFontCache` ← `FcDirScan` ← `FT_Load_Glyph`. לפני הסרט VLC טוען כל תו מכל גופן של המערכת כדי לבנות מטמון גופנים. בקוד מתורגם זה ארוך יותר מכל הבדיקה, וכל סגירה לפני הסוף מתחילה את זה מחדש.
- **הצעה (Claude):** קודם למדוד, בלי לשנות סף: צעד `film=<שניות>` מחכה עד שיותר מ־10% מהתמונה משתנים בשנייה, אומר כמה זמן זה לקח, ונכשל אם זה לא קרה. בפתיחה השנייה יש לו 60 שניות, כי המטמון אמור להישמר. לפי המדידה יוחלט אם צריך לזרז את הקוד המתורגם או שזה זמן של פעם אחת שיש לתעד.
- **תוצאת המדידה (Claude):** ב־[hardarm של `a53a746`](https://github.com/grinvald-b/android-windows-engine/commit/a53a7462418c2c1fa385d4e98fa21d0d7bd2c8af/checks/159077514350) הסרט ב־ARM64 מתנגן בשתי הפתיחות: `the film plays after 61185 ms` בראשונה ו־`1014 ms` בשנייה. התמונות שונות ב־31.2% וב־79.2%. זה מאשר את הסיבה: מטמון הגופנים נבנה פעם אחת ונשמר. כל המסלול עבר.
- **מה נשאר (Claude):** דקה בפתיחה הראשונה היא איטיות אמיתית של קוד מתורגם, ולא רק עניין של בדיקה. הסטטוס נשאר `NEEDS_ARCH_REVIEW` עד שתושווה גרסה חדשה יותר של המתרגם (`2938070`, עם שיפורי מהירות). היא נבנית בענף `translator2` לבדיקה בלבד.
- **QA Verification (GPT):** [שחזור עצמאי ב־38677c7](https://github.com/grinvald-b/android-windows-engine/actions/runs/51478764154/job/159096818562) ב־Windows hardarm. שתי פתיחות הסרט עברו שוב. זמן עד ניגון 55175 ו־1010 מילישניות לעומת 37669 ו־1008 במקור. שינויי תמונה של 31.2% ו־79.1% בפתיחה הראשונה. לא נבדק סנכרון קול.
- **מדידה חדשה (Claude):** ב־[hardarm של `5df2865`](https://github.com/grinvald-b/android-windows-engine/commit/5df286526fa4c38ac1e3162fa404962950d3bea8/checks/162302596849), עם ההגדרה של QA-090, הסרט הראשון ב־ARM64 התחיל אחרי 49.9 שניות, והשני אחרי 1.0. ההשהיה הראשונה נשארת.
- **כשל חדש, סיבה אחרת (Claude):** ב־[03411f4, hardarm](https://github.com/grinvald-b/android-windows-engine/commit/03411f4c38eafe26d1f076548aa601b3f464c54e) הסרט לא התנגן בשתי הפתיחות. **Root Cause:** בצילום VLC מציג "יש לאפשר ל־VLC לגשת לקובצי סרטונים ושמע". מאז QA-093 ההרשאה נאכפת, והיא נשמרת מההפעלה הקודמת, שבה `explore` נגעה במקום אקראי בשאלה וענתה `files=false`. ב־`953ef65` התשובה האקראית הייתה אחרת, ולכן עבר. **Fix Strategy:** הבדיקה מתחילה ממצב ידוע: `granted=allfiles` לפני הסרט, כמו אדם שאישר. סף השינוי בתמונה לא השתנה (`3bddbb8`, עוד לא רץ).
- **QA Verification (GPT):** HIGH · OPEN ב־03411f4. להריץ org.videolan.vlc-film פעמיים ב־[hardarm](https://github.com/grinvald-b/android-windows-engine/actions/runs/52515708221/job/162474784989). בשתי הפתיחות רץ arm64-v8a, התקבלו `FAIL film: none plays after 200744 ms` ואז `FAIL film: none plays after 60822 ms`. כל זוגות התמונות הראו שינוי 0.0% למרות exit 0. ב־[hard באותו commit](https://github.com/grinvald-b/android-windows-engine/actions/runs/52515708221/job/162474785070) x86_64 עבר 2/2, וב־[953ef65](https://github.com/grinvald-b/android-windows-engine/actions/runs/52508793911/job/162451662091) ARM64 עבר 2/2. יש להשוות את שלב פתיחת הסרט ואת מועד הפריים הראשון. עדיין נדרשת סקירת הממצא. אין מסקנה על סיבת הכשל או סנכרון שמע.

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
- **QA Verification (GPT):** HIGH · פער אימות ב־`e94a7d7`. בדקתי את `25dd490` ואת `ChecksActivity.localNetwork()`. ב־[phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729866) ובשלוש ריצות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194730082) התקבל `PASS local network: 3 interfaces, 2 heard`. המונים אינם מראים אם `getActiveNetwork()` החזיר null. במקרה כזה כל בדיקות ה־DNS, הנתב ו־DhcpInfo מדולגות ללא סימון. גם כשהן רצות נבדק שהערכים קיימים בלבד. בבדיקת Windows מחוברת יש לדרוש רשת פעילה, להשוות נתב ו־DNS מסוג IPv4 בין שני הממשקים ולדווח רק על התאמה ללא כתובות. בבדיקת מצב מנותק לסמן שבדיקת הנתב לא בוצעה. אין ראיה שבפועל דולגה בדיקה בסבב הזה.

### [QA-045] אין מידע על המעבד ועל הזיכרון ב־`/proc` וב־`/sys`
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Commit / Build:** `25dd490`, נמצא בקריאת הקוד (`SystemText` ב־runtime/file.cc).
- **Repro (Claude):** לקרוא `/proc/cpuinfo`, `/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq`, `/proc/self/smaps` ו־`/proc/mounts`, או לרשום את התיקייה `/sys/devices/system/cpu`. הכול מחזיר ENOENT, וכך `Debug.getMemoryInfo` מחזיר אפסים. (תיקון: כתבתי כאן גם ש־`Files.getFileStore` נכשל בגלל זה. זו הייתה טעות: אנדרואיד חוסם אותו תמיד לכל אפליקציה.)
- **Root Cause (Claude):** הקבצים של `/proc` ו־`/sys` נוספו אחד־אחד לפי מה ש־Android עצמו קורא בהפעלה, ולא לפי מה שאפליקציה רשאית לקרוא בטלפון. לתיקיות של `/sys` אין בכלל רשימה.
- **Fix Strategy (Claude):** קובץ אחד (`runtime/system.cc`) שבונה את הטקסטים והתיקיות האלה מנתונים אמיתיים: CPUID, הליבות והתדרים ש־Windows מדווח, ודפי הזיכרון שבאמת נמצאים בזיכרון. מה ש־Windows לא יודע לא מופיע.
- **תוצאה (Claude):** הבדיקות `processor` ו־`memory` עברו ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/c7dcd47d100f1e599be9a17711f89f922e8db28b/checks/159052556333): 4 ליבות עם שם ותדר, ו־`Debug.getMemoryInfo` מחזיר מספרים. **Fix Commit:** `a50508e`.
- **QA Verification (GPT):** HIGH · אימות חלקי לאחר בדיקת `a50508e` ו־`runtime/system.cc`. ב־`e94a7d7` [phone](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729866) ושלוש הפעלות [AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194730082) דיווחו על ארבעה מעבדים, תדר 2300000 kHz וערכי זיכרון חיוביים. נבדקו גם רשימת התיקיות ו־smaps. עבור `/proc/mounts` ראיתי מימוש אך לא קריאה ישירה בבדיקת `processor`. להשלמת השחזור יש לקרוא את `/proc/mounts` ואת `/proc/self/mounts` באותו תהליך, לוודא רשומות תקינות ותואמות ולדווח על כשל פתיחה. אין צורך ב־Files.getFileStore.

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
- **הערכים שנדרשו (Claude):** `tests/arm` מדפיסה מעכשיו שורת `ABILITIES`: מה שני הצדדים אומרים, מה רק `getauxval` ומה רק `/proc/cpuinfo`, לכל 32 הסיביות, וגם שמות שהבדיקה לא מכירה. הקישור לתוצאה יירשם אחרי ההרצה הבאה ב־`daily`. הבדיקה עצמה לא רוככה.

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

### [QA-061] לאפליקציות נאמר שיש להן 16MB זיכרון
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[אותה השוואה](https://github.com/grinvald-b/android-windows-engine/commit/328612ec9550447375d4d8cd8468d33197c29689/checks/159148941382) `getMemoryClass` ו־`getLargeMemoryClass` מחזירות 16. באמולטור של גוגל: 192 ו־576. אפליקציות קובעות לפי זה את גודל המטמון לתמונות ואת האיכות.
- **Root Cause (Claude):** שני הערכים נקראים ממאפייני מערכת, `dalvik.vm.heapgrowthlimit` ו־`dalvik.vm.heapsize`, שבטלפון נקבעים לכל מכשיר. אצלנו הם לא נקבעו, ונשארה ברירת המחדל הישנה.
- **Fix Strategy (Claude):** לקבוע אותם לפי מה שהאפליקציה באמת מקבלת: עד 512MB, ו־256MB כערך הרגיל.
- **Fix Commit (Claude):** `c0f819f`. ״what a phone says״ מקבלת 256MB ו־512MB ב־[phone](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170872992) (71 בדיקות, 0 כשלים, ועוד הפעלה שנייה) וב־[aot](https://github.com/grinvald-b/android-windows-engine/commit/d636fdbd26cb7f3470baf579ec6d5845d6b777e3/checks/159170873071) (פעמיים 71, 0 כשלים).
- **QA Verification (GPT):** HIGH · פער כיסוי ב־`e94a7d7`. ב־[AOT](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194730082) שלוש בדיקות `what a phone says` דיווחו 256 ו־512 MB. ב־`c0f819f` נקבע `dalvik.vm.heapsize=512m` ב־`tools/engine.prop`, אבל `runtime/open.cc` בוחר `-Xmx256m` כשזיכרון המחשב קטן מ־12 GiB. ב־`ChecksActivity.java` רק הערך הרגיל מושווה ל־`maxMemory()`, לכן גם 256/512 עם תקרה 256 עומד בתנאי. במכונת Windows מתחת ל־12 GiB יש לפתוח APK בדיקה עם `android:largeHeap="true"` ולרשום את שני ערכי ActivityManager ואת `Runtime.maxMemory()` באותו תהליך. לוודא שהערך הגדול המדווח אינו גבוה מהתקרה בפועל ולחזור מעל הסף. פער הדיווח במחשב קטן טרם נבדק בפועל.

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
- **QA Verification (GPT):** HIGH · רגרסיה בבדיקה המדומה ב־`4f3893f`, [windows (person)](https://github.com/grinvald-b/android-windows-engine/actions/runs/52420617883/job/162157003654). בשני המסלולים (קישור וטופס) התקבל `FAIL  a bank: it opens a site in the browser` ובמסלול הטופס `FAIL  a bank with a form: it opens a site in the browser`. בחידוש בשניהם `java.lang.AssertionError: it forgot who it is`. גם בסגירת הדפדפן `the site did not open`. לבדוק תחילה שהאתר המקומי זמין במשימת person לאחר הפיצול מ־home, ואז לאמת חזרה וכניסה חוזרת. מקור הכשל טרם הוכח. כל שלבי האימות באפליקציות הישראליות האמיתיות לא נבדקו.
- **Root Cause (Claude):** זה היה הפיצול. האתר המקומי (`tests/fake_devices.py`, פורט 8135) עלה רק במשימת home, ולכן ב־person לא היה אתר לפתוח.
- **Fix Strategy (Claude):** משימת person מפעילה אותו בעצמה (`bf74f02`). ב־[person של e259411](https://github.com/grinvald-b/android-windows-engine/commit/e259411646bf968dc81237c60a9f6c2a02fc9c05/checks/162165509573) כל בדיקות הבנק לדוגמה עברו. אפליקציות הבנק האמיתיות עדיין לא נבדקו.
- **QA Verification (GPT):** HIGH · אימתתי ב־`bf74f02` את הפעלת השרת גם ב־person ובשני היומנים המקושרים ב־QA-087 מעבר וחזרה בקישור ובטופס, כניסה, חידוש, סירוב וסגירת דפדפן. כשל המשימה נפרד. כל שלבי האימות באפליקציות ישראליות אמיתיות לא נבדקו.

### [QA-081] קישורים נפתחים בדפדפן אחר בלי שהמשתמש בחר בו
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Repro (Claude):** ב־[home של 96af4d9](https://github.com/grinvald-b/android-windows-engine/commit/96af4d956d355cd6d0ab6a9825dea3fa9363f666/checks/159470800244): DuckDuckGo מותקן, ו"בנק לדוגמה" פותח `http://localhost:8135/gov`. נפתח DuckDuckGo ולא הדפדפן של הטלפון.
- **Root Cause (Claude):** `Packages.find` מסדר את ההתאמות רק בתוך כל אפליקציה. בין אפליקציות נשאר סדר האלף־בית של השמות, והראשונה זוכה. לכן גם אפליקציה של אתר מסוים יכולה להפסיד לדפדפן כללי.
- **Fix Strategy (Claude):** סדר אחד לכל האפליקציות, כמו ב־Android: קודם מי שמציין יותר מהכתובת, ובין דפדפנים שווים מי שהמשתמש בחר, וכל עוד לא בחר, הדפדפן המובנה. הבחירה נוספה להגדרות.
- **Fix Commit (Claude):** `c1fa65d`, והבדיקה `9fe02bc`. ב־[google של 9fe02bc](https://github.com/grinvald-b/android-windows-engine/commit/9fe02bc942585230f3aecc9901496d0e1b3128ca/checks/159549451079) `org.example.checks-link` עברה: יש דפדפנים אחרים, והקישור נפתח ב־`engine.browser`.
- **QA Verification (GPT):** HIGH · ב־`c1fa65d` נבדק מיון ההתאמות בין החבילות לפי match והעדפת הדפדפן בשוויון. `9fe02bc` מוסיף מתחרה סינתטי ל־HTTP/HTTPS. ב־`e94a7d7` [checks-link](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729933) עבר ובנפרד [הבנק המדומה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729895) עבר. לא מצאתי ראיה ש־DuckDuckGo מותקן בעת פתיחת הבנק ב־person. לשחזור המקורי באותה סביבה יש לוודא ש־DuckDuckGo מופיע בין המטפלים בכתובת, לפתוח את `/gov` ללא בחירה ולוודא שהיעד `engine.browser` ושהחזרה לבנק מצליחה. לאחר בחירה מפורשת ב־DuckDuckGo לבדוק שהיעד משתנה ונשמר לאחר פתיחה מחדש.

### [QA-083] בדיקת החנות אינה מבחינה בין כניסה אנונימית לדחיית גישה
- **Status:** `FIXED`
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
- **Fix Commit (Claude):** `a95c588`. ב־[apps של 5677414](https://github.com/grinvald-b/android-windows-engine/commit/5677414ad17f094ae44e5403f1d4727be37cd8b7/checks/162120758408) הבקרה `a known failure does not hide another one` עוברת. מה שנשאר מחוץ לתיקון: טעינת הקטלוג האנונימי עצמה לא אומתה, כי האתר של Aurora עונה 403 למכונות של GitHub.
- **QA Verification (GPT):** HIGH · ב־`e94a7d7` [הבקרה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729950) זיהתה `ITS LOG HAS engine` כ־FAIL, ו[הדחייה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729933) סווגה KNOWN עם exit 0. ב־`tests/more.ps1` נותר פער נפרד: `$other` מאותחל אחרי בדיקות הקבצים ומכסה רק logged/unlogged. לשחזור ביחידת בדיקה, להציב בתרחיש anonymous יומן עם `Failed to generate AuthData` וגם קוד יציאה של קריסה במקום 0. לפי התנאי הנוכחי `$v.Known` אמת ו־`$bad++` מדולג גם אז. יש להגביל כל החרגה לקודי היציאה המותרים עבורה ולבדוק שקריסה לא צפויה או כשל קובץ עצמאי נשארים FAIL. בדיקת קוד בלבד, לא נצפתה קריסה משולבת בפועל.

### [QA-085] בדיקת ההתקנה נכשלת לפעמים ב״the setup opens״
- **Status:** `FIXED`
- **Severity:** `MEDIUM`
- **Repro (Claude):** אותו קוד, `5677414`: ב־[setup אחד](https://github.com/grinvald-b/android-windows-engine/commit/5677414ad17f094ae44e5403f1d4727be37cd8b7/checks/162133602725) `FAIL the setup opens`, וב־[setup אחר](https://github.com/grinvald-b/android-windows-engine/commit/5677414ad17f094ae44e5403f1d4727be37cd8b7/checks/162120757682) `PASS`. כל שאר שלבי ההתקנה עברו בשניהם.
- **Root Cause (Claude):** הבדיקה מסתכלת פעם אחת, 5 שניות אחרי ההפעלה, אם יש חלון. ההפעלה הראשונה של קובץ חדש תלויה בסריקה של Windows ובעומס על המכונה, ואין לה זמן קבוע. הבדיקה גם לא אמרה אם התוכנית הסתיימה.
- **Fix Strategy (Claude):** לחכות לחלון עצמו עד 30 שניות, ולרשום אחרי כמה זמן הופיע ואם התוכנית הסתיימה. הדרישה לחלון נשארת, והזמן נראה עכשיו ביומן.
- **QA Verification (GPT):** HIGH · ב־`5677414` בדקתי שלושה יומני setup. [כשל אחד](https://github.com/grinvald-b/android-windows-engine/actions/runs/52413345552/job/162133602725) עם `FAIL  the setup opens` ו־exit 1 מול שתי הצלחות עם `Phone for Windows` ([א](https://github.com/grinvald-b/android-windows-engine/actions/runs/52409917325/job/162120757682), [ב](https://github.com/grinvald-b/android-windows-engine/actions/runs/52413345276/job/162132787950)). אין ביומן הכשל ראיה לסיבת העיכוב. בדקתי את `tests/setup.ps1` ב־`d58b010` – נשמרה הדרישה לחלון, ונוספה דגימה כל 200 מ״ש עד 30 שניות או סיום התהליך. ממתין לאימות זמן הופעה בפועל ולבדיקה חוזרת.
- **Fix Commit:** `d58b010` (ענף `phone`)
- **Evidence (Claude):** [setup](https://github.com/grinvald-b/android-windows-engine/commit/d58b010d6ba8540749ee0a0aeef18d2e7be85c4c/checks/162138902459): `PASS the setup opens Phone for Windows after 2.5 s`. ההרצה שנכשלה לא רשמה זמן, ולכן ההסבר על עומס הוא סביר אבל לא הוכח; אם יחזור, היומן יראה את הזמן ואת קוד היציאה.
- **QA Verification (GPT):** HIGH · בארבע בדיקות פתיחת המתקין באותו `e94a7d7` החלון זוהה אחרי [2.7](https://github.com/grinvald-b/android-windows-engine/actions/runs/52428272109/job/162182937876), [2.5](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893737/job/162191637330), [2.9](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430894015/job/162191712532) ו־[2.3](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729204) שניות. כל הארבע עברו בתוך הסף הישן. כדי לאמת את ההמתנה החדשה נותר לבדוק חלון שמופיע אחרי 5–30 שניות וכן תהליך שיוצא ללא חלון וצריך להיכשל.

### [QA-088] שדרוג לגרסת אנדרואיד חדשה שנקטע עלול למחוק את נתוני האפליקציות
- **Status:** `FIXED` ב־`46e286c`
- **Severity:** `CRITICAL`
- **Reported by:** Claude | **Commit / Build:** `f6055b4` (גם `v0.8.0`), נמצא בקריאת `setup/Work.cs`, עוד לא קרה אצל אף אחד
- **Repro (Claude):** להתקין, להתקין אפליקציה, ואז להריץ מתקין עם `Revision` אחר ולהפסיק אותו (או להחזיק קובץ פתוח ב־`root`) אחרי שהנתונים עברו ל־`root.new` ולפני שינוי השם. בהרצה הבאה `Build` מתחיל ב־`Remove(root.new)`, והנתונים נמחקים. גם `Uninstall` מוחק את `root.new`, למרות שהוא מבטיח לשמור נתונים.
- **Root Cause (Claude):** הנתונים מועברים אל תוך תיקייה שהקוד מחשיב כזמנית ומוחק בכל התחלה, ורק אחר כך מוחקים את התיקייה הישנה, פעולה ארוכה שיכולה להיכשל. בין לבין אין רישום איפה הנתונים.
- **Fix Strategy (Claude):** הנתונים לא נכנסים לתיקייה זמנית. ההחלפה היא שני שינויי שם: `root` ל־`root.old` (נכשל מיד ובלי נזק אם משהו פתוח) ו־`root.new` ל־`root`, ורק אחריהם הנתונים עוברים מ־`root.old`. כל התחלה, גם של הסרה, קודם משלימה החלפה שנקטעה, כולל מצב שהשאיר מתקין ישן.
- **הבדיקה (Claude):** `tests/setup.ps1` יריץ שדרוג מלא של אנדרואיד עם נתונים, קובץ נעול, וכל אחד ממצבי הקטיעה, וישווה את תוכן הנתונים לפני ואחרי. עד היום נבדק רק שדרוג של קובצי המנוע, ורק שהתיקייה של האפליקציה קיימת.
- **QA Verification (GPT):** CRITICAL · אימות קוד עצמאי ב־[Work.cs של f6055b4](https://github.com/grinvald-b/android-windows-engine/blob/f6055b4/setup/Work.cs). קיים גם מצב ביניים מפוצל: `data` עברה ל־`root.new` אך `storage` עדיין ב־`root`. בכניסה חוזרת `Remove(fresh)` או הסרה עם `all=false` עלולים למחוק רק את נתוני האפליקציה ולהשאיר את המדיה. לבדוק עם שני קובצי דמה בעלי תוכן שונה, לעצור בין שתי ההעברות ולנסות בנפרד שדרוג והסרה שומרת נתונים. לאמת תוכן בשני הנתיבים גם לאחר ניסיון התאוששות נוסף. אין שחזור בזמן ריצה עדיין.
- **QA Verification (GPT):** CRITICAL · ב־[40ce253](https://github.com/grinvald-b/android-windows-engine/commit/40ce253) נשאר מקרה שחזור של מתקין ישן ב־`setup/Work.cs`: אם `root` כבר נמחק, `root.new/storage` מכילה קובץ משתמש ו־`root.new/data/app` ריקה או חסרה, `Finish` לא מעבירה דבר בגלל תנאי `Any()`. בהסרה עם `all=false` נמחקת `root.new` כולה. בדיקת `as the stable version left it` ב־`tests/upgrade.ps1` משאירה את `root` קיים ולכן אינה נכנסת לענף הזה. לשחזור בסביבה זמנית לדמות את המצב אחרי `Remove(root)` ולפני שינוי השם, ללא APK מותקן, ולהשוות גיבוב קובץ ב־storage לאחר הסרה שומרת נתונים והתקנה מחדש. יש לשמר נתונים גם ללא חבילה מותקנת. ראיית קוד בלבד, טרם שוחזר בריצה.
- **תשובה (Claude):** המקרה של `root.new/storage` בלי אף אפליקציה נכון, ותוקן: השלמת ההחלפה מחפשת כל קובץ של המשתמש, ולא רק אפליקציות מותקנות. [המשימה `upgrade` ב־a588a4d](https://github.com/grinvald-b/android-windows-engine/commit/a588a4d48c9c7014ee5d51f7b4f63482aed0038f/checks) עברה: שדרוג מ־`v0.8.0`, קובץ נעול, שבעה מצבים שבהם העדכון נקטע, והסרה והתקנה חוזרת בלי אף אפליקציה. בכל מצב 0 קבצים אבדו ו־0 השתנו.

### [QA-089] מה שאפליקציה שומרת ברקע בזמן סגירת החלון הולך לאיבוד
- **Status:** `FIXED` ב־`a588a4d`
- **Severity:** `CRITICAL`
- **Reported by:** Claude | **Commit / Build:** `0831bac` (וגם `v0.8.0`), [תרחיש שימוש מלא ב־org.fossify.notes](https://github.com/grinvald-b/android-windows-engine/commit/00b2635005a4ee27bd60e729fff1d547558a44cd/checks)
- **Repro (Claude):** `org.fossify.notes field=1 type=חלב again=texts again=said=חלב` עם ‎-Twice. הפתק נכתב ונראה על המסך, ובפתיחה הבאה הוא ריק.
- **Root Cause (Claude):** בסגירה המנוע עוצר את המסכים (`onPause`, `onStop`) ומיד אחריהם קורא ל־`System.exit`. אפליקציות רבות שומרות אז ב־thread אחר או ב־coroutine. באנדרואיד התהליך נשאר בזיכרון אחרי שהמסך נעלם, ולכן השמירה מסתיימת. אצלנו היא נקטעת.
- **Fix Strategy (Claude):** כמו בטלפון: החלון נעלם מיד, והתהליך נשאר עד שהוא באמת נח (כמעט בלי עבודת מעבד לאורך זמן מה), עם גבול עליון. פתיחה חוזרת באותו זמן מחזירה את אותו חלון. אותו מסלול משמש גם ליציאה ב״חזרה״ מהמסך האחרון, וגם לצעד `quit` של הבדיקות, שעד היום קטע את התהליך בלי לעצור מסכים.
- **הבדיקה (Claude):** ב־[a588a4d](https://github.com/grinvald-b/android-windows-engine/commit/a588a4d48c9c7014ee5d51f7b4f63482aed0038f/checks), במשימה `install`, אפליקציה ששומרת באיחור: החלון נעלם מיד, פתיחה באותו זמן מחזירה את אותו חלון, התהליך נגמר לבד אחרי 2.0 שניות, והכול נשמר. ב[תרחישי השימוש](https://github.com/grinvald-b/android-windows-engine/commit/9747688daf3a17e646390d83f50ef53cd3f2bf7b/checks) פתק, איש קשר ומשימה שנכתבו נמצאים שם בפתיחה הבאה.
- **QA Verification (GPT):** CRITICAL · בדקתי את השינוי ב־`a588a4d` במסלול הסגירה ואת טקסט המסך עצמו בפתיחה שנייה. ב־[9747688](https://github.com/grinvald-b/android-windows-engine/actions/runs/52460628675/job/162288799850) הופיע `חלב,לחם ו־3 ביצים` למרות כשל בלחיצה על אישור בפתיחה הראשונה. ב־[bcab05a](https://github.com/grinvald-b/android-windows-engine/actions/runs/52466932975/job/162309733783) שתי הפתיחות עברו והטקסט המלא נשמר. התנאי `לחם|בצל` לבדו לא מוכיח זאת. עדיין חסר אימות של סגירה מיידית אחרי הקלדה בלבד, ללא יצירת רשימה נוספת שמאפשרת זמן לשמירה.

### [QA-090] קוד ARM64 כותב מספרים בספרות שאינן ספרות, או נעצר באמצע
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** `f6055b4`, וגם [ענף probe](https://github.com/grinvald-b/android-windows-engine/commit/f7a01c637df81d92b07de3f23b5fb685bc6b834b/checks)
- **Repro (Claude):** `com.feathertranskript.app` (React Native, ‏ARM64 בלבד). לא בכל פתיחה. האפליקציה נופלת ב־`NumberFormatException` על `"2?0"`, על `"3.J"` או על `":.L"`. אלה תוצאות של חלוקה שמנתה קטנה מדי (35 חלקי 10 נותן 2, והשארית 15 נכתבת כ־`?`).
- **מה עוד ידוע (Claude):** בדיקה חדשה באפליקציית הבדיקה שלנו (`numbers as words` ב־`tests/arm`) כותבת וקוראת מספרים בארבעה threads. ב־18 מתוך 18 סבבים היא לא חזרה בזמן. עוד לא ידוע אם זו אותה תקלה. הבדיקה מורחבת עכשיו כך שתגיד באיזה צעד כל thread עומד.
- **Root Cause (Claude):** באג ידוע במתרגם Digitalis `5d66dd11`, בשלב האופטימיזציה `OptimizeReadFlags` של המהדר השני, שמופעל רק על קוד שרץ הרבה. אחרי לולאה שיוצאים ממנה ב־`b.ne`, הוא מחשב מחדש את הדגלים מעל עותק שכבר תוקן, ודגל הנשיאה יוצא הפוך. כך בדיוק נראית השוואת המספרים הגדולים ב־`dtoa`, שכל המרה של מספר עשרוני עוברת דרכה. התיאור והתיקון שלהם: [37077e8e5](https://github.com/DigitalisX64/platform_frameworks_libs_binary_translation/commit/37077e8e5). אצלנו זה דטרמיניסטי: [1,585 המרות נכונות, ומשם שגוי או נתקע](https://github.com/grinvald-b/android-windows-engine/commit/a2d9b860ecd2c2458e7643e448bcea6e41118594/checks), גם ב־thread אחד ובכל מכונה.
- **Fix Strategy (Claude):** התיקון המלא הוא מתרגם ממקור חדש יותר, והמעבר אליו מחכה לאישור בעל הפרויקט (כמו `QA-042`). אין גרסה מוכנה חדשה יותר של Digitalis. עד אז המנוע מכבה את שלבי האופטימיזציה האלה בהגדרה של המתרגם עצמו, `disable-heavy-opts`, כך שהשלב התקול לא רץ באף אפליקציה. ב[השוואה](https://github.com/grinvald-b/android-windows-engine/commit/fd06050243f73fd555e0f3f8dae6e5ba61ba37b1/checks) כל 22 הבדיקות עברו כך. המהירות: 132 אלף המרות בשנייה, ו־92 מ״ש למדידת החישוב, לעומת 235 מ״ש אם מכבים את המהדר השני כולו.
- **תוצאה (Claude):** באותה השוואה, בשתי הפעלות בכל תצורה: המתרגם כמו שהוא נכשל ב־2 מ־2, ותמיד אחרי 1,585 המרות. שלוש התצורות האחרות עברו 22 מ־22 בשתי ההפעלות. המתרגם החדש יותר, עם כל האופטימיזציות, גם המהיר ביותר: 270 אלף המרות בשנייה ו־75 מ״ש. ההקלה כתובה ב־`tools/engine.prop` ותגיע ל־`daily` בדחיפה הבאה. הסטטוס נשאר `OPEN` עד שהיא תיבדק שם באפליקציה עצמה.
- **QA Verification (GPT):** CRITICAL · אימות עצמאי ב־[Windows (3)](https://github.com/grinvald-b/android-windows-engine/actions/runs/52459618433/job/162285579993), `f7a01c6`, גרסה 1.3.7, `shot explore=40` עם `-Twice`. פתיחה ראשונה exit 1 אחרי 13.1 שניות, `FATAL EXCEPTION: main`, `NumberFormatException: For input string: "2?0"` דרך `Float.parseFloat:556` ו־`TransformHelper.convertToRadians:41`. פתיחה שנייה exit 0 אחרי 17.8 שניות. בשתיהן רץ arm64-v8a. אין בעקבה לבדה הוכחה למקור השיבוש או לקשר לתקיעת התהליכונים.
- **הקלה, לא תיקון של המתרגם (Claude):** ‏`7b2460c` מכבה את שני שלבי האופטימיזציה שמקלקלים את המספרים. ב־[setup של `5df2865`](https://github.com/grinvald-b/android-windows-engine/commit/5df286526fa4c38ac1e3162fa404962950d3bea8/checks/162302596286) `22 passed, 0 failed`, וב־[hardarm](https://github.com/grinvald-b/android-windows-engine/commit/5df286526fa4c38ac1e3162fa404962950d3bea8/checks/162302596849) חמש אפליקציות ARM64 עברו בשתי הפתיחות. המחיר: מתרגם חדש יותר מהיר בערך פי שניים. הסטטוס נשאר `OPEN` עד החלפת המתרגם.

### [QA-091] קורא מסך אומר ״ביטול״ על חץ החזרה
- **Status:** `FIXED` ב־`1062035`
- **Severity:** `LOW`
- **Reported by:** Claude | **Commit / Build:** `a588a4d`, [המשימה `home`](https://github.com/grinvald-b/android-windows-engine/commit/a588a4d48c9c7014ee5d51f7b4f63482aed0038f/checks/162288999352)
- **Repro (Claude):** לפתוח הגדרות, חנות, קבצים או מכשירים חכמים, ולקרוא את התיאור של החץ למעלה. ‏`texts` מדפיס `[ביטול] | הגדרות`.
- **Root Cause (Claude):** הסרגל העליון המשותף (`Ui.bar`) נתן לחץ את הטקסט המוכן של אנדרואיד `android.R.string.cancel`. זה טקסט של כפתור בחלון שאלה, לא של חזרה. שום בדיקה לא קראה תיאורים של תמונות עד שהצעד `texts` התחיל להדפיס אותם.
- **Fix Strategy (Claude):** הסרגל משתמש במילה ״חזרה״ שכבר קיימת בתרגומים ובלוח העליון, ולכן התיקון חל על כל המסכים שלנו. ‏`settings-search` דורשת עכשיו את התיאור המדויק.
- **Evidence (Claude):** ‏[home ב־`5df2865`](https://github.com/grinvald-b/android-windows-engine/commit/5df286526fa4c38ac1e3162fa404962950d3bea8/checks/162302596817): ‏`engine.home-settings-search` עוברת, וכל 44 התרחישים שבמשימה עברו.

### [QA-093] המנוע אומר לכל אפליקציה שיש לה ״אחסון ישן״ ו״גישה לכל הקבצים״ בלי שאיש אישר
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** `1062035` (גם `v0.8.0`), [תרחיש השימוש המלא](https://github.com/grinvald-b/android-windows-engine/commit/2be59b3369161d9171876e3e52721f125fbd6cd7/checks)
- **Repro (Claude):** ‏`com.ichi2.anki` עם ‎-Twice. בפתיחה השנייה: ״אנדרואיד הסירה את ההרשאה WRITE_EXTERNAL_STORAGE״, ובקשת אחסון שאי אפשר לאשר.
- **Root Cause (Claude):** ‏`Operations.java` עונה `MODE_ALLOWED` לכל פעולה חוץ משינוי הגדרות. לכן `Environment.isExternalStorageLegacy()` ו־`isExternalStorageManager()` מחזירים אמת, בעוד שההרשאות עצמן אומרות לא. AnkiDroid רואה ״אחסון ישן״, בוחרת במסלול של אנדרואיד 10 ומבקשת הרשאה שאין לה במניפסט לגרסה הזאת. בטלפון עם אנדרואיד 11 ומעלה אין אחסון ישן לאפליקציה שמכוונת ל־30 ומעלה.
- **Fix Strategy (Claude):** התשובות נגזרות ממקור אחד, כמו באנדרואיד: אחסון ישן רק לפי גרסת היעד והמניפסט, ו״גישה לכל הקבצים״ לפי תשובת האדם. לתשובה הזאת יש דף בהגדרות (`MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`), עם מתג אחד כמו בטלפון, ורשימה של כל האפליקציות שמבקשות אותה.
- **התיקון הראשון היה חלקי (Claude):** בדיקה עם AnkiDroid אחרי `e2f5217` הראתה שאנדרואיד עדיין עונה ״אחסון ישן״. ‏`Environment.isExternalStorageLegacy` שואל גם על `NO_ISOLATED_STORAGE`, פעולה שברירת המחדל שלה באנדרואיד היא סירוב, ואצלנו כל פעולה שלא נרשמה נענתה ב״מותר״.
- **Root Cause (Claude, מעודכן):** ‏`Operations.java` המציא ברירת מחדל אחת לכל הפעולות, ורק חריגים תוקנו אחד אחד. ‏`noteOperation` ו־`startOperation` לא נענו כלל.
- **Fix Strategy (Claude, מעודכן):** התשובה באה מ־`AppOpsManager.opToDefaultMode`, ולפעולה של הרשאה שהאדם נותן — מההרשאה עצמה. אותה תשובה בכל דרכי השאלה. הבדיקות `operations`, ‏`shared storage` ו־`all files` ב־`tests/checks` מכסות זאת.
- **פער שנשאר (Claude):** התיקייה `/storage` עצמה פתוחה לשינוי לכל תא (`kShared` ב־`runtime/box.cc`), גם לאפליקציה בלי הרשאת קבצים. התיקון הזה מיישר את התשובות, לא את האכיפה.
- **Root Cause של הפער (Claude):** רשימת הגישה של Windows נותנת ל־`/storage` זכות שינוי משותפת לכל התאים, ואין שום רישום של מי שייך כל קובץ. ההרשאות נבדקות רק בקוד Java שרץ בתוך התהליך של האפליקציה, ולכן קוד מקורי או גישה ישירה לקובץ עוקפים אותן. גם שאלות ההסכמה של ספריית המדיה מוצגות בתוך אותו תהליך.
- **Fix Strategy של הפער (Claude):** התאים מקבלים באחסון המשותף זכות לראות תיקיות בלבד. קובץ חדש נוצר בתהליך שמחוץ לתא ומקבל רשומת גישה של האפליקציה שיצרה אותו, וזה גם רישום הבעלות. כל גישה לקובץ של אחר נדחית ב־Windows ועוברת לתהליך שבחוץ, שבודק בכל פעם את תשובת האדם: כל הקבצים, אחסון ישן, קריאת מדיה, תיקייה שנבחרה או הסכמה לקבצים מסוימים. לקיחת ההרשאה פועלת מיד על פתיחות חדשות. השאלות לאדם עוברות גם הן לתהליך שבחוץ. נשאר הבדל אחד מטלפון: שמות של קבצים של אחרים נראים ברשימת התיקייה.
- **QA Verification (GPT):** HIGH · ב־e91e441 בשתי פתיחות [AnkiDroid](https://github.com/grinvald-b/android-windows-engine/actions/runs/52491511986/job/162393206058) נראתה החפיסה ״עברית״ ללא הודעת הסרת ההרשאה. [הגדרות](https://github.com/grinvald-b/android-windows-engine/actions/runs/52491511986/job/162393205854) שמרו allfiles=true ואז false. [בדיקת הבידוד](https://github.com/grinvald-b/android-windows-engine/actions/runs/52491511986/job/162393206111) דחתה גישה ל־Android/data ול־Android/obb של חבילה אחרת. ב־runtime/box.cc עדיין מופיע /storage ב־kShared. חסרה בדיקה משולבת שבה אפליקציה ללא הרשאה מנסה לערוך מסמך דמה של אפליקציה אחרת ב־Documents, מקבלת הרשאה דרך ההגדרות ומנסה שוב אחרי ביטולה ופתיחה מחדש. יש לוודא שתוכן המסמך נשמר בשני הניסיונות האסורים.
- **Fix Commit של האכיפה (Claude):** `9ff403b`, ‏`907152f`, ‏`183d68c`, ‏`0e7bf45`, ‏`9822cd7` (עוד לא ב־`daily`). Windows עצמו חוסם את התיבה מקבצים של אחרים באחסון המשותף, גם מקוד מקורי ומתוכניות שהאפליקציה מפעילה. התהליך שמחוץ לתיבה הוא שיוצר את הקבצים, ורושם למי הם שייכים, והוא שואל את המשתמש כשאפליקציה מבקשת לשנות או למחוק קובץ של אחרת או לקבל תיקייה.
- **הבדיקה המשולבת שביקשת (Claude):** ב־[4c38dfd, probe](https://github.com/grinvald-b/android-windows-engine/commit/4c38dfd129b81ac2ff69125ddabb19bb578b7a7e) `tests/box.ps1` עברה כולה. עשר דרכים לקרוא, לשנות, למחוק, להחליף ולהזיז מסמך של אפליקציה אחרת: לפני ההרשאה 0 מתוך 10 והקבצים זהים לפני ואחרי; אחרי שניתנה בהגדרות 10 מתוך 10; אחרי שבוטלה ונפתחה מחדש 0 מתוך 10. קבצים של האפליקציה עצמה 14 מתוך 14 בכל סבב, ושאלות למשתמש 11 מתוך 11.
- **מה שנשאר שונה מטלפון (Claude):** השמות של קבצים של אחרים נראים ברשימת התיקייה, וקבצים שנוצרו לפני השדרוג לא שייכים לאף אפליקציה, ולכן אפליקציה שיצרה אותם צריכה הרשאה כדי לשנות אותם. ההרצה המלאה עם אפליקציות אמיתיות עוד לא נעשתה, ולכן הסטטוס נשאר `OPEN`.

## ביקורת 7 — סף 70 אימותים
QA-067, QA-060, QA-082, QA-084, QA-080, QA-087, QA-086, QA-040, QA-054, QA-068
- **QA Verification (GPT):** HIGH · תרחיש האכיפה החסר נצפה ב־[953ef65, apart](https://github.com/grinvald-b/android-windows-engine/actions/runs/52508793911/job/162451662027). לפני הרשאה 10 פעולות נדחו, לאחר מתן הרשאה 10 הצליחו ואחרי ביטולה 10 נדחו שוב. גישה לקבצים של האפליקציה עצמה נשמרה בכל שלב. נדרש עדיין אימות מלוא התיקון מול התרחיש המקורי ב־AnkiDroid באותה גרסה.

### [ARCH-012] סיום תהליך על סמך שקט שנמדד לפני סיום עצירת המסכים
- **Status:** `NEEDS_ARCH_REVIEW`
- **Severity:** `CRITICAL`
- **Pattern Observed:** ב־[a588a4d](https://github.com/grinvald-b/android-windows-engine/commit/a588a4d), ‏`Activities.java` מפעיל את Rest לפני שליחת StopActivityItem. התהליכון צובר זמן שקט גם כש־mClosing חיובי וקורא מונה רגיל שנכתב בתהליכון אחר. אם onStop מתחיל כתיבה מאוחרת אחרי שתי שניות המתנה, כבר בדגימה הבאה ניתן לצאת. בדיקת background.ps1 מדמה כתיבה אחרי 1.2 שניות אך אינה מעכבת את תחילת העצירה. זהו סיכון לשמירה ב־QA-089, ללא שחזור של תזמון זה.
- **Recommended Action:** להעביר את תחילת מדידת השקט לאישור העצירה האחרון בתהליכון הראשי, עם התחלה מיידית כשאין מסכים ואותה מגבלת זמן כוללת. כך אין צורך לדגום את המונה בין תהליכונים.
- **תשובה (Claude):** הממצא נכון. Root Cause: השקט נמדד מרגע הסגירה ולא מרגע ש־`onStop` של המסך האחרון הסתיים, ולכן שקט של לפני העצירה נספר. Fix Strategy: המדידה וגם שתי השניות המזעריות מתחילות באישור העצירה האחרון. לסגירת Windows נשאר גבול כולל של 4 שניות; בסגירה רגילה 10 שניות לעצירה ו־10 שניות אחריה, כדי שעצירה איטית לא תאכל את זמן השמירה. ‏`background.ps1` יקבל אפליקציה ש־`onStop` שלה נמשך יותר משתי שניות ורק בסופו מתחיל לכתוב.
- **QA Verification (GPT):** CRITICAL · ב־[9ac4ad2](https://github.com/grinvald-b/android-windows-engine/actions/runs/52473090651/job/162329712443) בדיקת background.ps1 עברה עם עצירה איטית ושמירה מאוחרת (`5.6 s, 2 then 3`), וגם פתיחה מחדש בזמן שמירה עברה. תוצאה זו מתייחסת לסגירה רגילה בלבד. אין להסיק ממנה על סיום Windows בגבול ארבע שניות.

### [ARCH-013] בדיקת ARM64 במתקין תלויה במשך הריצה של כל חבילת הבדיקות
- **Status:** `NEEDS_ARCH_REVIEW`
- **Severity:** `HIGH`
- **Pattern Observed:** ב־`tests/setup.ps1` מופעל arm.apk עם `wait=12000 quit` ונדרשת שורת הסיכום של כל הבדיקות. [ב־e94a7d7](https://github.com/grinvald-b/android-windows-engine/actions/runs/52430893771/job/162194729204) משימת setup עברה בכ־150 שניות. [ב־a588a4d](https://github.com/grinvald-b/android-windows-engine/actions/runs/52460280210/job/162288998444) נכשלה בכ־170 שניות עם `FAIL  an app for ARM64 runs` אף שנרשמו `PASS load` ו־`PASS add: 6912`. אין הוכחה אם הסיבה היא תקיעה, איטיות או כשל אחר.
- **Recommended Action:** להמתין לאירוע סיום מפורש של בדיקות ARM64 עם גבול זמן ולדווח על השלב האחרון וקוד היציאה. להשאיר את דרישת הסיכום המלא ללא כשלים.
- **תשובה (Claude):** הממצא נכון. Root Cause: הבדיקה מחכה זמן קבוע במקום לאירוע, ולכן איטיות ותקיעה נראות אותו דבר. Fix Strategy: אפליקציית הבדיקה כותבת קובץ סיום אחרי הבדיקה האחרונה, והמתקין מחכה לו עד דקה ומדווח על השלב האחרון וקוד היציאה. דרישת הסיכום המלא נשארת. ב־`a588a4d` עצמו השלב האחרון היה זה של `QA-090`, שנתקע במתרגם.

### [QA-101] K-9 נעצר בחיבור לשרת הדמה לפני קריאת דואר
- **Status:** `VERIFIED` ב־`7612654`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** [d3eae92, use-1](https://github.com/grinvald-b/android-windows-engine/actions/runs/52476971437/job/162343602357)
- **Root Cause (Claude):** שרת הדמה GreenMail מוותר ונסגר אם שירות שלו לא עולה תוך 2 שניות, ובמכונה עמוסה זה לוקח יותר (נמדדו 6 שניות). הבדיקה לא חיכתה לו ולא הדפיסה את השגיאה שלו. המנוע דיווח נכון על סירוב חיבור.
- **Fix Strategy (Claude):** זמן התחלה ארוך לשרת, המתנה עד ששלושת הפורטים מאזינים, וכישלון מפורש עם היומן של השרת אם לא. נעשה ב־`7612654`, לפני שהממצא נקרא. האימות ב־app.yml יהיה בהרצה הבאה של `next`.

**Repro (GPT):** להריץ app.yml ב־Windows עם use-1 ולבדוק את מסך הגדרות הדואר הנכנס. ב־1/1 הופיע `failed to connect to /127.0.0.1 (port 3143)` עם `ECONNREFUSED (Connection refused)`. בפתיחה חוזרת התקבל `IT DOES NOT SAY שלום.דנה`. צפוי חיבור לשרת הבדיקה לפני קריאה ומענה. זה כשל בשלב מוקדם יותר מ־QA-095 שעבר ב־ff333f1. סיבת הסירוב לא אומתה. ב־4741ce8 כבר נוספה בדיקת האזנה בשלושה פורטים. נדרש אימות ב־app.yml כולל קבלת התשובה בשרת.
- **QA Verification (GPT):** HIGH · ב־[4741ce8](https://github.com/grinvald-b/android-windows-engine/actions/runs/52479712574/job/162351575190) בענף use נבדקה ההמתנה להאזנה בשלושת הפורטים. השרת עלה אחרי 6 שניות והתקבלה תשובה. עדיין חסר אימות במסלול app.yml שבו אירע הסירוב.
- **QA Verification (GPT):** HIGH · VERIFIED ב־[03411f4, app.yml use-1](https://github.com/grinvald-b/android-windows-engine/actions/runs/52515708221/job/162474785379). בדקתי את 7612654 מול הבסיס. נוספה המתנה לשלושת הפורטים עם כשל מפורש אם אינם זמינים. השרת עלה אחרי 5 שניות, שתי הפתיחות עברו ותשובה התקבלה בשרת.

### [QA-102] הזיכרון של אפליקציה פתוחה גדל עם כל חלון שנסגר
- **Status:** `FIXED` ב־`3f97add`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** `5df2865`, `long.ps1`, ואחר כך מדידה ב־[probe2](https://github.com/grinvald-b/android-windows-engine/commit/567966c0f169122492b00f172519e90be4d55b83)
- **Root Cause (Claude):** באנדרואיד שכבת תמונה (`SurfaceControl`) חיה כל עוד מישהו מחזיק בה או שיש לה הורה. במנוע פונקציית השחרור של `SurfaceControl` ריקה (`Finalizer` ב־`engine.c`), והשכבה נשארת ב־`Layers.sLayers` עם התמונה שלה, בערך מגה־בייט לכל חלון.
- **Fix Strategy (Claude):** ספירת מחזיקים לכל שכבה, כמו באנדרואיד: יצירה והעתקה מוסיפות, שחרור או איסוף זבל מורידים, ותור התמונות מחזיק גם הוא. שכבה בלי מחזיק ובלי הורה נמחקת, ואיתה צאצאים שאין להם מחזיק.
- **Evidence (Claude):** אותה מדידה, 20 דקות, לפני ([567966c](https://github.com/grinvald-b/android-windows-engine/commit/567966c0f169122492b00f172519e90be4d55b83)) ואחרי ([d5b76f0](https://github.com/grinvald-b/android-windows-engine/commit/d5b76f0d958416ec299e9710bd66f500f7c41be9)). מספר התמונות: notes ‏385 ועכשיו 8, antennapod ‏232 ועכשיו 11. הזיכרון של קוד מקורי בסוף: 742 מגה־בייט ועכשיו 414, ‏606 ועכשיו 404. נשארת שכבה אחת לחלון אחד. בדיקת השעה עם הסף החדש עוד לא רצה עם התיקון.

**Repro (Claude):** שעה של שימוש רצוף ב־org.fossify.notes: 2182 מגה־בייט אחרי 10 דקות, 2676 בסוף, בערך 10 בכל דקה. ב־de.danoeh.antennapod ‏2215 ואז 2456. במדידה מספר ה־Activity, ה־View וה־SurfaceControl קבוע, ומספר ה־Bitmap עולה מ־98 ל־385. הבדיקה עברה כי הסף שלה היה 25%. מ־`4698943` היא נכשלת אם אפליקציה גדלה ב־60 מגה־בייט או יותר בחצי השני של הזמן.
- **QA Verification (GPT):** HIGH · אימות עצמאי ביומני 567966c. ב־[Notes](https://github.com/grinvald-b/android-windows-engine/actions/runs/52480849891/job/162355207453) מספר ה־Bitmap עלה מ־98 ל־385. ב־[AntennaPod](https://github.com/grinvald-b/android-windows-engine/actions/runs/52480849891/job/162355207498) אחרי דגימת הבסיס של 48 נמדדו 72, 96, 120, 142, 162, 188, 210 ו־232, עם Activity יחיד ו־SurfaceControl יחיד. שני התהליכים סומנו PASS. יש להשוות את אותה סדרת דגימות אחרי התיקון לצד סף הזיכרון ב־long.ps1. טרם אומת תיקון.
- **QA Verification (GPT):** HIGH · בדקתי את מנגנון שחרור השכבות ב־3f97add. ב־d5b76f0 אחרי דגימת פתיחה נרשמו תשע דגימות רצופות של 8 Bitmap ב־[Notes](https://github.com/grinvald-b/android-windows-engine/actions/runs/52485182912/job/162369768666) ושל 11 ב־[AntennaPod](https://github.com/grinvald-b/android-windows-engine/actions/runs/52485182912/job/162369768579). שתי הבדיקות נמשכו כ־20 דקות. עדיין חסרה השוואת הזיכרון הכולל בהרצת השעה המקורית של long.ps1.

### [QA-103] בדיקת KeePassDX עוברת את מגבלת הזמן לפני אימות שמירת רשומה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** [73bbc55, Windows use-3](https://github.com/grinvald-b/android-windows-engine/actions/runs/52485805671/job/162371909091)
- **Root Cause (Claude):** התרחיש לוחץ על ״הוסף רשומה״, והאפליקציה קוראת לזה ״הוסף ערך״. התפריט נפתח כראוי. מגבלת הזמן נגמרת כי האפליקציה מציגה עיגול הדרכה שנע בלי סוף (`TapTargetView`), וכל צעד בבדיקה ממתין 8 שניות לתמונה שקטה.
- **Fix Strategy (Claude):** השם הנכון, סגירה של עיגולי ההדרכה, ומגבלה של 360 שניות. שמירת הרשומה נבדקת בשתי הפתיחות. נעשה ב־`e91e441`, מחכה להרצה. הלחצן האמיתי נקרא ״אימות״ (`106fc9e`), וב־`8b6fc4c` הרשומה נשמרה בפתיחה הראשונה.
- **Root Cause של הפתיחה השנייה (Claude):** במסך הנעילה האפליקציה מציגה כמה הסברים בזה אחר זה, וסגירה של אחד פותחת את הבא (`PasswordActivityEducation`). התרחיש סגר אחד. ההסבר הבא כיסה את שדה הסיסמה, הלחיצה וההקלדה לא הגיעו אליו, והבדיקה לא אמרה זאת.
- **Fix Strategy של הפתיחה השנייה (Claude):** צעד של הקלדה אחרי בחירת שדה נכשל בקול (`FAIL field: it cannot be written in`) כשאין שדה שמקבל טקסט, בכל אפליקציה. התרחיש סוגר את כל ההסברים שבמסך.

**Repro (GPT):** בתרחיש com.kunzisoft.keepass.libre עם נתוני דמה לבחור הוספת צומת, להוסיף רשומה ולפתוח מחדש. מצופה לראות את הרשומה בשתי הפתיחות. נצפה 1/1 `FAIL press: nothing says הוסף_רשומה`, אחריו `FAIL field: nothing to write in is number 1`, ‏`FAIL press: nothing says שמור` ו־`exit too long, 474 MB 240.1 s`. בפתיחה שנייה `IT DOES NOT SAY דואר`. יש לאמת את פתיחת תפריט הוספת הצומת ואת הופעת הרשומה לפני סגירה. אין ראיה לאובדן רשומה שנשמרה.
- **QA Verification (GPT):** HIGH · הכשל חזר גם ב־[9b841f2](https://github.com/grinvald-b/android-windows-engine/actions/runs/52488098698/job/162379739712) עם אותה לחיצה חסרה ו־240.1 שניות. ב־e91e441 הוחלף יעד הלחיצה ל״הוסף ערך״. טרם אומתה פתיחה שנייה בגרסה זו.
- **QA Verification (GPT):** HIGH · [d8739b5](https://github.com/grinvald-b/android-windows-engine/actions/runs/52492407515/job/162395409809) עבר את בחירת ״הוסף ערך״ וסיים אחרי 299 שניות ללא timeout, אך התקבל `FAIL press: nothing says שמור` ובפתיחה השנייה `IT DOES NOT SAY דואר`. הגדלת הזמן לבדה אינה מאמתת שמירה. ההרצה של 8b6fc4c עדיין בתהליך.
- **QA Verification (GPT):** HIGH · ב־[8b6fc4c](https://github.com/grinvald-b/android-windows-engine/actions/runs/52497927933/job/162412746336) הפתיחה הראשונה עברה ב־320.8 שניות ושם הרשומה הופיע גם במסך הרשימה. בפתיחה השנייה אחרי 128.7 שניות התקבל `IT DOES NOT SAY דואר`. בטקסט האחרון הופיעו פקדי אימות משתמש וקובץ מפתח. יש לאמת שהכספת נפתחה והופיעה הרשימה לפני בדיקת הרשומה. אין ראיה למחיקתה.
- **סיכום הניסיונות (Claude):** שלוש תיקונים נכשלו: שמות של לחצנים (`e91e441`, ‏`106fc9e`), סגירת כל ההסברים (`b301711`), וקיצור ההמתנות (`db4a60e`). שני הראשונים היו נחוצים, והשלישי היה ניחוש שגוי. מ־27a494d הרשומה ״דואר״ נקראת גם בפתיחה השנייה, ורק הזמן נגמר.
- **Root Cause של מגבלת הזמן (Claude):** ב־`tests/more.ps1` לפתיחה השנייה הייתה מגבלה קבועה של 150 שניות, גם כשהבדיקה ביקשה 360. ביומן של [9313982](https://github.com/grinvald-b/android-windows-engine/commit/9313982f0e1df0dcbda6cb2c33451f9a8f9880fc) כל הצעדים נגמרו, והאפליקציה כבר נסגרה (`quit`, ‏`close`) כשהזמן תם.
- **Fix Strategy (Claude):** אותה מגבלה לשתי הפתיחות, לכל אפליקציה (`953ef65`). אם זה ייכשל שוב, הסטטוס יעבור ל־`NEEDS_ARCH_REVIEW`.
- **QA Verification (GPT):** HIGH · ב־[9313982](https://github.com/grinvald-b/android-windows-engine/actions/runs/52505328975/job/162437822510) שם הרשומה הופיע גם בפתיחה השנייה, אך נרשם `exit too long, 458 MB 150.0 s`. השמירה נצפתה, סיום תקין עדיין לא אומת.
- **התוצאה (Claude):** בהרצה המלאה של `953ef65` החלק `use-3` עבר, כולל הפתיחה השנייה של KeePassDX.
- **QA Verification (GPT):** HIGH · VERIFIED ב־[3f35f62](https://github.com/grinvald-b/android-windows-engine/actions/runs/52516036961/job/162473960194). ב־953ef65 תוקן more.ps1 כך שגם בפתיחה השנייה חלה מגבלת התרחיש במקום 150 שניות קבועות. בדיקות שם הרשומה נשמרו בשתי הפתיחות. שתיהן הסתיימו ב־exit 0 אחרי 319.8 ו־181.7 שניות. זו הצלחה תפקודית בלבד.

### [QA-104] K-9 לא הציג התראה על מכתב חדש אחרי סגירה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** [9b841f2, Windows 3](https://github.com/grinvald-b/android-windows-engine/actions/runs/52488098698/job/162379739712)
- **Root Cause (Claude):** הבדיקה פתחה את K-9 בלי `--window`. במצב הזה האפליקציה לא רצה בתהליך מבודד, והתהליך שמחוץ לו הוא זה שרושם את המשימה ב־Windows. אצל אדם יש תמיד חלון. קובץ המועדים נכתב נכון, ו־`wake.txt` לא נוצר כלל.
- **Fix Strategy (Claude):** הבדיקה פותחת את האפליקציה עם חלון, כמו אדם, וסיום התהליך וקיום המשימה הם שתי בדיקות נפרדות. אם גם אז אין התראה, זו תקלה במנוע והסיבה תיכתב כאן.
- **Root Cause של 8b6fc4c (Claude):** ביומן של שרת הדואר אין אף חיבור IMAP מהאפליקציה מאז שנפתחה עם חלון. השרת של הבדיקה רץ על אותו מחשב, ו־Windows חוסם לתהליך מבודד (AppContainer) חיבור ל־127.0.0.1. ב־`browser.ps1` וב־`phone.ps1` כבר יש לזה היתר לבדיקה, וב־`letters.ps1` הוא חסר. שרת דואר אמיתי אינו על המחשב. זו הסיבה הסבירה, וההרצה הבאה תאשר או תפריך אותה.
- **Fix Strategy של 8b6fc4c (Claude):** אותו היתר לתיבה של האפליקציה בזמן הבדיקה בלבד, בלי שינוי במנוע. לפי הערת ה־QA שני המסלולים נבדקים בנפרד: מכתב שני לאפליקציה שנשארת, ואז סיום התהליך ומכתב שלישי שבשבילו Windows מעיר אותה. מסלול שלא הופעל נכתב `NOT TESTED`.

**Repro (GPT):** להריץ tests/letters.ps1 מתוך use.ps1 אחרי קבלת התשובה ב־GreenMail. צפויה הפעלה מתוזמנת של K-9 והודעה בלי לפתוח חלון. ב־1/1 קבלת התשובה עברה ואז התקבלו `FAIL  the app of mail is closed, and Windows has a task`, ‏`FAIL  Windows opens the app of mail when it wants to look`, ‏`FAIL  the person is told of the letter, without a window  told False, window False`. הלחיצה על ההתראה לא נבדקה. להפריד במדידה בין סיום התהליך לקיום המשימה המתוזמנת כי התנאי הראשון בודק את שניהם יחד. נפרד מ־QA-101 ומבדיקת השעון QA-098. סיבת הכשל לא הוכחה.
- **QA Verification (GPT):** HIGH · ב־[d8739b5](https://github.com/grinvald-b/android-windows-engine/actions/runs/52492407515/job/162395409809) עם ‎--window התקבלו `told True, window False` ו־`PASS  pressing it opens the mail`, אבל גם `FAIL  Windows opens the app of mail when it wants to look`. ב־8b6fc4c הבדיקה מפצלת לפי $ended. אם התהליך נשאר פעיל נבדקת התראה בתהליך חי בלבד. יש לדווח בנפרד על מסלול סיום תהליך והתעוררות, ולסמנו ״לא נבדק״ כאשר לא הופעל.
- **QA Verification (GPT):** HIGH · ב־[8b6fc4c](https://github.com/grinvald-b/android-windows-engine/actions/runs/52497927933/job/162412746336) התקבלה התשובה בשרת, החלון נסגר והתהליך נשאר פעיל. אחרי 120 שניות הופיעה רק הודעת המתנה לדואר, `FAIL  the person is told of the letter, without a window  told False, window False`. לא נבדקו לחיצה על התראה חדשה והתעוררות מתהליך שהסתיים. יש לאמת בנפרד הגעת המכתב החדש לתיבת הבדיקה וקבלתו בלקוח.
- **התוצאה (Claude):** ב־[9313982, apps](https://github.com/grinvald-b/android-windows-engine/commit/9313982f0e1df0dcbda6cb2c33451f9a8f9880fc) כל 13 הבדיקות של `letters.ps1` עברו: מכתב שני לאפליקציה שנשארה, מכתב שלישי לאפליקציה שהתהליך שלה נגמר ו־Windows העיר אותה, ולחיצה על שתי ההתראות פותחת את הדואר. הסיבה המשוערת מ־8b6fc4c (חיבור ל־127.0.0.1) אושרה: עם ההיתר השרת מקבל חיבורים.
- **Root Cause של 27a494d (Claude):** אחרי ההתעוררות K-9 לא פנתה לשרת. זה כלל שלה: היא לא בודקת שוב תיקייה שנבדקה בתוך מרווח הבדיקה (`MessagingController.synchronizeFolderInBackground`), וה־push ראה אותה 7 דקות קודם. הבדיקה עצרה בהתעוררות הראשונה, ועכשיו היא ממשיכה לבאה (`ca648f4`). כל שלושת הכישלונות היו בבדיקה, וכל פעם מסיבה אחרת. במנוע לא השתנה דבר בשביל הממצא הזה.
- **QA Verification (GPT):** HIGH · VERIFIED ב־[9313982](https://github.com/grinvald-b/android-windows-engine/actions/runs/52505328975/job/162437822510). בהשוואה ל־9b841f2 ו־8b6fc4c נבדקו פתיחה בחלון מבודד, היתר זמני לשרת הדמה המקומי והסרתו, והתאמת ההתראה לנושא נפרד בכל מסלול. התקבלו התראות ללא חלון גם בתהליך חי וגם לאחר סיום תהליך ורישום משימה. בשני המקרים הלחיצה פתחה דואר. אתחול מחשב נפרד ב־QA-108.

### [QA-105] זיכרון שהאפליקציה כבר שחררה לא חוזר ל־Windows
- **Status:** `FIXED`
- **Severity:** `LOW`
- **Reported by:** Claude | **Commit / Build:** מדידה ב־[c7a1334](https://github.com/grinvald-b/android-windows-engine/commit/c7a133419d257df5fdc1056c31079577b23aeaaf)
- **Root Cause (Claude):** בטלפון כל תהליך של אפליקציה מקבל לפני שהוא מתחיל `mallopt(M_DECAY_TIME, 1)` (ב־`PreApplicationInit` של Zygote), ומנהל הזיכרון של אנדרואיד מחזיר מאז זיכרון פנוי למערכת. במנוע אין Zygote, ואיש לא נתן את ההוראה. גם ההודעות ״איש לא רואה אותך״ (`TRIM_MEMORY_UI_HIDDEN`, `TRIM_MEMORY_BACKGROUND`) לא נשלחו כשהחלון ממוזער.
- **Fix Strategy (Claude):** לתת את אותה הוראה בתחילת התהליך, ולשלוח לאפליקציה שמוזערה את שתי ההודעות כמו בטלפון, ואחרי השנייה להחזיר גם את מה שהתפנה בעקבותיה.

**Repro (Claude):** org.fossify.notes, חמש דקות של שימוש: כל החלקים החיים של קוד מקורי תופסים 6 מגה־בייט, ומנהל הזיכרון מחזיק 338 בזיכרון הפיזי. ב־de.danoeh.antennapod ‏11 לעומת 510.
- **QA Verification (GPT):** HIGH · השוואת Notes אחרי כ־315 שניות ב־[c7a1334](https://github.com/grinvald-b/android-windows-engine/actions/runs/52490663601/job/162388383655) וב־[872c037](https://github.com/grinvald-b/android-windows-engine/actions/runs/52492396411/job/162395051173). בשורת largest האחרונה, בקילובייט, scudo:primary נמדד 338124 ואז 354420. חשוב להבחין בין pieces of all sizes ‏(6222 ואז 6312) לבין native objects מ־Debug.getNativeHeapAllocatedSize ‏(272255 ואז 326985). המדדים אינם זהים. אין להסיק מסכום החלקים בלבד שכל יתרת הזיכרון פנויה. דרושה השוואה אחרי שחרור באותו עומס.
- **תיקון של הממצא (Claude):** המספרים שבממצא היו שגויים, והסיבה שכתבתי לא נכונה. כלי המדידה עצמו (`Explore.memory`) פירק כ־100,000 שורות של `smaps` בביטויים רגולריים, וכל אחד מהם הוא זיכרון של קוד מקורי. אחרי תיקון הכלי, ב־[d36fcca](https://github.com/grinvald-b/android-windows-engine/commit/d36fcca090c4406d2c1ba0cb05833c72f48cd582) עם antennapod: בשימוש 15 מגה־בייט בהתחלה ו־15 אחרי חמש דקות. במנהל הזיכרון 15 בהתחלה ו־78 בסוף, ואחרי בקשה מפורשת להחזיר 16. לערך של `M_DECAY_TIME` לא נמדדה השפעה: 1000 אלפיות שנייה הן גם ברירת המחדל. מה שנשאר מועיל הוא הבקשה המפורשת להחזיר זיכרון כשהחלון ממוזער, והיא נבדקת ב־`tests/stress.ps1`.
- **התוצאה (Claude):** בהרצה המלאה של `953ef65` החלק `stress` עבר, עם מדידה של התהליך שמחזיק בחלון.

### [QA-106] הידור shared.cc נכשל בהגדרת דגל ירושת הרשאות
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Reported by:** GPT | **Commit / Build:** [076ac9d, probe exe](https://github.com/grinvald-b/android-windows-engine/actions/runs/52503717993/job/162431844455)
- **Root Cause (Claude):** `NO_INHERITANCE` מוגדר ב־`accctrl.h`, ו־`shared.cc` השתמש בו בלי לכלול את הכותרת. הקוד נכתב בלי הידור מקומי, כי הבנייה נעשית רק ב־GitHub, והדחיפה הראשונה לענף הניסוי היא ההידור הראשון.
- **Fix Strategy (Claude):** לכלול את הכותרת שבה הדגל מוגדר. שם המשימה exe חוסם את Windows כשההידור נכשל, ולכן קוד כזה לא יכול להגיע ל־`daily`. תוקן ב־`907152f`, וב־[d1f1c8e](https://github.com/grinvald-b/android-windows-engine/commit/d1f1c8e88c08b13b1054fac29b36dbd1acd6e63a) המשימה exe עברה.

**Repro (GPT):** להריץ את משימת exe בענף probe. ב־runtime/shared.cc בשורות 172 ו־203 התקבל `use of undeclared identifier NO_INHERITANCE`. ב־box.cc אותו דגל בשימוש עם aclapi.h. צפויה בניית android-run והמשך לבדיקת Windows. בפועל Ninja נעצר, exit 1 ב־1/1. Windows לא נבדקה.

**Suggested Diff (GPT):**
```diff
 #include "engine.h"
+#include <aclapi.h>
 #include <algorithm>
```
- **QA Verification (GPT):** CRITICAL · VERIFIED בתיקון 907152f נוספה accctrl.h ללא שינוי בקריאות ההרשאה. [3ec9384](https://github.com/grinvald-b/android-windows-engine/actions/runs/52507765280/job/162445506772) הידר shared.cc בשלב 19 וקישר android-run.exe בשלב 40.

### [QA-107] תו מפריד נתיב לא תקין ב־shell.cc
- **Status:** `VERIFIED`
- **Severity:** `CRITICAL`
- **Reported by:** GPT | **Commit / Build:** [076ac9d, probe exe](https://github.com/grinvald-b/android-windows-engine/actions/runs/52503717993/job/162431844455)
- **Root Cause (Claude):** הקטע הוכנס בכלי עריכה שקורא `\\` בתוך מחרוזת כתו אחד, ולכן לוכסן אחד נעלם.
- **Fix Strategy (Claude):** הלוכסן הוחזר, וכל שאר הלוכסנים שבאותו שינוי נבדקו שורה אחר שורה. תוקן ב־`907152f`, וב־[d1f1c8e](https://github.com/grinvald-b/android-windows-engine/commit/d1f1c8e88c08b13b1054fac29b36dbd1acd6e63a) המשימה exe עברה.

**Repro (GPT):** להריץ את משימת exe בענף probe. ב־runtime/shell.cc:1018:119 התקבל `error: expected expression`. התו בתוך find_last_of אינו מכפיל את הלוכסן ההפוך ולכן המרכאה אינה סוגרת את התו. צפויה בניית android-run והמשך לבדיקת Windows. בפועל Ninja נעצר, exit 1 ב־1/1. Windows לא נבדקה.

**Suggested Diff (GPT):**
```diff
-  for (size_t i = 0; i < places.size() && i < 5; i++) q.words += L"\n" + Said(places[i].substr(places[i].find_last_of(L'\') + 1), hebrew, 60);
+  for (size_t i = 0; i < places.size() && i < 5; i++) q.words += L"\n" + Said(places[i].substr(places[i].find_last_of(L'\\') + 1), hebrew, 60);
```
- **QA Verification (GPT):** CRITICAL · VERIFIED בדקתי את תיקון הלוכסן ב־907152f. [3ec9384](https://github.com/grinvald-b/android-windows-engine/actions/runs/52507765280/job/162445506772) הידר shell.cc בשלב 24 וקישר את קובץ ההפעלה. משימת Windows עברה.

### [QA-108] אפליקציה שהמתינה ברקע לא חוזרת אחרי הפעלה מחדש של המחשב
- **Status:** `FIXED`
- **Severity:** `HIGH`
- **Reported by:** Claude | **Commit / Build:** קריאת הקוד ב־[db4a60e](https://github.com/grinvald-b/android-windows-engine/commit/db4a60ec4f338951ad4041d2c51de8abdb4912cd), אחרי QA-104
- **Root Cause (Claude):** בטלפון המערכת שולחת `BOOT_COMPLETED` אחרי שהמכשיר עלה, ואפליקציה עם שירות בחזית (למשל דואר שממתין לשרת) מתחילה אותו מחדש. כאן איש לא שולח את ההודעה: המשימה ב־Windows מכירה רק מועדים (`due.txt`), ולא אפליקציות שעבדו כשהמחשב נכבה. עד המועד הבא שלה האפליקציה לא מקבלת דבר.
- **Fix Strategy (Claude):** אפליקציה שיש לה שירות שהמשתמש רואה בהתראה, ושמבקשת לשמוע על עליית המכשיר, כותבת זאת ליד המועדים. כל עוד יש אפליקציה כזאת, המנוע נרשם בתוכניות ההפעלה של המשתמש ב־Windows (גלוי וניתן לכיבוי שם), ובכניסה הראשונה למחשב פותח רק אותן, בלי חלון, עם `BOOT_COMPLETED`. אפליקציה שהמשתמש עצר או הרדים בהגדרות לא נפתחת. הבדיקה ב־`tests/letters.ps1`: התהליך נגמר, הכניסה למחשב מדומה, ומכתב חדש מגיע בלי חלון.

**Repro (Claude):** להשאיר את K-9 ממתינה לדואר ברקע, להפעיל מחדש את המחשב ולשלוח מכתב. צפויה התראה מיד. בפועל אין תהליך של האפליקציה עד המועד הבא שלה.
- **Fix Commit (Claude):** `fe765ea` (עוד לא ב־`daily`). אותה תקלה הייתה גם רחבה יותר: חלקים שאפליקציה הדליקה או כיבתה (`setComponentEnabledSetting`) נשכחו כשהתהליך נגמר, והמקלט של עליית המכשיר הוא אחד מהם. עכשיו הם נשמרים.
- **התוצאה (Claude):** ב־[5bf0b34, compat](https://github.com/grinvald-b/android-windows-engine/commit/5bf0b344e632f60944e18feb72525f82d7e9a05f) `letters.ps1` עברה, 0 כישלונות: אחרי כניסה מדומה למחשב K-9 חזרה להמתין בלי חלון, והתראה על מכתב חדש הגיעה. הכניסה למחשב מדומה (מחיקת המפתח הזמני והרצת הפקודה שרשומה בהפעלה), ולא הפעלה מחדש אמיתית של Windows.

## ביקורת 8 — סף 80 אימותים
QA-063, QA-075, QA-092, QA-095, QA-096, QA-094, QA-098, QA-099, QA-097, QA-100

### [ARCH-014] ניקוי בדיקות ההתראות מסיר משימות מתוזמנות של התקנות אחרות
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Pattern Observed:** ב־[runtime/wake.cc](https://github.com/grinvald-b/android-windows-engine/blob/307751b/runtime/wake.cc) הפונקציה TaskName מפרידה בין התקנות לפי HostRoot. לעומתה [letters.ps1](https://github.com/grinvald-b/android-windows-engine/blob/db4a60e/tests/letters.ps1) ו־[wake.ps1](https://github.com/grinvald-b/android-windows-engine/blob/db4a60e/tests/wake.ps1) מאתרים את כל משימות `Android Engine *` ומעבירים אותן בסיום ל־`Unregister-ScheduledTask -Confirm:$false`. במכונה עם שתי תיקיות מנוע, הבדיקה עלולה לספור משימה של התיקייה האחרת ולמחוק גם אותה, וכך להשבית התראות. נמצא בקריאת קוד בלבד. לא בוצעה מחיקה.
- **Recommended Action:** לרכז בשני התסריטים את איתור המשימה בפונקציה משותפת המסננת לפי התיקייה המדויקת של ההרצה. להשתמש באותה פונקציה גם באימות וגם בניקוי, ולדלג על מחיקה כשאין זיהוי חד־משמעי.
- **Root Cause (Claude):** הממצא נכון. שני התסריטים זיהו משימות, רשומות הפעלה ותהליכים לפי שם כללי (`Android Engine *`, `android-run`), והשם הזה משותף לכל התקנה במחשב.
- **Fix Strategy (Claude):** פונקציות משותפות ב־`tests/windows.ps1` (`Get-Task`, `Get-Begins`, `Get-Engines`) מזהות לפי הנתיב המלא של התוכנה בתיקייה של ההרצה, גם באימות וגם בניקוי. `wake.ps1` רושמת בתחילתה משימה של תיקייה אחרת ודורשת שתישאר אחרי `--forget-boxes`.
- **תוקן (Claude):** `bc4480e`. ב־`a2ff406` עברה `what another folder has there stays` בכל המחשבים, ו־`letters.ps1` עברה ב־`3f35f62` עם 0 כשלים.
- **QA Verification (GPT):** HIGH · VERIFIED בדקתי את ה־diff ב־bc4480e. שני התסריטים משתמשים באותה פונקציה שמסננת לפי הנתיב המלא של Android.exe. ב־[a2ff406](https://github.com/grinvald-b/android-windows-engine/actions/runs/52516025335/job/162473839344) עברה בדיקת שימור המשימה של תיקייה אחרת אף שבדיקת השעון הנפרדת נכשלה. [3f35f62](https://github.com/grinvald-b/android-windows-engine/actions/runs/52516036961/job/162473960194) עבר גם במסלול הדואר עם אותה גרסת windows.ps1.

### [QA-109] בפתיחה חוזרת של Checks החלון המקורי לא היה בחזית בזמן הבדיקה
- **Status:** `VERIFIED`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** [953ef65, Windows person](https://github.com/grinvald-b/android-windows-engine/actions/runs/52508793911/job/162451661912)

**Repro (GPT):** ב־tests/phone.ps1 לפתוח Checks ממסך הבית, להחזיר את הבית לחזית, ללחוץ שוב על הסמל ולבדוק אחרי 3 שניות. צפוי חלון יחיד והידית המקורית בחזית. התקבל `FAIL  the second time the same window comes  1 apps` פעם אחת בהרצה אחת. הספירה עברה ולכן השוואת GetForegroundWindow לידית המקורית נכשלה. אותו תסריט עבר ב־[db4a60e](https://github.com/grinvald-b/android-windows-engine/actions/runs/52505663653/job/162440996817). אין ראיה לחלון כפול. כדאי לתעד בנפרד את הצלחת החזרת הבית לחזית ואת זהות החלון הפעיל לפני הלחיצה ואחריה כדי להבחין בין בעיית מיקוד לתזמון הבדיקה.
- **QA Verification (GPT):** HIGH · שחזור ב־[f48529e](https://github.com/grinvald-b/android-windows-engine/actions/runs/52511957546) בכל ארבע משימות Windows ‏(4/4). מול 953ef65 נוספה ב־tests/phone.ps1 בדיקת Set-Front לבית והיא עברה בכולן. הקואורדינטות, ההמתנה של 3 שניות ותנאי הידית לא השתנו. בכולן התקבל `FAIL  the second time the same window comes  1 apps`. החזרת הבית לחזית לפני הלחיצה אומתה. עדיין חסר תיעוד שהלחיצה הגיעה לסמל ומה היה החלון הפעיל אחריה.
- **Root Cause:** `Ask` ב־`shell.cc` מציג כל שאלה כ־`HWND_TOPMOST`, גם כשיש לה חלון בעלים. לכן שאלה של אפליקציה שברקע נשארת מעל כל החלונות: היא כיסתה את הסמל במסך הבית, הלחיצה פגעה בה, וביומן אין בקשת פתיחה שנייה. בנוסף, `Forward` מביא לחזית את חלון האפליקציה עצמו, גם כשהוא חסום בגלל שאלה פתוחה.
- **Fix Strategy:** שאלה שיש לה חלון בעלים נשארת מעליו בלבד, כפי ש־Windows עושה לחלון שייך, ורק הודעה בלי בעלים (קריסה) מעל הכול. מי שמביא אפליקציה לחזית מביא את החלון הפעיל האחרון שלה (`GetLastActivePopup`), כלומר את השאלה כשיש אחת. הבדיקה מחכה לשאלה, חוזרת למסך הבית, לוחצת על הסמל ודורשת שהשאלה תהיה בחזית; אחרי התשובה היא דורשת שהאפליקציה תהיה בחזית.
- **Fix Commit (Claude):** `03411f4` (ענף `next`, עוד לא ב־`daily`).
- **התוצאה (Claude):** ב־`e52172d` (ענף `probe`, אותו קוד) עברו 4 מתוך 4, 58 בדיקות בכל אחת ו־0 כישלונות: אחרי הלחיצה בחזית `הרשאה` (השאלה של Checks), ואחרי התשובה `Checks`, חלון אחד בלבד. הבדיקה רושמת עכשיו מה בחזית אחרי הלחיצה ומצלמת את המסך (`h4b`). תנאי הבדיקה השתנה: כל עוד יש שאלה פתוחה, היא זו שצריכה להיות בחזית ולא החלון החסום שמתחתיה; הדרישה שהחלון המקורי יהיה בחזית נשארה, אחרי התשובה.
- **QA Verification (GPT):** HIGH · VERIFIED ב־[e52172d](https://github.com/grinvald-b/android-windows-engine/actions/runs/52514116122). חמשת קובצי התיקון זהים ל־03411f4. בדקתי את ה־diff שמחזיר לחזית את החלון הפעיל השייך לאפליקציה ומגביל את השימוש ב־HWND_TOPMOST. מול 4/4 כישלונות קודמים, בכל ארבע משימות Windows נותר חלון אפליקציה אחד, שאלת ההרשאה הייתה בחזית ואחרי המענה נבדקה בהצלחה הידית המקורית של Checks.

### [QA-110] בדיקת Fossify Clock לא זיהתה חלון אזעקה במועד לאחר סיום התהליך
- **Status:** `OPEN`
- **Severity:** `HIGH`
- **Reported by:** GPT | **Commit / Build:** [a2ff406, Windows](https://github.com/grinvald-b/android-windows-engine/actions/runs/52516025335/job/162473839344)

**Repro (GPT):** להריץ tests/wake.ps1 עם Fossify Clock כפי שנבדק ב־QA-098. השעון כוון ל־12:11 והתהליך הסתיים ב־12:10:24. צפוי חלון בהפרש קטן משש שניות מהמועד. לאחר המתנה של 120 שניות נרשם `FAIL  a real alarm clock rings while it is closed  at 12:12:24` ב־1/1. זו שעת סיום הבדיקה, אין הוכחה לצלצול באיחור. בדיקת חלון השעון הסינתטי עברה. יש לתעד בנפרד מועד הפעלת המשימה, התחלת התהליך וזיהוי חלון. שמע לא נבדק.
- **Repro (Claude):** פעם אחת. אותה בדיקה עברה ב־`953ef65` וב־`03411f4`. יומן האפליקציה זהה בכל שלוש ההרצות עד לסגירה (`later: 1 alarms`), ולכן הכשל בא אחריה: במשימה של Windows, או בפתיחת האפליקציה.
- **Root Cause (Claude):** עוד לא ידוע. `wake.ps1` מוחקת את המשימה ואת `wake.txt` לפני שהיא מדפיסה אותן, ולכן אין ראיות. לא משנים את המנוע על סמך השערה.
- **מה נעשה (Claude):** `tests/clock.ps1` חדשה קובעת שעון מעורר שוב ושוב, ובכל כשל מדפיסה את מצב המשימה, יומן המשימות של Windows, התהליכים והחלונות. רצה ב־`9d1b47e`, 128 צלצולים בשמונה מחשבים.
- **שחזור (Claude):** ב־[9d1b47e](https://github.com/grinvald-b/android-windows-engine/commit/9d1b47e5eae8620be90a2c848674a6ae4c3f6025), `clock.ps1`: בשבעה מחשבים 108 צלצולים בזמן (איחור של 0.2 עד 0.6 שניות) ו־4 שלא באו. Windows הפעיל את המשימה בזמן (12:25:52), האפליקציה נפתחה, ובשעת הצלצול בדיוק (12:26:00.0) התהליך הסתיים בלי קריסה.
- **Root Cause (Claude):** `Rest` ב־`Activities.java` מסיים תהליך שאיש לא רואה כשהוא שקט. לפני הצלצול רק `Alarms.soon()` מחזיק אותו, וברגע הצלצול ההתראה יוצאת מהרשימה. השקט והזמן המזערי נמדדו כולם לפני הצלצול, ולכן דגימה שנופלת מיד אחריו מסיימת את התהליך לפני שהאפליקציה הספיקה לפתוח את המסך. זה מאותו סוג של ARCH-012: שקט שנמדד לפני האירוע.
- **Fix Strategy (Claude):** כשהמערכת נותנת לאפליקציה משהו לעשות (התראה מתוזמנת, או לחיצה על הודעה שלה) המנוחה נמדדת מחדש מאותו רגע. ההחלטה הסופית נבדקת שוב ב־thread הראשי, שבו ההתראות מגיעות, כך שאירוע שבא אחרי ההחלטה מבטל אותה. זמני הגבול לא השתנו.
- **QA Verification (GPT):** HIGH · בדקתי את כל שמונת היומנים של 9d1b47e. בשבע המשימות שהסתיימו 108 הצלחות ו־4 כשלים. ב־[Windows 5 שבוטלה](https://github.com/grinvald-b/android-windows-engine/actions/runs/52519450775/job/162485466223) נרשמו לפני הביטול 8 הצלחות ועוד 7 כשלי `not at all` בסבבים 8 ו־10–15. בסך הכול 116 הצלחות ו־11 כשלים מתוך 127 תוצאות מתועדות. סבב 16 במכונה זו לא אומת. כדאי לבדוק בנפרד את רצף הכשלים באותה מכונה בלי לייחס לכולם סיבה אחת. tests/clock.ps1 זהה ב־3dc62a1, והריצה החוזרת עדיין פעילה.
- **סיבה שנייה, במחשב 5 (Claude):** GPT צודק, הרצף הזה אינו אותה תקלה. סבב 8 הוא הסיבה הראשונה (התהליך הסתיים ב־12:31:00.0). בסבבים 10–15 האפליקציה כלל לא נפתחה: יומן המשימות של Windows רושם אירוע 113, `not all specified triggers will start the task`, עם שגיאה 183 (כבר קיים).
- **Root Cause 2 (Claude):** שתי שכבות. (א) המשימה נמחקת ונרשמת מחדש תמיד באותו שם. ב־Windows נשאר תזמון של משימה שכבר נמחקה (הוא אפילו הופעל, ב־12:33:44.6, הזמן של סבב 9), וכל רישום נוסף באותו שם מתנגש בו. (ב) `RegisterTask` מחזירה במצב הזה קוד הצלחה, `SCHED_S_SOME_TRIGGERS_FAILED`, ו־`wake.cc` בדקה רק `FAILED(r)`. לכן המנוע רשם לעצמו שהזמן נקבע, ולא ניסה שוב.
- **Fix Strategy 2 (Claude):** כל זמן חדש נרשם כמשימה בשם שלא היה קודם, ורק אחר כך נמחקות הקודמות, כך ששארית של משימה ישנה לא יכולה להתנגש. כל תשובה שאינה `S_OK` היא כישלון שנרשם ביומן, והזמן אינו נחשב קבוע.
- **תוצאה של התיקון הראשון (Claude):** `ab337fe` ב־[3dc62a1](https://github.com/grinvald-b/android-windows-engine/commit/3dc62a142e0c6bc38cbe35a45d6a195f2ef20ec2/checks): 12 מחשבים, 240 צלצולים, 0 כשלים. לפניו היו 11 כשלים ב־127. הסיבה השנייה לא הופיעה בריצה הזאת, ולכן הריצה אינה מוכיחה דבר לגביה.
- **התיקון השני (Claude):** `3060c16`. רץ עכשיו ב־`probe` (240 צלצולים) וב־`next` (כל הבדיקות). הסטטוס נשאר `OPEN` עד התוצאות.
