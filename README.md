# Android Engine for Windows

<div dir="rtl">

מנוע שיריץ אפליקציות אנדרואיד כתהליך רגיל של Windows, בלי מכונה וירטואלית.

## איפה זה עומד

`android-run.exe` מריץ על Windows את הקבצים המקוריים של אנדרואיד 17 (גרסת הקוד הפתוח, AOSP),
ובכללם ART, המכונה שמריצה Java. את הפניות של אנדרואיד ל-Linux הוא מתרגם ל-Windows.

| חלק | מה יש בו |
|---|---|
| אפליקציות אמיתיות | כל אפליקציה בחלון משלה, עם כרטיס המסך, רשת, קול, מיקרופון, וידאו והקלדה בעברית |
| מסך בית | כל האפליקציות, חיפוש, הגדרות כמו בטלפון, מצב כהה, הרשאות ומידע על כל אפליקציה |
| חנות | הקטלוג של F-Droid: חיפוש, התקנה, עדכון, הסרה, ושמירה כקובץ APK |
| דפדפן | WebView (Chromium) עם כרטיסיות, הורדות ומסך מלא |
| מכשירים חכמים | Shelly, Tasmota ו-WLED ברשת הביתית, בלי ענן |
| חשבון Google | דרך microG, תחליף חופשי לחלק משירותי Google Play |
| התקנה | תוכנת התקנה, ופתיחת קובצי APK ישר מסייר הקבצים |

הבדיקות פותחות עשרות אפליקציות מהחנות, נוגעות במסכים שלהן, בודקות עומס, קריסות, כיבוי פתאומי והתקנות
שנקטעו, ומשתמשות בחלונות כמו אדם. הרשימות נמצאות ב-`tests/*.txt`.

### מה לא עובד

- אפליקציות שנבנו רק למעבדי ARM. המנוע מריץ קוד של x86-64, ומסרב להתקין אותן עם הסבר.
- אפליקציות שדורשות את בדיקת המכשיר של Google (Play Integrity), ובהן אפליקציות של בנקים. המנוע אינו עוקף אותה.
- אפליקציות שמפעילות תהליכים נוספים משלהן, כמו Firefox.
- מצלמה, OpenGL ES 1 וסרטוני HDR.
- הידור בזמן ריצה (JIT): אפליקציות כבדות איטיות יותר מאשר בטלפון.

### אבטחה ופרטיות

- אפליקציות פחות מבודדות זו מזו מאשר בטלפון. כולן רצות בחשבון Windows של המשתמש, והוא ששומר גם על המפתחות
  ועל החשבונות שלהן. לכן כדאי להתקין רק ממקורות מוכרים, ולהתחבר עם חשבון Google משני.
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
| `home/`, `browser/`, `devices/` | The home screen with settings and store, the browser, and smart devices at home |
| `store/` | Makes the catalog of the store |
| `setup/` | The installer for Windows |
| `compat/` | Windows layer for the tools compiled from AOSP |
| `patches/` | Small changes to AOSP, applied when it is fetched |
| `tests/` | Tests; the same programs run on Linux and on Windows, and the output must be equal |

License: Apache-2.0. See `NOTICE` for the components.
