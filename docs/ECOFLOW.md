# EcoFlow DELTA 3 Max у Power Watch

Інтеграція збирає телеметрію однієї станції під ідентифікатором `delta-3-max`. За замовчуванням `ECOFLOW_ENABLED=false`. У shadow mode Android Sensor лишається джерелом фактичної історії та сповіщень Power Watch, а EcoFlow має власні дані, події та аналітику.

Для DELTA 3 Max Plus із власним джерелом телеметрії є [окрема інструкція relay](ECOFLOW-RELAY.md).

## Джерела та права

- Worker підписує офіційні EU GET-запити до `api-e.ecoflow.com`. `/iot-open/sign/device/quota/all` отримує доступні квоти станції, `/iot-open/sign/device/list` перевіряє прив’язку SN і доступність, `/iot-open/sign/certification` видає облікові дані брокера. У коді відсутні запити керування станцією. [Офіційний EU Developer Portal](https://developer-eu.ecoflow.com/us/document/generalInfo)
- Окремий collector на Node.js 24 підтримує вихідне TLS-з’єднання з MQTT-брокером EcoFlow на 8883 і підписується на `/open/{certificateAccount}/{sn}/quota` та `/open/{certificateAccount}/{sn}/status`. MQTT-вузол береться з відповіді EcoFlow та перевіряється за доменом і TLS-портом. Collector отримує credentials через внутрішній маршрут Worker і ніколи не отримує AccessKey чи SecretKey. Йому потрібна довгоживуча машина з персистентним диском. Cloudflare Workers підтримує вихідний TCP/TLS, але життя звичайного HTTP-виклику прив’язане до запиту, а Cron і Durable Object alarms мають часову межу. [Cloudflare TCP sockets](https://developers.cloudflare.com/workers/runtime-apis/tcp-sockets/), [обмеження Worker](https://developers.cloudflare.com/workers/platform/limits/#duration)
- REST дає повний контрольний знімок приблизно раз на 15 хвилин, якщо MQTT-квоти надходять. Після двох хвилин без свіжих MQTT-квот Worker може перейти на REST приблизно раз на дві хвилини. Частота перевірки списку пристроїв обмежена однією спробою на п’ять хвилин. HTTP 429 відкладає REST за `Retry-After` або на 10 хвилин. Після відмов Worker collector повторює відправлення зі стабільними ID. MQTT reconnect поновлює credentials і підписки. [Інструкція collector](../server/collector/README.md)
- Worker приймає тільки один налаштований SN. Секрети живуть у Cloudflare Secrets, а окремий токен collector також зберігається у сховищі секретів його хоста. Viewer використовує чинну сесію після pairing. Повні сирі payload доступні оператору з доступом до D1.

## Поля DELTA 3 Max

Модельний розділ **DELTA 3 MAX**, окремий від **DELTA 3 Max Plus**, перелічує 25 квот. Таблиця нижче відтворює їх за змістом. REST і MQTT можуть повертати camelCase або snake_case. Поле у документації є підставою для нормалізації, а версія прошивки, регіон і фактична поява у відповідях потребують перевірки станцією. [EcoFlow Developer Portal](https://developer-eu.ecoflow.com/us/document/generalInfo), [офіційний ресурс документації моделі](https://cdn-fe.ecoflow.com/ef-open-platform/static/js/5986.2a3ea6dd.chunk.js)

| Модельні ключі | Тип і одиниця | Значення / джерело |
| --- | --- | --- |
| `pow_get_ac_in`, `pow_get_pv` | float, W | Вхід AC і вхід PV/автомобіля. REST quota, MQTT quota |
| `pow_get_ac_out`, `pow_get_12v` | float, W | Вихід AC і загальний 12 V DC. REST quota, MQTT quota |
| `pow_get_12v_list.pow_get_12v_item` | масив float, W | Потужність по DC/Anderson портах. Підтримано вкладений і буквальний ключ із крапкою. REST quota, MQTT quota |
| `pow_get_typec1`, `pow_get_typec2`, `pow_get_typec3`, `pow_get_qcusb1`, `pow_get_qcusb2` | float, W | Порти USB-C і USB-A. Наявність другої USB-A квоти слід звірити з портами купленої конфігурації. REST quota, MQTT quota |
| `pow_in_sum_w`, `pow_out_sum_w` | float, W | Сумарний вхід і сумарне навантаження. REST quota, MQTT quota |
| `cms_batt_soc` | float, % | Поточний заряд. REST quota, MQTT quota |
| `cms_chg_dsg_state` | uint, код | 0 — спокій, 1 — розряд, 2 — заряд. REST quota, MQTT quota |
| `cms_dsg_rem_time`, `cms_chg_rem_time` | uint, хв | Оцінки часу до розряду і до заряду. Використовуються у відповідному стані батареї. REST quota, MQTT quota |
| `flow_info_ac_out`, `flow_info_12v` | uint, код | Стан виходів, 4 — вимкнено за документацією. REST quota, MQTT quota |
| `energy_backup_en`, `en_beep`, `xboost_en`, `bypass_out_disable` | boolean | Налаштування резервування, звуку, X-Boost і обмеження bypass. REST quota, MQTT quota |
| `backup_reverse_soc`, `cms_max_chg_soc`, `cms_min_dsg_soc` | uint, % | Резерв, верхня межа заряду і нижня межа розряду. REST quota, MQTT quota |
| `data[].online`, `params.status` | boolean/код | REST device list, MQTT status. 0 — offline, 1 — online |

Для **наявності міської мережі, напруги й частоти AC, знакової потужності батареї, температури, SOH, фактичної місткості, циклів, активного UPS/bypass, режиму роботи, помилок і попереджень** у модельній документації немає відповідної квоти. Є місця для цих даних у нормалізованому контракті. Невідомі ключі архівуються навіть без налаштованого мапінгу. Виробник вказує 2 048 Wh номінально та UPS як характеристику DELTA 3 Max. Це специфікація обладнання. [Характеристики DELTA 3 Max](https://eu.ecoflow.com/products/delta-3-max-series-portable-power-station?variant=51787034526039)

Каталог із точними ключами Viewer, псевдонімами, типами та одиницями доступний у `ECOFLOW_FIELD_CATALOG`. У JSON-мапі `ECOFLOW_FIELD_MAP` оператор може вказати ключ із квоти або JSON Pointer, наприклад `{"battery_temperature_c":{"path":"/verified/path","scale":0.1}}`. Додавати такі правила слід після звірки типу й одиниці. Для `grid_present` потрібні об’єкт із `path`, множини `on` та `off` і окреме `ECOFLOW_AC_IS_GRID=true` після перевірки AC-входу. [Каталог у коді](../server/src/ecoflow-metrics.js)

## Час, стани й історія

Мережа, батарея та доступність — незалежні осі. Мережа має `GRID_ON`, `GRID_OFF`, `GRID_UNKNOWN`. Батарея має `BATTERY_CHARGING`, `BATTERY_DISCHARGING`, `BATTERY_IDLE`, `BATTERY_UNKNOWN`. Станція має `DEVICE_ONLINE`, `DEVICE_OFFLINE`, `DEVICE_UNKNOWN`. Після п’яти хвилин без свіжого сигналу живі показники втрачають актуальність. `0 W` на вході не встановлює стан мережі. Втрату станції трактуємо як невідомий стан мережі.

Зберігаються `observed_at`, `received_at` і `timestamp_basis` в UTC. Поточний адаптер розпізнає мітку MQTT status в Unix ms. REST quota, retained MQTT та квоти MQTT без підтвердженого `observed_at` потрапляють тільки в архів. У записі з `timestamp_basis=received` час прийняття дає порядок доставки. Він не підтверджує свіжість виміру. Адаптер не призначає невідомому полю quota `timestamp` значення часу виміру. До перевірки цього контракту канал official придатний для діагностики. Реальна наявність дозволу Developer API та точна модель потребують окремої перевірки.

Список пристроїв і датований MQTT status можуть підтвердити доступність станції. Після явного offline, у тому числі запізнілого, стан мережі й показники потребують нових вимірів. Кожне поле має власний годинник. Після п’яти хвилин прострочений ключ зникає з `telemetry.fields`. Історичні патчі зберігаються окремо.

Міграція `0009_ecoflow_telemetry.sql` створює окремі таблиці для пристрою, поточного патчу, нормалізованого стану, історії патчів, переходів, сирих payload, діагностики, годинних агрегатів і службових задач. Сира JSON-відповідь REST quota та MQTT-повідомлення, включно з незнайомими полями й масивами, зберігаються 7 днів. Нерозпізнані бінарні MQTT frames зберігаються в base64. Патчі з UTC і джерелом зберігаються 90 днів, переходи 365, діагностика 14, агрегати 730. REST-відповідь до 1 MiB лишається в сирому архіві. Якщо патч MQTT або relay завеликий для проєкції, діагностика містить `raw_only_large_projection`. Поточна проєкція обмежена 256 KiB і віддає пріоритет свіжим полям. Collector тримає MQTT-повідомлення понад 96 KiB у локальному карантині. Для ML можна використовувати патчі, агрегати й ознаки покриття. Для навчання на сирих даних за довший період потрібен запланований експорт до завершення TTL.

## Розрахунки й бюджет

Вік ETA віднімається від залишку за часом відповідного виміру з `quality.metric_times`. `estimated_minutes` може мати дробову частину. Наприклад, за 59 с і без затримки це 59/60 хв. Зміна напрямку батареї, розрив зв’язку або зміна навантаження припиняють дію попереднього ETA. Нуль є допустимим значенням.

Обчислення закритої години охоплює ще по п’ять хвилин із двох боків. Межа становить 4500 точок і 8 МіБ разом з оцінкою накладних витрат. Для одного виміру щосекунди потрібно 4201 точку. `prior_return` дозволяє підтвердити перше повернення у сусідній годині без додавання невідомого часу. За понад 256 епізодів за годину зберігаються перші 256, прапорець `outages_truncated` та загальна енергія. Перевищення обсягу вхідних даних дає `sample_limit`.

Енергія обчислюється інтегруванням сусідніх вимірів у Wh і kWh. Показуються середнє та пікове навантаження й покритий час. Прогалини понад 5 хвилин не заповнюються. Темп падіння SoC у відсоткових пунктах за годину розраховується на підтверджених інтервалах розряду. Потужність і енергія батареї доступні лише за наявності підтвердженого знакового поля.

Оцінка автономності використовує, за наявності, ETA станції, знакову потужність батареї, недавній темп падіння SoC або номінальні Wh з оцінкою ефективності 85% за відсутності вхідної потужності. Прогноз SoC і запас чи дефіцит часу використовують лише підтверджене `GRID_OFF` і свіжий чинний план тієї ж черги. Статистика відключення має межі підтвердженого покриття, час першого повернення ON за наявності та початковий/кінцевий заряд за наявності. Відсутні виміри повертаються як `null`.

Оцінка для однієї станції з середніми 3 KB на сирий пакет, 1 KB на патч з індексами й 8–12 записами D1 на пакет, включно з індексами та обслуговуванням. Підписки, частота й розміри фактичних повідомлень ще невідомі. REST додає приблизно 2,9–21,6 тис. опитувань за 30 днів залежно від MQTT, плюс перевірки доступності.

| Частота MQTT | Пакетів за 30 днів / рік | Приріст без TTL за 30 днів / рік | Робочий обсяг із TTL | Записи D1 за 30 днів |
| --- | ---: | ---: | ---: | ---: |
| 1 пакет / 30 с | 86 тис. / 1,05 млн | 0,35 / 4,2 GB | ≈0,32 GB | 0,7–1,0 млн |
| 1 пакет / 10 с | 259 тис. / 3,15 млн | 1,04 / 12,6 GB | ≈0,96 GB | 2,1–3,1 млн |
| 1 пакет / с | 2,59 млн / 31,5 млн | 10,4 / 126 GB | ≈9,6 GB | 21–31 млн |

За Workers Paid для перших двох сценаріїв додаткова вартість **D1** становить орієнтовно $0/місяць і $0/рік, якщо інші дані в акаунті лишаються у включених 5 GB та 50 млн записів/місяць. За 1 пакета/с сталий обсяг лише цієї інтеграції може додати близько $3,45/місяць, до $41,40 за 12 місяців на сталому обсязі. Окремо оплачуються план Worker і машина collector. Ліміт **однієї** D1 — 500 MB на Free і 10 GB на Paid. На Free вже сценарій 1 пакет/10 с перевищує ліміт розміру. За частої або великої телеметрії потрібно виміряти реальне використання до ввімкнення в основній базі, скоротити TTL або відокремити архів у сховище з відповідною місткістю. [Тарифи Cloudflare D1](https://developers.cloudflare.com/d1/platform/pricing/), [ліміти D1](https://developers.cloudflare.com/d1/platform/limits/)

## Контракти Viewer

Для всіх GET потрібен `Authorization: Bearer <viewer-session>`. Спільна частина відповіді — `{"api_version":1,"mode":"shadow","provider":"official","device_id":"delta-3-max"}`. Для відсутніх даних повертаються `null`, порожній масив або порожній об’єкт відповідно до поля. Відповіді мають `Cache-Control: no-store`.

| GET | Додаткові ключі відповіді |
| --- | --- |
| `/v1/ecoflow/status` | `model`, `configured`, `state`, `diagnostics[]`. `readiness.rest` перевіряє локальну конфігурацію SN та ключів, `readiness.mqtt` додатково перевіряє окремий токен. `model` є назвою профілю. `readiness.model_verified=false` означає відсутність автоматичної перевірки моделі |
| `/v1/ecoflow/telemetry` | `state`, `fields`, `projection_truncated`, `projection_dropped_fields`. Ключі полів є JSON Pointer, значення мають `value, observed_at, received_at, source, timestamp_basis`. Узагальнена проєкція Viewer віддає числові та логічні значення й null, а перевірені масиви є у `state.metrics` |
| `/v1/ecoflow/history` | `from, to, items[], next_cursor`. Елемент має `id, device_id, source, observed_at, received_at, timestamp_basis, online, retained, fields`. Значення в `fields` є патчем одного спостереження |
| `/v1/ecoflow/events` | `from, to, items[], next_cursor`. Елемент має `id, device_id, at, observed_at, kind, before_state, after_state, revision`. `at` — час фіксації переходу Worker |
| `/v1/ecoflow/analytics` | `from, to, resolution, statistics`. Для `hour` додатково повертає `hours[]` закритих UTC годин. Годинний рядок має `from, to, updated_at, statistics`. Відсутній або перевантажений бакет не означає нуль |
| `/v1/ecoflow/autonomy` | `estimate`, `history_truncated`. `estimate` містить `measured_at, soc_pct, load_w, usable_battery_wh, estimated_minutes, estimate_basis, reserve_pct, capacity_basis, recent_soc_pct_per_hour, charging_eta_minutes, planned_restoration_at, required_minutes, projected_soc_pct, margin_minutes, deficit_minutes, surplus_minutes, quality` |

`state` має `observed_at, availability, grid, battery, metrics, quality`. У `quality` є `fresh, metric_times, metric_sources, grid_evidence, battery_evidence, field_mapping_evidence`. Метрики з невідомими або застарілими даними мають `null`. Наприклад, доступний заряд без підтвердженого сигналу мережі дає `{"availability":"DEVICE_ONLINE","grid":"GRID_UNKNOWN","battery":"BATTERY_IDLE","metrics":{"battery_soc_pct":100,"ac_input_w":0,"grid_present":null}}` із рештою ключів стану.

`statistics` має `from, to, samples, energy_wh, energy_kwh, load, input, ac_input, ac_output, discharge, outages`. `load` містить `average_w, peak_w, coverage_seconds`. `input` додає `energy_wh`. `discharge` містить `average_w, charge_w, energy_wh, charge_energy_wh, coverage_seconds, discharging_seconds, charging_seconds, soc_pct_per_hour, soc_coverage_seconds, soc_net_decline_pct`. Елемент `outages` має `start_at, last_off_at, end_at, confirmed_through_at, confirmed_seconds, onset_confirmed, continues_from_before_range, end_reason, grid_returned_at, energy_wh, average_load_w, peak_load_w, load_coverage_seconds, battery_soc_start_pct, battery_soc_end_pct`. Годинне зведення додає `coverage_hours:{available,unavailable}` і з’єднує підтверджені суміжні фрагменти відключень. Якщо рядків забагато для однієї години, її `statistics.status` дорівнює `sample_limit`. [OpenAPI](openapi.json)

`device_id` необов’язковий і приймає `delta-3-max`. `from` і `to` — ISO 8601 UTC з `Z`, типовий інтервал — попередні 24 години. Історія має максимум 90 днів на запит, події — 366 днів, аналітика — 31 день. `history` і `events` сортуються від найновішого, вибірка `[from,to)`, `limit=1..50`, типовий 50. Для наступної сторінки передай `next_cursor` із тими ж межами в URL до отримання `null`. Аналітика до трьох годин використовує виміри, якщо вкладається у ліміт рядків і пам’яті. Годинна відповідь охоплює цілі бакети всередині запиту. HTTP 400 — некоректний діапазон, межа чи курсор, 401 — відсутня/прострочена сесія, 404 — вимкнено або невідомий пристрій, 405 — інший метод, 503 — некоректний мапінг.

## Міграція і заміна джерела

Використовуйте послідовні міграції з `server/migrations`. Перед застосуванням 0010 на заповненій базі зробіть приватну контрольну копію. На окремій відновленій копії з увімкненими зовнішніми ключами заміряйте тривалість і піковий обсяг. 0010 тимчасово дублює історію, сирі пакети та проєкцію. Перевірте кількість записів і контрольні значення до та після, `PRAGMA integrity_check` та `PRAGMA foreign_key_check`. За браку часу чи місця відкладіть оновлення до підготовки окремого плану перенесення. Уже застосовані міграції не повторюйте.

0012 додає прив’язку до джерела й правил без копіювання архіву. Для наявної бази збережіть перевірені параметри першого запуску. Перший авторизований запис relay або перший налаштований запуск official закріплює відбиток постачальника, джерела, `ECOFLOW_AC_IS_GRID` і для official точного рядка `ECOFLOW_FIELD_MAP`. Ротація токена дозволена. За іншого джерела чи правил API повертає HTTP 503 з `ecoflow_scope_mismatch`. Відновіть попередні налаштування або перейдіть на окрему чисту D1 із новими правилами, зберігши попередню для перегляду архіву. Не використовуйте той самий псевдонім для іншої фізичної станції.

Очищення також вилучає ключі поточної проєкції, яким понад 90 днів. За вимкненої інтеграції автоматичне очищення призупинено. Резервні копії мають власний строк зберігання поза цією процедурою.

## Активація після доставки

1. Додати DELTA 3 Max в EcoFlow app під своїм EU акаунтом, підключити до інтернету, зафіксувати SN та версію прошивки. Створити Developer **AccessKey** і **SecretKey** в EU порталі з доступом до свого пристрою.
2. Після окремого погодження релізу застосувати всі відсутні міграції за наведеною вище процедурою до погодженої D1 і завантажити код із `ECOFLOW_ENABLED=false`. Підготувати Cloudflare Secrets `ECOFLOW_ACCESS_KEY`, `ECOFLOW_SECRET_KEY`, `ECOFLOW_SERIAL`, `ECOFLOW_INGEST_TOKEN`. Використати окремий випадковий collector token, наприклад 32 випадкові байти у hex. Передавати значення інтерактивно через `wrangler secret put NAME` для погодженого середовища. За потреби додати `ECOFLOW_FIELD_MAP` після перевірки полів. У repo немає живих credentials.
3. На погодженому хості з Node.js 24 встановити залежності collector через `npm ci`. Налаштувати той самий collector token, SN, HTTPS Worker URL і персистентну папку spool за інструкцією collector. Після дозволеного переведення `ECOFLOW_ENABLED=true` запустити collector під менеджером процесів. Перевірити підпис REST, доступність через список, MQTT TLS, знімок REST і розмір/частоту потоку.
4. З увімкненим Android Sensor записати серію контрольних спостережень власної станції. Перевірити 100% заряду при 0 W AC, розряд із навантаженням, повернення AC, часткові зміни MQTT, втрату інтернету й відновлення. Звірити зафіксовані стани із сенсором і застосунком EcoFlow та перевірити, чи REST повторює старі дані, доки станція недоступна.
5. Активувати мапінг мережі в окремій новій базі тільки якщо raw кадри дали однозначний сигнал у всіх цих сценаріях і AC-вхід станції живиться від міської мережі. Інакше залишити `GRID_UNKNOWN` для EcoFlow. Переглянути D1 storage, rows written і spool за першу добу. При зупинці інтеграції вимкнути прапорець та зупинити collector. Зібрана історія лишається у D1. Автоматичне очищення працює, поки інтеграція активна.

## Локальна перевірка

У `server` запустити `npm test`, `npm run check` і `node scripts/ecoflow-simulate.mjs`. Симулятор створює власну базу в пам’яті, Viewer session і синтетичні сценарії. У `server/collector` запустити `npm ci` та `npm test`. Для Wrangler використати `npx wrangler d1 migrations apply power-watch --local --persist-to <scratch>` і `npx wrangler deploy --dry-run --outdir <scratch-output>`. Для цих кроків EcoFlow і production credentials не потрібні.
