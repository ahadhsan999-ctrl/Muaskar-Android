# معسكر التركيز — نسخة الأندرويد (الإصدار الرابع — القفل الفولاذي والتصميم الجديد)

## أبرز التطويرات في الإصدار الرابع (v2.0.0)
1. **ثبات فولاذي بعد إعادة التشغيل (`Direct Boot` + `BOOT_COUNT`):**
   - `FocusLockService` و `FocusAccessibilityService` و `BootReceiver` أصبحت جميعها `directBootAware="true"`.
   - حفظ الجلسة بكتابة فورية متزامنة (`commit()`) داخل `Device-Protected Storage`.
   - تتبّع `BOOT_COUNT` مع `elapsedRealtime()` لمقاومة تغيير الساعة أو التاريخ للأمام أو للخلف أثناء الجلسة وحتى أثناء إغلاق الجهاز وإعادة تشغيله.
   - `AlarmManager` متكرر كل 45 ثانية (`setExactAndAllowWhileIdle` إن كان متاحاً، أو `setAndAllowWhileIdle`) يعيد تشغيل القفل تلقائياً إذا قتله النظام.
   - زر **التشغيل التلقائي (OEM Autostart)** داخل تبويب الإنجازات لأجهزة Xiaomi / Oppo / Realme / OnePlus / Vivo / Huawei / Samsung.
   - استدعاء `ServiceCompat.startForeground()` فوراً عند أي تشغيل في الخلفية لمنع أخطاء Android 12–15 (`ForegroundServiceDidNotStartInTimeException`).
   - رفض استبدال جلسة صارمة نشطة بأي أمر `ACTION_START` مكرر.
2. **حماية فورية بلا أي ثغرات:**
   - كاش في الذاكرة لـ `FocusAccessibilityService` (صفر تأخير قراءة JSON لكل إطار).
   - اكتشاف لوحات المفاتيح المفعّلة ديناميكياً (`InputMethodManager`) حتى لا تُحظر أي لوحة مفاتيح عربية.
   - حظر تقسيم الشاشة، النوافذ العائمة، `Recents`، `PIP`، `AppInfo`، وإعدادات النظام ومديري التثبيت ومتجر Play.
   - درع شاشة كامل يغطي الشاشة من الحافة للحافة حتى منطقة النوتش (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`).
   - اهتزاز تحذيري مزدوج عند محاولة التحايل أو فتح الإعدادات.
3. **تصميم عصري جديد بالكامل + طريقة جديدة وممتعة لتحديد المدة:**
   - **حلقة دائرية تفاعلية (`FocusTimerDialView`)**: اسحب الحلقة بيدك لاختيار المدة (مع اهتزاز خفيف كل 5 دقائق)، وتعرض وقت الانتهاء المباشر (**`ينتهي ...`**).
   - زرا **`+5` / `-5`** دائريان بجانب الحلقة + أزرار سريعة أنيقة (**15د، 25د، 45د، ساعة، ساعة ونص، ساعتين، 3 ساعات**).
   - زر **«ساعات ودقائق مخصصة»** يفتح عجلات اختيار (`NumberPicker`) من 0 إلى 12 ساعة مع معاينة وقت الانتهاء فوراً.
   - نفس الحلقة تتحول إلى **عدّاد حيّ مضيء** أثناء الجلسة النشطة.
   - شريط تنقّل سفلي بتصميم Dock حديث وألوان أعمق (داكن/فاتح) وخريطة نشاط 30 يوم بزوايا ناعمة.

## بناء ملف الـ APK
- **عبر GitHub Actions (بدون Android Studio):** انسخ `android/github-workflow-build-apk.yml` إلى `.github/workflows/build-android.yml` وشغّله لتحصل على APK جاهز.
- **عبر Android Studio:** افتح مجلد `android` واضغط **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
