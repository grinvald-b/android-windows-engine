# Android Engine for Windows

<div dir="rtl">

מנוע שיריץ אפליקציות אנדרואיד כתהליך רגיל של Windows, בלי מכונה וירטואלית.

## איפה זה עומד

`android-run.exe` מריץ על Windows את הקבצים המקוריים של אנדרואיד 17 (גרסת הקוד הפתוח, AOSP),
ובכללם ART, המכונה שמריצה Java. את הפניות של אנדרואיד ל-Linux הוא מתרגם ל-Windows.

| חלק | מה יש בו |
|---|---|
| אפליקציות אמיתיות | כל אפליקציה בחלון משלה, עם כרטיס המסך, רשת, קול, מיקרופון, וידאו והקלדה בעברית |
| מסך בית | כל האפליקציות, חיפוש, הגדרות כמו בטלפון, מצב כהה, הרשאות, שפה ומידע על כל אפליקציה |
| אפליקציות ל־ARM64 | מתורגמות תוך כדי ריצה לקוד של המחשב, בעזרת Digitalis (קוד פתוח). אנדרואיד עצמו נשאר x86-64 |
| מצלמה | תצוגה מקדימה, תמונה, סרטון וסריקת קודים, דרך המצלמה של Windows |
| מיקום | מהמיקום של Windows, רק אם המשתמש אישר לאפליקציה וגם ב־Windows |
| בידוד | כל אפליקציה בקופסה משלה של Windows (AppContainer), ומחוץ לה תהליך ששואל את המשתמש על כל הרשאה |
| חנות | הקטלוג של F-Droid, ובו גם Aurora Store, ואפליקציות מהאתר הרשמי שלהן (טלגרם, סיגנל, וואטסאפ): חיפוש, התקנה, עדכון, הסרה, ושמירה כקובץ APK |
| דפדפן | WebView (Chromium) עם כרטיסיות, הורדות ומסך מלא |
| הדפסה | למדפסות של Windows, מכל אפליקציה ומהדפדפן, עם חלון ההדפסה של Windows |
| מכשירים חכמים | Shelly, Tasmota ו-WLED ברשת הביתית, בלי ענן |
| חשבון Google | דרך microG, תחליף חופשי לחלק משירותי Google Play |
| התקנה | תוכנת התקנה, ופתיחת קובצי APK ישר מסייר הקבצים |

הבדיקות פותחות עשרות אפליקציות מהחנות, נוגעות במסכים שלהן, בודקות עומס, קריסות, כיבוי פתאומי והתקנות
שנקטעו, ומשתמשות בחלונות כמו אדם. הרשימות נמצאות ב-`tests/*.txt`.

[טבלת התאימות](https://github.com/grinvald-b/android-windows-engine/blob/compat/COMPATIBILITY.md) מראה תוצאה
וסיבה לכל אחת מ־300 אפליקציות, שנבחרו בלי קשר לשאלה אם הן עובדות. "עובדת" פירושו שם שהאפליקציה הותקנה, נפתחה,
הופעלה 20 שניות ונפתחה שוב בלי קריסה, ולא שכל יכולת שלה נבדקה.

### מהירות

אחרי ההתקנה האפליקציה מהודרת ברקע לקוד מכונה. כך זה נמדד במחשב של GitHub, בלי כרטיס מסך (`tests/speed.ps1`):

| מה נמדד | לפני ההידור | אחריו |
|---|---:|---:|
| חישובים במספרים שלמים | 27 ms | 7 ms |
| חישובים בנקודה צפה | 32 ms | 2 ms |
| יצירת עצמים | 18 ms | 3 ms |
| טקסט | 4 ms | 5 ms |
| מפות ומיון | 52 ms | 22 ms |
| קריאות לפונקציות | 45 ms | 2 ms |
| JSON | 8 ms | 5 ms |
| גלילה | 59 תמונות בשנייה | 60 תמונות בשנייה |

### מה לא עובד

- אפליקציות שנבנו רק למעבדי ARM של 32 סיביות. המנוע מסרב להתקין אותן, עם הסבר.
- אפליקציות שמתעקשות על בדיקת המכשיר של Google (Play Integrity). המנוע אינו עוקף אותה. לא כל אפליקציית בנק דורשת אותה, ואת אלה של הבנקים בישראל עוד לא בדקנו כאן, כי הן נמצאות רק ב־Google Play. לאפליקציה שמבקשת טביעת אצבע או קוד, המנוע מציג את החלון של Windows Hello. אתר של בנק אפשר להוסיף מהדפדפן למסך הבית.
- מסך, ספק נתונים או מקלט הודעות שאפליקציה מבקשת להריץ בתהליך נפרד: כאן הם רצים בתהליך הראשי שלה. שירותים בתהליכים נפרדים, כמו ב־Firefox, עובדים.
- הודעות דחיפה (push) לאפליקציה סגורה. שירותי Google רצים כאן בתוך האפליקציה שמשתמשת בהם, ולכן ההודעות מגיעות רק כשהיא פתוחה.
- אפליקציות שנשענות על אפליקציות אחרות של הטלפון: אנשי קשר, יומן, טפטים חיים, ניהול מכשיר ו־VPN. הן נפתחות, ומקבלות תשובה שאין כאן כזאת.
- סרטוני HDR.
- הידור בזמן ריצה (JIT). הקוד של האפליקציה מהודר אחרי ההתקנה, אבל קוד שהיא טוענת או מורידה תוך כדי ריצה נשאר במפרש ואיטי יותר מאשר בטלפון.

### אבטחה ופרטיות

- לאפליקציה אין גישה לקבצים של המשתמש ב־Windows, לנתונים של אפליקציות אחרות, למצלמה ולמיקרופון, אלא אם המשתמש אישר.
  עם זאת, חשבונות Google והנתונים של microG משותפים לכל האפליקציות. לכן כדאי להתקין רק ממקורות מוכרים, ולהתחבר
  עם חשבון Google משני.
- כל התעבורה עוברת דרך Windows, ולכן סינון אינטרנט שמותקן במחשב חל גם על האפליקציות.

## איך זה נבנה

הכול רץ ב-GitHub Actions: הבנייה על Linux והבדיקות על Windows, בכל שינוי בקוד.
תוכנת ההתקנה (`Setup.exe`) נמצאת בעמוד ההרצה של "app", תחת Artifacts בשם Setup. את קובצי אנדרואיד היא מורידה
ישר מ-Google, אחרי שהמשתמש מאשר את התנאים שלהם.

</div>

| Path | What it is |
|---|---|
| `aosp.lock` | The exact AOSP commits (android-17.0.0_r2) |
| `tools/` | Fetch the sources and the pinned compiler; make the Android folder from Google's SDK image |
| `CMakeLists.txt` | Build definition, following Android's own `Android.bp` files |
| `runtime/` | `android-run.exe`: loads Android's programs, answers their Linux system calls, and has the window |
| `framework/` | `engine.jar` and `libengine.so`: the services of a phone's system, inside the app's process |
| `home/`, `browser/`, `devices/`, `files/` | The home screen with settings and store, the browser, smart devices at home, and the files of the phone |
| `store/` | Makes the catalog of the store |
| `setup/` | The installer for Windows |
| `compat/` | Windows layer for the tools compiled from AOSP |
| `patches/` | Small changes to AOSP, applied when it is fetched |
| `tests/` | Tests; the same programs run on Linux and on Windows, and the output must be equal |

License: Apache-2.0. See `NOTICE` for the components.
