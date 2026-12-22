# Android Engine for Windows

<div dir="rtl">

מנוע שיריץ אפליקציות אנדרואיד כתהליך רגיל של Windows, בלי מכונה וירטואלית.

## איפה זה עומד

`android-run.exe` מריץ על Windows את הקבצים המקוריים של אנדרואיד 17 (גרסת הקוד הפתוח, AOSP),
ובכללם ART, המכונה שמריצה Java. את הפניות של אנדרואיד ל-Linux הוא מתרגם ל-Windows.

| שלב | מה הוא מוכיח |
|---|---|
| 1. `dexdump.exe` (**עובד**) | קוד של ART נבנה ל-Windows, קורא DEX ו-APK, ועובד עם נתיבים בעברית |
| 2. טוען ושכבת תרגום (**עובד**) | תוכניות אנדרואיד רצות: זיכרון, תהליכונים, קבצים, שגיאות |
| 3. Java (**עובד במפרש**) | Hello World, ומבחני עומס לתהליכונים, לניקוי זיכרון ולהצפנה |
| 4. מסגרת אנדרואיד וחלון | אפליקציה ראשונה עם ממשק |
| 5. חנות, שירותי גוגל חלקיים, עיצוב | מוצר לשימוש יומיומי |

**המנוע עדיין לא מריץ אפליקציות.** עוד חסרים: הידור בזמן ריצה (JIT), רשת, ריבוי תהליכים וממשק גרפי.

## איך זה נבנה

הכול רץ ב-GitHub Actions: הבנייה על Linux והבדיקות על Windows, בכל שינוי בקוד.
אין צורך להתקין דבר במחשב. התוצר נמצא בעמוד ההרצה תחת Artifacts.

</div>

| Path | What it is |
|---|---|
| `aosp.lock` | The exact AOSP commits (android-17.0.0_r2) |
| `tools/` | Fetch the sources and the pinned compiler; make the Android folder from Google's SDK image |
| `CMakeLists.txt` | Build definition, following Android's own `Android.bp` files |
| `runtime/` | `android-run.exe`: loads Android's programs and answers their Linux system calls |
| `compat/` | Windows layer for the tools compiled from AOSP |
| `patches/` | Small changes to AOSP, applied when it is fetched |
| `tests/` | Tests; the same programs run on Linux and on Windows, and the output must be equal |

License: Apache-2.0. See `NOTICE` for the components.
