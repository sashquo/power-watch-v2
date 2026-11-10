# API v1

Header: `Authorization: Bearer <DEVICE_TOKEN>`; `Content-Type: application/json`; TLS mandatory.

`POST /v1/events` — 1..50 подій одним batch; обмеження тіла 64 KB. Результат `{ "accepted": N }` після запису (включно з уже наявними event_id). Клієнт видаляє локальні події **лише** після успішного 2xx і правильного `accepted == N`. Повторна доставка безпечна через унікальний `event_id`.

```json
{
  "events": [
    {
      "event_id": "b011774c-9b28-47cd-a2cf-c0b70e193c12",
      "device_id": "pixel3-monitor",
      "kind": "transition",
      "state": "POWER_OFF",
      "observed_at": "2026-10-08T08:01:17.000Z",
      "battery_percent": 87,
      "plugged": 0
    }
  ]
}
```

`kind = startup | heartbeat | transition`. `state` завжди стан **саме живлення**. `observed_at` є timestamp стабільної зміни (до debounce), `received_at` створює сервер.

`GET /v1/status` — автентифікований діагностичний стан. `GET /v1/events?limit=50` — історія. `GET /health` — лише `ok`.

Для графіків використовувати наступне представлення у БД:

```json
{
  "group": "<VERIFIED_GROUP>",
  "date_local": "2026-10-08",
  "start_minute": 840,
  "end_minute": 1080,
  "type": "Definite",
  "status": "ScheduleApplies",
  "start_utc": "...",
  "end_utc": "...",
  "source": "YASNO"
}
```

Група ідентифікується лише якщо зіставлення address → DTEK → YASNO підтверджено. Слот `NotPlanned` — без планового відключення, не доказ фактичного живлення. Поля `date` + `start/end` хвилин у відповіді YASNO, часова зона `Europe/Kyiv`.
