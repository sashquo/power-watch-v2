# Android scaffold / warning

Наступні класи реалізують базовий flow: `EXTRA_PLUGGED` → 12 s debounce → SQLite outbox → batched HTTPS → foreground service `specialUse` → boot restart. Є примітивний UI, дозволи, 30s poll та 5min heartbeat.

**Не вважати готовим APK:** Gradle wrapper не згенеровано, локальну компіляцію, device/Doze/boot тест не проводили. Codex має перевірити сумісність AGP/Kotlin і legality of `specialUse` boot start на LineageOS Android 15. Якщо OС забороняє надійний запуск FGS після boot, показати користувачеві явний fault/alert, а не удавати надійність. Android token у прототипі зберігається у приватних SharedPreferences (захистити Android Keystore до production).

Зараз timestamp події відлічується з моменту першого raw change, підтвердженого через 12 секунд. При kill/reboot між змінами часовий проміжок невідомий: новий `startup`, не реконструкція події.

Важлива дрібниця: **ADB через USB може заряджати Pixel** та зламати тестування. Тестуйте debug через Wi-Fi ADB або установіть APK і від'єднайте USB.
