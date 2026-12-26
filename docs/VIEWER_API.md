# Viewer 1.5.0 — підсумок дня на головному

`GET /v1/timeline?date=YYYY-MM-DD&device_id=…&include=home_schedule` додає `home_plan_history` для вибраної у Viewer черги. Звичайні запити до timeline зберігають свій контракт. Усередині `home_plan_history.days` є три київські дати навколо поточної доби. Для кожної дати `initial` і `change` можуть дорівнювати `null`.

- `initial` містить `date_local`, `day_status`, `planned[]` з UTC межами, `fetched_at` і `first_publication_fallback`. Сервер бере останню підтверджену редакцію, збережену до або рівно о 00:00 за Києвом, чи першу підтверджену редакцію після цієї межі.
- `change` містить `kind` (`published`, `shifted`, `duration_changed`), `delta_minutes` і `detected_at`. Перша публікація не має числової різниці. Для зміни часу без зміни тривалості різниця дорівнює нулю. Однакові інтервали після об’єднання не створюють нової зміни.
- Сумарне заплановане відключення береться з `initial`. Сумарний фактичний час і прогалини беруться з виміряних сегментів Sensor. Залишок до кінця дня Viewer обчислює за актуальним `/v1/schedule` і календарними межами Europe/Kyiv.

# EcoFlow DELTA 3 Max

