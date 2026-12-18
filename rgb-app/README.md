# סטודיו RGB

אפליקציה אחת שצובעת ביחד את **המחשב, המקלדת, העכבר והלדים**.
בוחרים צבע ואפקט (צבע קבוע, נשימה, קשת, גל צבעים, הבהוב), והכל משתנה יחד, כמו בסרטוני סטאפ.

![תצוגה](screenshot.png)

## איך זה עובד
האפליקציה משתמשת ב-**OpenRGB**, תוכנה חינמית שיודעת לשלוט כמעט בכל המותגים:
Razer, Logitech, Corsair, SteelSeries, HyperX, ASUS, MSI, Gigabyte ועוד.

## התקנה (פעם אחת)
1. הורד והתקן את OpenRGB מהאתר הרשמי: https://openrgb.org
2. פתח את OpenRGB **כמנהל** (קליק ימני ← Run as administrator) ובדוק שהוא מזהה את הציוד שלך.
3. בלשונית **SDK Server** לחץ **Start Server**.
   כדאי לסמן גם *Start at login* ו-*Start Server* בהגדרות, כדי שזה יעבוד לבד בכל הפעלה.
4. סגור את אפליקציות ה-RGB של היצרנים (Synapse, G HUB, iCUE...) כדי שלא יילחמו על הצבעים.

## הפעלה
- **הכי פשוט:** הורד את `RGB-Studio.exe` מהבנייה האוטומטית (GitHub ← Actions ← *Build RGB Studio* ← Artifacts) ולחץ עליו פעמיים.
- **עם Python:** לחץ פעמיים על `RGB Studio.bat`.

החלון נפתח בדפדפן. אם OpenRGB לא פועל, האפליקציה עוברת ל**מצב הדגמה** כדי שתוכל לנסות את הצבעים על המסך,
ואחרי שתפעיל את OpenRGB לחץ **התחבר מחדש**.

האפליקציה זוכרת את הצבע, האפקט והציוד שבחרת.

## למפתחים
```
pip install -r requirements.txt pytest
python -m pytest -q          # בדיקות
python rgb_studio.py --demo  # מצב הדגמה בלי OpenRGB
```
