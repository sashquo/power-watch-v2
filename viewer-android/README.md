# Viewer 1.4.9 (32)

Актуальні [макет v17, взаємодії, збірка та перевірки](../docs/VIEWER_V17.md) і [контракт EcoFlow](../docs/V17_API.md). Потрібні також Node 24 і npm. Далі збережено нотатки попередніх версій.

---

# Viewer 0.9.0

Три екрани за HTML-макетами, без змін Sensor/доставки push. Карта компонентів, поведінка невідомих даних, збірка й ручна перевірка: ../docs/UPDATE_090.md.

# Power Watch Viewer 0.8.0

Android 8+ / Kotlin / Jetpack Compose, target SDK 35. Поточний UI: Зараз, Зміни, Аналітика; settings доступні через шестерню. Редизайн зберігає Repository, приватний кеш, API й notification pipeline. ViewerModel доповнено read-only завантаженням попереднього періоду.

## Карта коду

- ViewerUi.kt — навігація, тема, pull-to-refresh; ExperienceUi.kt / ExperienceLogic.kt — головна, день і аналітика; CockpitUi.kt — налаштування й додаткові метрики.
- CockpitLogic.kt — чисті обчислення координат, підписів, наступної планової межі та наслідку зміни.
- EnergyChart.kt / TimelineView.kt — спільні інтерактивні шкали, вимірювання тексту, ніч/zoom/точні деталі.
- IntelligenceUi.kt — зміни графіка й історія; PlanningUi.kt — точне plan/fact порівняння.
- ViewerModel.kt / Repository.kt / Vault.kt — синхронізація, кеш і сесія.
- PushService.kt / ReminderPlan.kt / LocalReminders.kt — попередня захищена доставка й dedupe, без зміни в 0.6.0.

## Збірка

JDK 17, Android SDK Platform 35 / Build Tools 34.0.0; Gradle Wrapper 8.9 є в проєкті. Вкажи SDK через ANDROID_HOME або локальний local.properties. Для справжніх FCM додай власний app/google-services.json для com.example.powerwatchviewer. Без нього APK збирається, але Firebase не налаштований. Особиста адреса опційно в private-location.properties (street / house); цей файл виключений із source. Перевір group для свого будинку, не вважай конфігураційне значення офіційним підтвердженням.

Команди PowerShell:

    .\gradlew.bat assembleDebug testDebugUnitTest lintDebug
    .\gradlew.bat connectedDebugAndroidTest

APK: app/build/outputs/apk/debug/app-debug.apk. Новий локальний debug key на іншому комп'ютері може не дозволити install поверх виданого APK; не видаляй встановлений застосунок заради цього, якщо потрібне збереження даних. Для власного release використовуй свій збережений signing key.

У CI/емуляторі fixtures мають TEST banner. UpgradeProof060 opt-in (argument upgrade060=prepare/verify) призначений лише для тестового емулятора й даних. Окремі live-proof tests також opt-in: зелений unit/UI результат не доводить live FCM. Дивись ../STATUS.md, ../docs/UPDATE_4.md, ../docs/RUNBOOK_V2.md.

Update 5: відкриті межі й тривалість важливих інтервалів, великі області натискання коротких вікон; docs/UPDATE_5.md містить актуальні перевірки та обмеження.

0.7.0: повний UX редизайн і фактична історія; 36 unit / 44 instrumented / 126 backend PASS, API 35 emulator. Деталі й обмеження — ../docs/REDESIGN_070.md та ../STATUS.md.

0.8.0: DaylightUi/DaylightLogic/GraphicUi — єдина композиція, прострочення, парні графіки та графічні деталі; текст запланованих нагадувань рахується при доставці. Див. ../docs/UPDATE_080.md.
