# משימה פתוחה: חיבור האפליקציה לגוגל דרייב

הקוד כבר באפליקציה (גרסה 1.21 ואילך): קישור תיקיית דרייב לטיול, וסנכרון שמכניס מסמכים, תמונות ועדכוני תוכנית.
**חסר רק רישום האפליקציה אצל גוגל**, בלעדיו ההתחברות נכשלת וההודעה היא "ההתחברות לגוגל לא הצליחה".

## מה צריך לעשות (פעם אחת, ב-https://console.cloud.google.com)

1. **פרויקט:** אפשר להשתמש בפרויקט קיים (למשל אחד מ-"My First Project"), כי יצירת פרויקט חדש נחסמה במגבלת המכסה.
   בוחרים אותו בתפריט הפרויקטים למעלה.
2. **הפעלת Drive API:** https://console.cloud.google.com/apis/library/drive.googleapis.com, ואז **Enable**.
3. **מסך הסכמה (OAuth consent screen):** https://console.cloud.google.com/auth/overview
   - סוג: **External**, מצב: **Testing**.
   - שם האפליקציה: `יומן מסעות`, ובשדות האימייל: האימייל של אוהד.
   - **Audience, Test users:** להוסיף את חשבון הגוגל של אוהד (ובהמשך גם של אשתו).
4. **מזהה OAuth מסוג Android:** https://console.cloud.google.com/auth/clients, ואז **Create client**:
   - Application type: **Android**
   - Package name: `io.github.ohadavraham85.traveljournal`
   - SHA-1 certificate fingerprint: `B1:53:19:AC:34:D1:FE:57:1D:2C:FC:0D:24:8D:A1:1A:94:7D:80:F9`
     (טביעת האצבע של מפתח החתימה של ה-APK, לא סוד.)
5. בסיום: באפליקציה, **הגדרות הטיול**, ואז **"קשר תיקייה"**. גוגל תבקש אישור פעם אחת. כיוון שהאפליקציה במצב Testing,
   תופיע האזהרה "Google hasn't verified this app": לוחצים **Continue**.

אין צורך בשינוי קוד ואין צורך ב-Client ID בתוך האפליקציה: גוגל מזהה אותה לפי שם החבילה וטביעת האצבע.
