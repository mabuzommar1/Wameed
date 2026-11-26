# Wameed Downloads 0.7.7

## إعداد المشروع

1. افتح هذا المجلد في Android Studio.
2. أضف ملف `google-services.json` من مشروع Firebase الخاص بك إلى مجلد `app`، وسجّل التطبيق بمعرّف `app.wameed.downloads`. الملف مستبعد من Git عمدًا.
3. ثبّت Android SDK 36.1 ثم نفّذ `gradlew.bat :app:assembleDebug`.

نسخة التطوير تستخدم توقيع Debug. جهّز توقيع إصدار خاص قبل النشر العام واحتفظ بمفتاحه خارج المستودع.

## الميزات الحالية

- إعلان بانر في الصفحة الرئيسية باستخدام AdMob مع إعادة محاولة تلقائية عند فشل الطلب. بناء Debug يستخدم وحدة Google التجريبية، وبناء Release يستخدم معرّف وميض. اضبط رسائل الخصوصية في AdMob واختبر ظهور الإعلان قبل النشر.
- استخراج مبكر لرابط إنستغرام عند توفر بيانات الجودة، ومهل اتصال أقصر في مرحلة استخراج الرابط.

- تنزيل HTTP متكيف باتصال واحد أو حتى 8 اتصالات حسب حجم الملف وتقدير زمن النقل، مع حفظ الأجزاء والاستئناف عند توفر دعم الخادم.
- زر إيقاف مؤقت واستئناف للتنزيلات الجديدة، وعرض رقم الإصدار في الإعدادات.
- اختيار جودة الفيديو المتوازنة أو أعلى جودة متاحة.
- لوحة مشاركة سفلية بخياري فيديو وصوت.
- إشعارات التنزيل والتحديثات عبر Firebase. يحتاج إرسال تحديث فعلي إلى إعداد Remote Config ورابط إصدار HTTPS.

## التحقق قبل النشر

اختبر المشاركة مباشرة من Instagram وTikTok، وسرعة التنزيل على اتصال مستقر، والاستئناف في الخلفية، ووصول إشعار تحديث فعلي. نجح اختبار تنزيل رابط MP4 مباشر على هاتف Android في الإصدار 0.7.3.

- يتضمن ملف التثبيت محرك yt-dlp الرسمي 2026.10.26 بدل النسخة القديمة 2025.11.12. يُحدَّث المحرك المخزّن عند ترقية التطبيق دون حذف سجل التنزيلات.
- يتحقق التطبيق من بصمة SHA-256 قبل تثبيت المحرك داخليًا، ويحتفظ بالنسخة السابقة إذا لم تكتمل الكتابة.
- تُنظَّف روابط فيديو تيك توك الكاملة من معاملات المشاركة، وتُترك الروابط المختصرة لمحرك التنزيل كي يتبع تحويلاتها.
- أخطاء حل أسماء المواقع المؤقتة تدخل ضمن إعادة المحاولة والاستئناف بدل إظهار رسالة فشل عامة فورًا.

- شارك رابط فيديو مع Wameed Downloads لتظهر نافذة اختيار Audio (MP3) أو Video (MP4) فوق التطبيق الحالي، أو الصقه في Home. تبدأ معالجة الرابط في الخلفية بعد اختيار الصيغة.
- تابع التنزيل في Files. تجد الملفات المكتملة في `Downloads/Wameed`.
- يدعم التطبيق روابط الملفات المباشرة، ويستخدم yt-dlp وFFmpeg لمعالجة روابط صفحات الوسائط. يعتمد نجاح الرابط على الموقع وإتاحة المقطع. الروابط الخاصة أو التي تتطلب تسجيل الدخول قد تفشل.
- تتكيف واجهة التطبيق مع شريطي الحالة والتنقل ولوحة المفاتيح.

افتح المشروع في Android Studio مع Android SDK 36.1 وابنِه من قائمة Build، أو نفّذ `gradlew.bat :app:assembleDebug` من مجلد المشروع مع ضبط Java. يلزم اتصال لتنزيل المكتبات عند أول بناء. يعمل التطبيق على Android 10 أو أحدث.

The Android NDK r27 C++ runtime in `app/src/main/jniLibs` comes from Google's `toolchain/prebuilts/ndk/r27` repository at commit `77eba0d553f8f58557f99fa98f327eb5f46e0c8c`. It supplies the shared library required by the bundled FFmpeg build.

Bundled extractor: [yt-dlp 2026.10.26](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.10.26).
The official `yt-dlp` zipapp is included unchanged; release asset SHA-256:
`e51e69e89489f199530f13d32a4342da3ddb2cf34842f364603a066db05afbf3`.
See the [upstream license](https://github.com/yt-dlp/yt-dlp/blob/2026.10.26/LICENSE) and bundled dependency notices in the zipapp.

Device check: build `:app:assembleDebugAndroidTest`, install the test APK and run
`adb shell am instrument -w -e mode download -e option ORIGINAL -e url HTTPS_URL app.wameed.downloads.test/app.wameed.downloads.DownloadProbe`.
The check uses the production transfer worker, then verifies the published MediaStore file size and playable audio/video metadata.
