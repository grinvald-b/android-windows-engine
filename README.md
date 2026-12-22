# Android Engine for Windows

<div dir="rtl">

מנוע שיריץ אפליקציות אנדרואיד כתהליך רגיל של Windows, בלי מכונה וירטואלית.
נבנה מאפס מקוד המקור הפתוח של אנדרואיד 17.

## איפה זה עומד

| שלב | מה הוא מוכיח |
|---|---|
| 1. `dexdump.exe` (**עובד**) | קוד של ART נבנה ל-Windows, קורא DEX ו-APK, ועובד עם נתיבים בעברית |
| 2. שכבת התאימות (**התחיל:** זיכרון) | זיכרון, תהליכונים וטיפול בשגיאות דרך Windows |
| 3. `dalvikvm.exe` | הרצת Hello World ב-Java |
| 4. מסגרת אנדרואיד וחלון | אפליקציה ראשונה עם ממשק |
| 5. חנות, שירותי גוגל חלקיים, עיצוב | מוצר לשימוש יומיומי |

המנוע עדיין לא מריץ אפליקציות.

## איך זה נבנה

הכול רץ ב-GitHub Actions: הבנייה על Linux והבדיקות על Windows, בכל שינוי בקוד.
אין צורך להתקין דבר במחשב. התוצר נמצא בעמוד ההרצה תחת Artifacts.

</div>

| Path | What it is |
|---|---|
| `aosp.lock` | The exact AOSP commits (android-17.0.0_r2) |
| `tools/` | Fetch the sources and the pinned compiler |
| `CMakeLists.txt` | Build definition, following Android's own `Android.bp` files |
| `compat/` | Our Windows layer |
| `patches/` | Small changes to AOSP, applied when it is fetched |
| `tests/` | Tests; output is compared with Google's own `dexdump` |

License: Apache-2.0. See `NOTICE` for the components.
