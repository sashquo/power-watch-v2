# Розгортання (після validation)

Для поточної версії 0.2.0 див. `docs/RUNBOOK_V2.md`: Wrapper, обидва APK, D1 migrations 0001–0005, ADMIN_TOKEN, pairing, Firebase/FCM і ручний імпорт. Наступні абзаци — старий handoff і не замінюють актуальний runbook.

## Cloudflare

1. `cd server && npm install && npm test`
2. Cloudflare account; `npx wrangler login`.
3. `npx wrangler d1 create power-watch` → вставити ID в `wrangler.toml` замість `REPLACE_ME`.
4. `npx wrangler d1 migrations apply power-watch --remote`
5. `npx wrangler secret put DEVICE_TOKEN` — випадковий >=32 байтів токен.
6. `npx wrangler secret put TELEGRAM_BOT_TOKEN` — власний bot від BotFather.
7. `npx wrangler secret put TELEGRAM_CHAT_ID` — приватний `chat_id` після `getUpdates` (не публікувати).
8. Після перевірки групи: `YASNO_REGION_ID`, `YASNO_DSO_ID`, `YASNO_GROUP` в `wrangler.toml` (не адресу).
9. `npx wrangler deploy`, перевірити `GET /health` і `GET /v1/status` із Bearer.

За замовчуванням графіки **вимкнені**, поки немає правильних параметрів YASNO. D1 migration спочатку локально: `npx wrangler d1 migrations apply power-watch --local`.

## Android

- Android Studio: імпортувати `android/`, згенерувати Gradle wrapper / синхронізувати Gradle; версії перевірити на машині Codex.
- Через UI додати Worker HTTPS URL та Bearer token. Застосунок не повинен автоматично стартувати без налаштування.
- Надати notification permission; дозволити виконання без battery optimization де це дозволено; перевірити режим енергозбереження LineageOS.
- Вмикати вручну, після чого чекати системне повідомлення «Power Watch» як доказ роботи foreground service.
- Уникайте зношених/роздутих акумуляторів: Pixel 3 працює 24/7, слід контролювати температуру, особливо під час зарядки.
- Для швидких live alert необхідні mobile data / router powered from UPS. Без цього повідомлення можуть прийти лише після повернення інтернету, а schedule reminders від backend залишаться працювати.

## Статус стартового коду

Backend: створено реалізацію і unit тести; потрібні локальне D1/Cloudflare smoke/integration тестування та security review. Android: scaffold і monitoring flow підготовані, **APK не зібрано і на пристрої не перевірено**.
