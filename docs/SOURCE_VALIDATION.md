# Перевірка джерела графіка

1. Приватно звір точний будинок і потрібну секцію у формах ДТЕК та YASNO. Звір ідентифікатор групи й дату публікації. Сусідній будинок або разовий збіг часу не підтверджує прив’язки. Адресу й службові відповіді з персональними даними не публікуй.
2. Зістав результат із `YASNO_GROUP` в активній конфігурації. `SCHEDULE_ARCHIVE_GROUP` потрібна для історії. Архівна група з перевірки 2026-10-12 не визначає поточну. `YASNO_MAPPING_VERIFIED` має стосуватися саме перевіреної прив’язки.
3. Перевір локальну дату `Europe/Kyiv`, чинність публікації на сьогодні й завтра окремо, статус і повноту інтервалів. У [нормалізованому плані](SCHEDULE_033.md) звір `group`, `days`, `slots`, `source`, час перевірки та помилку. Для читання з кешу придатний `GET /v1/schedule?cached=1`.
4. Зміна вибору у Viewer не змінює фізичну точку виміру. Для точних сповіщень звір `sensor_schedule_group`, активну групу й свіжість незалежно від наявності плану. Перевір [відмови й межі часу](TEST_PLAN.md) локально.

Попередні спостереження нижче зберігають контекст вибору провайдера. Нову адресу перевіряй окремо.

<details>
<summary>Архів попередніх рішень і перевірок. Опис стосується часу їх виконання.</summary>

### Джерела даних: перевірити ДО увімкнення графіків

## Виправлення джерела 2026-10-14 (Worker 0.3.3)

Розбіжність зі скріншотом відтворена: YASNO planned-outages для приватно підтвердженого вибору повертав порожні today/tomorrow із EmergencyShutdowns, тоді як офіційна форма ДТЕК публікувала індивідуальний план. Точний будинок у браузері ДТЕК має відповідний `data-key-group`; прив'язку повторно звірено з YASNO address service. Сусідні будинки/черги не підставлялись. Попередня разова звірка від 12.10 не доводить постійну тотожність двох наборів даних.

Офіційна сторінка https://www.dtek-kem.com.ua/ua/shutdowns містить `DisconSchedule.fact` (назва поля провайдера; це ПЛАН, а не фактичне живлення Sensor). Її публічний модуль https://www.dtek-kem.com.ua/src/js/static/discon-schedule.js відображає значення `yes/no/first/second` як повні або півгодинні періоди. Публікація індивідуальної таблиці перевіряється окремо; загальний аварійний банер може бути присутній одночасно з таблицею конкретного будинку.

Прямий HTTP із локальної машини й Cloudflare повертав challenge HTML. Звичайний Cloudflare Browser Run із незміненим браузером повернув повну офіційну сторінку з даними. Жодні CAPTCHA, cookie extraction, stealth, spoofing чи обхід захисту не застосовувались. Worker використовує fixed URL, витягує JSON без виконання скриптів, перевіряє календарну дату, local-midnight epoch, повноту 24 годин, невизначені значення і source timestamp. Адресні значення не передаються в Browser Run і не зберігаються в D1/звітах.

Адаптер/контракт і межі безкоштовної квоти: SCHEDULE_033.md. Неперевірений або недоступний результат не замінює хороший кеш порожнім «графіком». Невизначені дані не утворюють точних reminders.

## Історична перевірка 2026-10-12

Чергу 37.1 приватно визначено через live YASNO address v2 service (вулиця → будинок → group/subgroup) і зіставлено з офіційним ДТЕК: сьогоднішній графік 17:30–21:00 збігся, завтра WaitingForSchedule. ДТЕК будинок представлено окремим варіантом запису; відповідний точний будинок у YASNO також обрано, без припущення про сусідні будинки. Приватні адресні значення та ID не внесені в документацію чи звіти.

Офіційні першоджерела: https://www.dtek-kem.com.ua/ua/shutdowns і https://static.yasno.ua/kyiv/outages. Публічний JS YASNO визначає адресні endpoints `addresses/v2/streets`, `houses`, `group`; перевірені реальні HTTP 200. Worker cron отримав `regions/25/dsos/902/planned-outages` з Cloudflare; у live smoke пройшов весь адресний lookup і isolated selection. Поведінка runtime redirect=error спричинила перший 503; manual redirect mode дозволяє явно відхиляти non-2xx і зберігати fixed origin, після зміни lookup пройшов. CAPTCHAs/403 захист не обходився.