Шість авторизованих маршрутів доступні за серверним прапорцем. [Контракти EcoFlow](ECOFLOW.md#контракти-viewer)

# Backend 0.5.5 — резервне отримання плану

Формат `/v1/schedule`, `/v1/timeline` та історії зберігається. При помилці основного шляху ДТЕК сервер може прийняти повний план на поточну Kyiv-добу від YASNO для перевіреної черги. Поля `source` та `provider` вказують фактичне джерело. Некоректний резерв зберігає попередній кеш зі станом STALE. Умови приймання й обмеження описані в `SCHEDULE_033.md`. Автоматична перевірка поточної відповіді доступна в `server/scripts/check-live-schedule.mjs`.

# Backend 0.5.4 — графік попередньої черги

Авторизований `GET /v1/schedule/archive` відкриває окремий архів для поточної підтвердженої черги. Чергу архіву задає сервер. Параметри `from`, `to`, `limit` (1–50) і `cursor` працюють як у `/v1/changes`. За замовчуванням сервер бере діапазон збережених редакцій до 366 днів. Відповідь містить `group`, `changes` і `next_cursor`.

`GET /v1/schedule/archive?date=YYYY-MM-DD` повертає `group` і `day` з останньою збереженою редакцією на цю дату. У `day` є `status`, `planned` та `fetched_at`. Якщо запису немає, `day` дорівнює `null`. Архів має окремий кеш у Viewer і не входить у чинний графік, порівняння з Sensor чи планування сповіщень. Для інших вибраних черг сервер повертає 404.

# Backend 0.5.3 — архів графіка за чергою

`GET /v1/schedule/revisions`, `/v1/timeline` і `/v1/analytics` читають архів підтвердженої або вибраної черги. Коли її плану на дату немає, `planned_outage_minutes` має значення `null`, а фактичні вимірювання доступні як раніше. Статус Sensor у `/v1/summary` перевіряється за тими самими правилами, що й у `/v1/status`.

# Backend 0.5.2 — actual notification body

ON/OFF notification body now includes a concise confirmed next-plan boundary, or explicit unknown time. No Android API/capability change; Viewer 0.5.1 consumes the same title/body fields. Contract: NOTIFICATIONS_052.md.

# API 0.5.1 / Update 3

GET /v1/status додає nullable sensor_schedule_group; effective_state — UNKNOWN для застарілого/майбутнього/conflicting observation. Факти й прогнозовані повідомлення регулює NOTIFICATIONS_051.md. Planned FCM data містить category/group/start_utc/end_utc/kind для тієї самої перевірки в локальному pipeline. Маршрути, сесії та історія 0.5 збережені.

# API 0.5.0 доповнення

Авторизовані GET /v1/changes, /v1/changes/{id}, /v1/schedule/stability, /v1/energy; integer schedule_threshold_minutes у preferences. Scope — власна сесія й вибрана група; внутрішні transport flags не повертаються. Контракт, nullable поля, paging і помилки — ENERGY_INTELLIGENCE_050.md / openapi.json. Базова архітектура та маршрути нижче збережені.

# Viewer API v1 — контракт 0.4.0

Див. VIEWER_040.md та openapi.json. Additive actual_on_minutes у timeline/summary/analytics; nullable last_confirmed_restoration_at у status; optional local_reminders capability у push-token registration. Спільна local/cloud reminder identity, notification+data для системного фонового показу actual/test. Sensor API та 7 міграцій без змін. Нижче — історичні контракти.

# Viewer API v1 — backend 0.3.3, Viewer 0.3.2 сумісний

Джерело індивідуальних планів ДТЕК: SCHEDULE_033.md. Формат існуючих endpoint-ів збережено; `source` у днях, слотах і редакціях також має значення `DTEK`. `provider` називає фактичне джерело. Точний будинок визначається лише перевіреним зіставленням, його адреса не зберігається в D1. Sensor API без змін.

# Viewer API v1 — контракт 0.3.2

Див. VIEWER_032.md та openapi.json: comparison, plan_basis, checked/changed/source timestamps. Збережений план можна порівнювати з фактом; schedule_verified окремо керує актуальністю. Sensor API сумісний.

# Viewer API v1 — контракт 0.3.1

Останні зміни: VIEWER_031.md і openapi.json. Додано лише власний POST /v1/viewer/test-push; контракти Sensor і наявні Viewer endpoint-и сумісні.

# Viewer API v1 — реалізований контракт 0.3.0

Актуальні доповнення: `VIEWER_030.md` та `openapi.json` — per-Viewer location/address lookup, ізоляція черг/редакцій, power_on/power_off preferences. Контракт Sensor не змінено. Старі endpoint-и сумісні; для сесій з іншою чергою schedule/status/timeline/analytics/revisions використовують її вибір. Дефолтна черга 37.1 перевірена приватно, автоматичний provider увімкнено 2026-10-12. Звернення до адресного provider не зберігає адресу у D1.

## Актуальний контракт 0.2.0 — 2026-10-08

Контракт реалізовано в `server/src/`; машинна схема — `docs/openapi.json`. Старий partial-контракт нижче збережено як історію handoff.

- HTTPS обов’язковий. DEVICE_TOKEN має право ingest і старі діагностичні reads; ADMIN_TOKEN — одноразові коди й ручний імпорт. Новий Viewer отримує випадковий токен сесії через pairing. Legacy VIEWER_TOKEN вимкнений за замовчуванням. Прототипний спільний ключ не вбудовано в APK.
- `POST /v1/admin/pairing-code`: лише ADMIN_TOKEN → `{code,expires_at}`; 10 хв, один раз. `POST /v1/viewer/pair`: `{code,installation_id:UUIDv4}` → 201 `{token,expires_at,api_version:1}`. Сесія 90 днів; старі сесії того самого installation_id відкликаються. Коди й сесії зберігаються в D1 як SHA-256 hashes.
- `GET /v1/status`: effective_state стає UNKNOWN після 15 хв без нової observation; last_known_state не губиться. Також last_transition_at і battery_percent. Отримання старого batch не робить датчик онлайн.
- `GET /v1/events?limit=1..100&cursor=`: `{api_version,events,next_cursor}`. Cursor opaque, стабільний порядок `(observed_at,event_id)`; наступний cursor передавати URL-encoded. Viewer не може POST events.
- `GET /v1/timeline?date=YYYY-MM-DD&device_id=`: ISO UTC межі місцевого дня, segments `{start,end,state,confidence}`, planned slots окремо, schedule_state/day_status/revision, schedule_fetched_at/measured_until, метрики. Date за замовчуванням сьогодні в Києві; device_id за замовчуванням перший відомий датчик. Інші датчики не змішуються в тривалість.
- `GET /v1/summary` має метрики timeline і сумісні поля devices/schedule_fresh. `actual_outage_minutes` тепер розраховується, а не завжди null. Null означає відсутність виміряних інтервалів; 0 — виміряні інтервали без OFF.
- `GET /v1/analytics?from=&to=&device_id=`: включні локальні дати, максимум 31 день; days і totals. Count і longest у totals з’єднують безперервні спостережені інтервали через опівніч; UNKNOWN їх розділяє. Порівняння з планом повертається лише для чинних або історичних підтверджених планів.
- `GET /v1/schedule`: остання відповідь джерела, окремі ingestion state/day status. FRESH не робить WaitingForSchedule/EmergencyShutdowns придатними для точного reminder. Provider failure одразу дає STALE; порожній slots не доводить наявність світла.
- `GET /v1/schedule/revisions?limit=&cursor=`: id/content_hash/fetched_at/source/days і next_cursor. `id` позначає появу редакції, `content_hash` — її вміст. Послідовність A→B→A має три різні id; незмінний повторний poll A нової редакції не створює. Повні snapshots зберігаються в приватній D1 для історичних порівнянь; адресних полів немає.
- `GET /v1/viewer/preferences`: preferences/expires_at/push_registered/fcm_configured. `PATCH` приймає лише bool поля power/planned_start/planned_end/schedule/sensor. Довільні recipients не приймаються.
- `POST /v1/viewer/push-token`: `{token}`; `DELETE` очищає реєстрацію. Один registration token не ділиться між сесіями. `DELETE /v1/viewer/session` відкликає поточну сесію. Це права per-install viewer, а не DEVICE_TOKEN.
- `POST /v1/admin/schedule`: приватний verified manual import, MANUAL provenance; див. RUNBOOK_V2.md.

### Вимірювання тривалості

ISO timestamps сортуються за часом. Інтервал між сусідніми observation не довший 15 хв рахується відомим, коли стан збігається або наступна подія — підтверджений transition. Startup, суперечливі timestamps, непідтверджена зміна heartbeat чи довший розрив роблять проміжок UNKNOWN. Останній хвіст після observation ще не виміряний, навіть якщо live status не stale. Це обережна інтерполяція між даними датчика (`confidence=inferred`), а не доказ кожної секунди роботи електромережі.

Дні обрізаються UTC-границями `Europe/Kyiv`, включно з 23/25-годинними днями. UNKNOWN та майбутня частина дня виключені з actual duration. Кількість — кількість безперервних спостережених OFF-інтервалів; при розривах неможливо довести кількість фізичних відключень. Планові overlaps об’єднуються, щоб уникнути подвійного рахунку. Ручні UTC-інтервали однозначні; неоднозначний repeated wall time YASNO відхиляється.

### Cache та помилки

Timeline/summary мають ETag, підтримують If-None-Match/304 і private revalidation. GET порівнює weak/strong tags за вмістом, приймає список validators і `*` після успішної авторизації: це зберігає revalidation після компресії на Cloudflare edge ([RFC 9110 §13.1.2](https://www.rfc-editor.org/rfc/rfc9110.html#name-if-none-match)). Інші відповіді no-store для HTTP-проксі. Viewer окремо зберігає максимум 100 приватних cache snapshots, прив’язаних до server/session, і позначає offline/last sync; cached power з часом стає UNKNOWN, графік — STALE. Backup і device transfer вимкнені для приватних даних.

401 — відсутні/недійсні/відкликані credentials; 429 — persistent auth rate limit; 400 — некоректний JSON/HTTPS; 413 — ingest >64KB; 422 — невірні поля/дата/діапазон; 500 — безпечний generic internal_error. Viewer mutation body обмежене 8KB. Помилки не повертають токен чи service-account key. При non-2xx Android не видаляє Sensor outbox; ack потрібен із точною кількістю accepted.

FCM/Telegram транспорта допускають повтор після невідомого результату запиту. Server queue/event IDs і клієнтська дедуплікація зменшують повтори; exactly-once доставка не гарантується. При зміні редакції reminders скасовуються; tentative/stale/emergency source не надсилає точних reminders. Live FCM вимагає власної Firebase-конфігурації та окремої перевірки.

## Історичний handoff — наведені нижче TODO замінені контрактом 0.2.0 вище

Authorization: `Authorization: Bearer <VIEWER_TOKEN>` (prototype read-only shared credential; replace with per-device pairing/token before deployment beyond personal use). `DEVICE_TOKEN` continues to authorize legacy sensor endpoint; separate it in production.

- `GET /v1/status`: existing server contract. Returns `devices` and `schedule` status. UNKNOWN is not OFF.
- `GET /v1/events?limit=50`: existing recent raw events. Paginate by cursor in next iteration, do not download all records forever.
- `GET /v1/schedule`: newly implemented. `{state: FRESH|STALE|UNAVAILABLE,timezone:'Europe/Kyiv',fetched_at?,source_updated_at?,days:[{date_local,status,source}],slots:[{id,date_local,start_utc,end_utc,status,source}]}`. State FRESH only refers to ingestion freshness; inspect day status before reminding. Dates are only available where source data exists. Need server pagination/date filtering later.
- `GET /v1/summary`: newly implemented. `{date_local,timezone,schedule_fresh,planned_outage_minutes,actual_outage_minutes:null,devices:[...]}`. **actual_outage_minutes is deliberately null until robust window/gap handling is implemented.** Today planned minutes are preliminary. Do not display as authoritative without day status check.

### Required next API work (старий список handoff)
- `GET /v1/timeline?date=YYYY-MM-DD` with derived segments `{start,end,state:POWER_ON|POWER_OFF|UNKNOWN,confidence:observed|inferred}` and separately planned intervals. For overnight spans, time intervals must be clipped to local day; handle DST days with 23/25 hours.
- `GET /v1/analytics?from=&to=` computed on server from actual transition history; UNKNOWN must not count as outage.
- `GET /v1/schedule/revisions` for each changed source response; avoid storing private address.
- `POST /v1/viewer/pair`, `POST /v1/viewer/push-token`, `DELETE /v1/viewer/push-token`, `PATCH /v1/viewer/preferences`. Per-install authenticated session, not DEVICE_TOKEN; validate timezone and inputs; rate-limit; no arbitrary recipients.
- Secure service-to-FCM HTTP v1 integration, retries, revocations, receipts/logging without leaking push tokens.
- Stable versioned response schemas, pagination, ETags/cache policy and OpenAPI spec, including 401/429/5xx examples.
