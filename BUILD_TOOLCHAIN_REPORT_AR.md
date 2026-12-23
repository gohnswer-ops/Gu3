# تقرير إعادة بناء Gradle — Ghost Caffee 7.7.6

## منظومة البناء النهائية في هذه الحزمة

| العنصر | القيمة |
|---|---|
| Gradle | 9.9.4 |
| Android Gradle Plugin | 9.6.0 |
| Kotlin Gradle Plugin | 2.5.0 افتراضياً عبر AGP Built-in Kotlin |
| JDK | 17 |
| compileSdk | 35 |
| targetSdk | 35 |
| minSdk | 24 |
| Java/Kotlin target | 11 |

## سبب اختيار البنية

تم تثبيت AGP 9.6.0، وهو يتطلب Gradle 9.9.3 على الأقل ويعمل على JDK 17. اختير Gradle 9.9.4، وهو إصدار تصحيحي أحدث ضمن السلسلة نفسها. يوفر AGP 9.6 Kotlin المدمج افتراضياً بإصدار KGP 2.5.0؛ لذلك لا توجد إضافة Kotlin Android مستقلة ولا إضافة Compose Compiler.

أزيل غلاف Compose غير الضروري من `MainActivity.kt`: التطبيق يعرض واجهته الفعلية في WebView، وكان Compose مجرد طبقة خارجية تعرض WebView نفسه دون تنفيذ شاشات Compose أصلية. إزالة هذه الطبقة تلغي اعتماديات Compose ومكوّنات plugin الإضافية، وتُبقي واجهة الويب والوظائف الأصلية الموجودة.

## الملفات التي أعيد بناؤها

- `settings.gradle`: مستودعات plugins والاعتماديات وتحديد وحدة `:app`.
- `build.gradle`: تعريف إصدار AGP الوحيد.
- `gradle.properties`: خصائص AndroidX وKotlin المدمج وإعدادات ذاكرة محافظة.
- `gradle/wrapper/gradle-wrapper.properties`: تثبيت Gradle 9.9.4 مع SHA-256 الرسمي.
- `app/build.gradle`: تطبيق Android واحد، وSDK/IDs/إصدارات واضحة، واعتماديتان فقط من AndroidX.
- `MainActivity.kt`: إزالة Compose فقط والعودة إلى عرض WebView مباشرة؛ لم يُعد إدخال الاهتزازات.

## حدود التحقق

نجحت الفحوصات الساكنة للملفات والموارد وXML وJSON وJavaScript وسلامة ZIP وثبات قواعد Firebase. لم يُنفذ `assembleDebug` فعلياً لأن بيئة الإعداد لا تحتوي Gradle أو Android SDK ولا تسمح بتنزيلهما. لا يُدّعى نجاح بناء APK قبل نتيجة ZipToApk.