Структура джерела також має NoOutages; його приймаємо окремо від ScheduleApplies, не трактуємо як фактичне живлення. У UI залишаються source provenance, fetched/source-updated timestamps і stale/emergency/tentative labels. Джерело недокументоване, може змінитися; історичні відповіді й ручний fallback збережено.

Нижче — історичні перевірки до встановлення черги.

## Фактична перевірка 2026-10-08

- Офіційна сторінка ДТЕК відкрита через web reader; прямий HTTP-запит із локального Node отримав 403. Захист не обходився. Приватний пошук адреси не виконувався.
- Сторінка YASNO повернула HTTP 200 (HTML).
- `addresses/v2/regions` повернув HTTP 200 JSON: Київ має region `25`, DSO `902` із назвою ДТЕК Київські електромережі. Це параметри публічного провайдера, не підтвердження групи будинку.
- Публічний `regions/25/dsos/902/planned-outages` повернув HTTP 200; містив 60 ключів груп. Перевірений зразок мав today 2026-10-08, tomorrow 2026-10-09, порожні slots і EmergencyShutdowns. Schema today/tomorrow/updatedOn сумісна з парсером. Ці дані не встановлюються як графік користувача.
- Доступ із Cloudflare і відповідність конкретної приватної адреси не перевірені. Група залишається невідомою, YASNO_MAPPING_VERIFIED=false.
- Наявність відповіді зараз не утворює офіційного API-контракту. Додано авторизований ручний імпорт MANUAL, історію редакцій і негайне блокування reminders після provider failure.

Старі абзаци нижче описують стан початкового handoff до цієї перевірки.

## Офіційний сайт

- ДТЕК Київські електромережі: https://www.dtek-kem.com.ua/ua/shutdowns — пошук фактичних/планових відключень і графіка **за адресою**.
- YASNO: https://static.yasno.ua/kyiv/outages — графіки та пошук за адресою. Це сайт, не гарантія публічного API.

Приватно перевірити назву вулиці, будинок (урахувати різні формати написання номера й літери), за потреби корпус і кілька груп. Фіксувати **лише групу**, не точну адресу у коді. Якщо адреса має дві черги, потрібно показувати обидві або запитати, який ввід живить контрольну розетку. Не підставляти групу навмання.

## НЕДОКУМЕНТОВАНИЙ YASNO API

- https://app.yasno.ua/api/blackout-service/public/shutdowns/addresses/v2/regions
- `https://app.yasno.ua/api/blackout-service/public/shutdowns/regions/{region_id}/dsos/{dso_id}/planned-outages`
- `https://app.yasno.ua/api/blackout-service/public/shutdowns/probable-outages?regionId={region_id}&dsoId={dso_id}`

Приклад зі стороннього проєкту: `regions/25/dsos/902` **не означає автоматично, що це параметри цієї адреси**. Веб-перевірка прямої відповіді з цієї сесії не вдалася. На Codex-етапі перевірити формат, HTTP, актуальні IDs, rate limits, доступ із Cloudflare.

Документація інтеграції / schema, не офіційний контракт:
- https://github.com/denysdovhan/ha-yasno-outages/blob/main/agents.md
- https://github.com/jenkokov/yasno-bot

Описана структура: `response[group].today/.tomorrow = { date, slots: [{start,end,type}], status }`; `type` містить `Definite`/`NotPlanned`; статус `ScheduleApplies` (чинний), `WaitingForSchedule` (можуть змінювати), `EmergencyShutdowns` (план неактивний). `updatedOn` — момент оновлення джерела.

**Fallback policy:** 403, 429, invalid JSON, unknown status, missing group → `SCHEDULE_UNAVAILABLE`/`STALE`, зберегти останній успішний графік лише як історію, не надсилати точні 30-хв прогнози. Не обходити антибот захист. В ідеалі додати ручне підтвердження/імпорт графіка.

## Перевірка черги

- [ ] На офіційному ДТЕК знайдена адреса, знайдена група/групи.
- [ ] Показані дні/слоти на офіційному сайті порівняні з API для цієї групи.
- [ ] Поточне `status` і правильність `date` перевірені.
- [ ] Статус при аварійних відключеннях перевірено окремо.
- [ ] Установлено поведінку при зміні графіка між двома poll.

## Джерела Android / Cloudflare

- https://developer.android.com/develop/background-work/background-tasks/broadcasts
- https://developer.android.com/develop/background-work/services/fgs/service-types
- https://developer.android.com/about/versions/15/changes/foreground-service-types
- https://developers.cloudflare.com/workers/configuration/cron-triggers/
- https://developers.cloudflare.com/d1/worker-api/


</details>
