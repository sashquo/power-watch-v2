> Архів першої постановки. Для поточної розробки спочатку звір [стан інсталяції](STATUS.md), [інструкції](AGENTS.md), [контракт Viewer](docs/V17_API.md) та [порядок оновлення](docs/DEPLOY.md). Згадки про початкові версії та старі екрани нижче збережено для історії.

# Завдання для Codex: довести Power Watch до робочого стану

Ти senior Android + Cloudflare engineer. У цьому репозиторії вже є специфікація, архітектура, стартовий backend і Android scaffold. **Не переписуй все без причини.** Спершу прочитай `README.md` та всі `docs/*.md`, зроби аудит, запусти тести, виправ помилки, реалізуй відсутнє.

## Відомі факти

- Датчик: Google Pixel 3, LineageOS, Android 15, dedicated always-on device.
- Локація: Київ, Україна; перевірка конкретного будинку через офіційний ДТЕК в браузері користувача. Адресу отримай приватно при налаштуванні, не додавай її в Git чи телеметрію. **Група наразі НЕ ВСТАНОВЛЕНА.**
- Зовнішнє живлення від контрольованої розетки є фактичним індикатором. Зарядна напруга/відсоток батареї не є індикатором.
- Ціль: Telegram зараз, Garmin/інша mobile app згодом.

## Послідовність (не перескакуй етапи)

1. **Проведи source validation** для https://www.dtek-kem.com.ua/ua/shutdowns і YASNO, включно з вибором черги по будинку й правдивим станом API, не обходь CAPTCHAs/контроль доступу. Якщо YASNO блокує доступ, залиш provider abstraction + ручний імпорт, не роби фальшивих графіків.
2. **Запусти backend unit tests**, доповни їх integration tests з мокнутими `fetch`, D1 і Telegram. Перевір schema/migrations, ідемпотентність, cron, timezone/DST, переконфігурацію графіків, stale/unknown.
3. **Android**: доведи до компільованого APK для targetSdk 35; налаштуй Gradle Wrapper, Android Studio, дозволи, boot behavior. Перевір, чи `specialUse` FGS легітимний на цій збірці LineageOS; не використовуй безпідставно `dataSync` FGS 24/7. Перевір убитий процес, Android 15 Doze, reboot, screen off, air mode. Забезпеч локальну durable outbox і retry з backoff; за потреби перенеси DB/network зі main thread. Додай UI діагностики й налаштувань.
4. **End-to-end**: вручну відключити/повернути зарядний блок, перевірити debounce, датування, події, Telegram, повну відсутність інтернету, reboot без живлення, відновлення. Не плутай тест `adb` USB із тестом реальної розетки.
5. **Schedule + alert logic**: 30-хв попередження ON/OFF, скасування старих нагадувань при зміні графіка, status EmergencyShutdowns, provider errors/staleness, часовий пояс Київ, time drift. Усякі *історичні* offline події не повинні викликати тривожний спам.
6. **Безпека**: перевести зберігання Android bearer-token на Android Keystore / encrypted preferences, не логувати секрети; забезпечити HTTPS, limit auth requests, приватність address, мінімальні права.
7. **Документація**: конкретні команди `wrangler`, як додати Telegram bot/chat ID, підключити Pixel, встановити APK, перевірити кожний критерій; що пройдено/що не перевірено.

## Критерії завершення

- Версії Gradle/AGP/Kotlin звірені та збираються.
- `npm test` і Android unit/instrumented тести зелені.
- Вручну доведено alert реальної зміни живлення на Pixel 3 з вимкненим екраном.
- У додатку видно active/status/last sent/queue/error; після втрати мережі доставка відновлюється **без втрати подій**.
- Сервер уміє показати `UNKNOWN` при втраті heartbeat, не видаючи це за відключення.
- Графік прив'язаний до підтвердженої групи адреси, а за відсутності достовірних даних показує `SCHEDULE_UNAVAILABLE`.
- Є факт про стороннє API: це **не документований договір**, необхідний fallback.
- Підготуй короткий changelog, інструкцію деплою й APK; не заявляй, що щось тестував на Pixel, якщо не тестував.

## Припущення/відкриті моменти

- Тип інтернету на Pixel невідомий, необхідно з'ясувати, чи переживає відключення (SIM/4G або UPS для Wi-Fi).
- Наскільки саме адреса відповідає YASNO підгрупі треба перевірити вручну.
- Налаштування часу попереджень 30 хв у MVP, згодом configurable.

## V2 addendum (2026-10-08): viewer app, primary UI
- Project now includes **two distinct Android apps**: `android/` Pixel sensor, `viewer-android/` Kotlin Compose viewer, plus `server/` Worker + D1.
- READ `docs/DASHBOARD_SPEC.md` and `docs/VIEWER_API.md` FIRST for viewer architecture/feature requirements. Visual dashboard and FCM are now primary; Telegram remains fallback.
- Worker newly has read-only `VIEWER_TOKEN` authorization and GET `/v1/schedule`, `/v1/summary`. Set `VIEWER_TOKEN` separately from `DEVICE_TOKEN` using Wrangler secret management. Test endpoints and denial of viewer POST. Do not release prototype shared viewer token publicly; implement device-pairing sessions.
- Viewer shell exists, is UI-only, not compiled, no FCM or live API yet. Full screen design, exact duration analytics, timeline, push, secure pairing, offline cache and real-device tests are TODO.
- Do not claim completion of Android viewer, FCM, exact schedule group or 7-day prediction without verified data.
