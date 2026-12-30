# Архів · доповнення 0.3.2

> Документ описує попередню версію. Чинні умови й час сповіщень наведені в [плані приймання](TEST_PLAN.md), порядок оновлення — в [інструкції](RUNBOOK_V2.md).

Вимоги користувача: головна без дубльованого бренду/заголовка, default графіка сьогодні, timestamp останньої успішної перевірки, план проти факту до хвилини без підміни UNKNOWN, більше графіки, стовпчики історії, згруповані heartbeat з доступними сирими записами, нижня панель деталей, кругла launcher і прозора notification іконки, emoji тільки в title. Нагадування за годину й 5–15 хв до кінця, скасування ще не відправленого end reminder після підтвердженого повернення. Це замінює нижчі історичні defaults tomorrow/30m.

# Power Watch Viewer: product and UI specification (v2)

## Product intent
Two separate Android APKs and a Cloudflare Worker + D1 backend:
- Sensor APK on dedicated Pixel 3, LineageOS Android 15. Always-on power sensing; no dependence on official schedules.
- Viewer APK on daily phone. Primary interface, native Android Kotlin/Jetpack Compose/Material 3. Telegram fallback.
- Backend owns schedule ingestion, time normalization, deduplication, history, metrics, notifications and credentials.

## Screens (Ukrainian by default)
1. **Today dashboard:** large electricity status: ON, OFF or UNKNOWN (unknown if >15 min since last device observation); last change time; sensor online/stale; next planned change countdown; distinct active vs tentative schedule status; data freshness/last sync.
2. **24-hour timeline:** planned shutdown windows and actual observed power transitions in **different lanes**. Mark gaps from sensor offline/unknown. Now cursor, horizontal time labels; tap shows exact time and source. Correct DST using ISO timestamps, `Europe/Kyiv` for display. If schedule unknown, don't fake a timeline.
3. **Tomorrow / forecast:** same timeline for tomorrow; 7-day page only shows days available from provider. Never extrapolate beyond official data. Label each date as confirmed / tentative / emergency / stale / unavailable.
4. **History and analytics:** per-day actual outage duration with UNKNOWN windows excluded, count, longest single outage, comparison vs planned schedule, source revisions, 7/30 day summaries. Duration based on ordered transitions and reliable observation windows, including overnight boundaries. Never claim precision over unobserved periods.
5. **Notifications/settings:** toggles for real outages/restoration, planned outage in 30m, expected restore in 30m, changed schedules, stale sensor; deep links to relevant screen; Telegram as backup. Device offline warning must NOT be called power outage.
6. **Diagnostics:** timestamp last heartbeat, local UI sync, API version, schedule state and source, battery % where available, server errors, privacy-safe debug export.

## Design direction
Dark-first, modern, calm, subtle surfaces, meaningful color contrast, no decorative misleading indicators. Accessible text and non-color state labels. Day timeline with clear 00:00/06:00/12:00/18:00/24:00 positions; dynamic widths directly proportional to actual time. Progress indicators and stats always label 'за графіком' or 'фактично'. Use skeletal loading, empty states and error states; never blank screen. Jetpack Compose state flow + repository + immutable UI models, test previews at 360dp and large font scales.

## Example state (illustrative, NOT real user data)
Power ON, next outage 19:00, restoration 22:00, planned 3h, observed duration unknown. Do not ship demo values as live readings.

## Push delivery
Firebase Cloud Messaging (FCM) for Viewer APK; backend securely stores per-install registration tokens, expiration, notification preferences and event IDs. Firebase service account must stay server-side, never in APK. Send FCM HTTP v1 from backend using secure OAuth credentials. Plan how to perform token refresh, invalid-token cleanup, device reinstall and dedupe. Clicking notification opens specific viewer screen. Telegram remains secondary fallback, not necessarily duplicate-send by default.

FCM is dependent on Google Play services. Some custom Android builds lack them: verify installed services for VIEWER phone, not Pixel sensor. Provide polling/Telegram fallback if FCM unavailable. Do not promise 100% push delivery in battery-saver/network outages. Backend scheduled reminder should be authoritative; client notifications should not depend on viewer app staying open.

## Security / privacy
Separate DEVICE_TOKEN (sensor write) vs VIEWER_TOKEN (read-only bootstrap prototype). Never embed a privileged DEVICE_TOKEN in Viewer. Prototype viewer credential is not production-grade: implement backend pairing/device-bound sessions before public release. TLS only; secure storage (EncryptedSharedPreferences or Android Keystore-backed approach), avoid secrets in logs, rotation, least-privilege and rate-limit. Do not hard-code residential address or street name in the app, source, repo, tests, URLs or telemetry. Exact address-to-group match through authorized official lookup, stored as private backend config. No public sharing of sensor history by default.

## Acceptance
- Forecast and actual state visually separable.
- No actual-duration estimate when telemetry missing; unknown gap shown explicitly.
- Reminder not sent for tentative/stale/emergency schedule; reschedule cancels obsolete reminders.
- No fabricated 7-day schedule.
- Viewer token cannot POST sensor events.
- 30-minute reminder correctly accounts for DST and schedule revision.
- Notifications deduped across retries, device restarts and token refresh.
