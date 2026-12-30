# Архів · Viewer 0.3.0 — контракт змін

Sensor API й Android Sensor не змінюються. План ДТЕК Київські електромережі отримується через публічний YASNO; джерело в UI позначається явно. Адреса залишається на телефоні, сервер зберігає тільки чергу Viewer-сесії.

- GET /v1/viewer/location → {group,provider,region_id,dso_id}; PATCH {group} змінює тільки власну сесію, приймає лише чергу наявного provider payload; 422 invalid_group, 503 provider_unavailable. Кеш timeline/revisions прив'язується до черги.
- POST /v1/viewer/address-lookup: {kind:"streets",query} або {kind:"houses",street_id,query} → {items:[{id,value}]}; {kind:"resolve",street_id,house_id} → {group}. Київ / ДТЕК КЕМ, bounded input, fixed upstream origin, без збереження адреси/логування запиту. Provider errors → 503; malformed input → 422.
- GET schedule/timeline/analytics/revisions використовують чергу сесії (або перевірену default-чергу сервера). Дані Sensor не змінюються. Вибір адреси не є вибором фізичного датчика.
- Cron отримує весь provider payload раз на 15 хв; незмінний poll не створює нової редакції. Невдалий poll негайно робить плани застарілими. Нагадування й зміни редакцій адресуються тільки сесіям відповідної черги.
- Фактичні push: power_on/power_off preferences додатково до сумісного power; випадковий короткий текст вибирається один раз при атомарній постановці справжнього transition у чергу. Retry використовує той самий текст/event_id; startup/heartbeat/UNKNOWN не генерують outage push.

Firebase-конфігурація необхідна для live FCM, її відсутність не приховується. Жодної прогнозної екстраполяції за межі опублікованих днів.
