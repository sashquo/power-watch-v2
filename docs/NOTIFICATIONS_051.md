# Архів · Update 3 / 0.5.1 contract — 2026-10-23

> Документ описує попередню версію. Чинні умови й час сповіщень наведені в [плані приймання](TEST_PLAN.md), порядок оновлення — в [інструкції](RUNBOOK_V2.md).

Backend 0.5.2 overrides the empty actual body with concise current-plan context; see NOTIFICATIONS_052.md. All state gates and cancellation rules below remain.

Point patch; Sensor, navy theme, history and analytics remain. Notification titles use only current Sensor facts (red OFF / green ON), absolute Kyiv HH:mm planned boundaries, or a schedule-change title. No jokes/countdowns. Planned body: “За графіком”; changes may include one short before→after line. Test/sensor diagnostic text is also short.

Before FCM, and again after OAuth, planned delivery requires one verified mapped Sensor, an observation no older than 15 minutes (not in the future or conflicting), ON for future start / OFF for future end, and an exact matching current fresh plan window. Missing/stale/ambiguous Sensor suppresses directional predictions. Actual push requires a confirmed fresh transition, still current and not superseded by an opposite observation; startup/heartbeat never becomes a transition alert. Invalid unsent queue entries are canceled on ingestion and cron. Already accepted system FCM messages cannot be recalled.

Viewer alarms re-evaluate the cached plan, preferences, durable dedupe and Sensor at delivery, after a bounded refresh of BOTH status and plan. Offline delivery is allowed only while the locally known Sensor observation remains fresh; a cached schedule alone cannot justify a directional notification. State changes rebuild the local queue, restart does not replay delivered IDs. Cloud planned data is routed through the same gate, including shifted/canceled windows. Long offline periods intentionally suppress predictions rather than claim current power.

Colors: muted green ON, warm orange OFF, neutral gray UNKNOWN, shared by plan/fact/day/night/history/detail. A confirmed plan lane shows green outside OFF intervals; unknown plan remains gray. These are planned colors, not Sensor facts. Change-history before/after OFF uses the same orange; removed/added ranges retain distinct graphical overlays/legend.

Verify state matrix, stale/unavailable/conflicts, delayed/backfilled observations, OAuth races, repeated plan updates, restart/dedupe, offline cache, notification title/body and unchanged history/analytics. Physical Garmin readability remains a manual device check.
