# Архів · Backend 0.5.2 — actual push context

> Документ описує попередню версію. Чинні умови й час сповіщень наведені в [плані приймання](TEST_PLAN.md), порядок оновлення — в [інструкції](RUNBOOK_V2.md).

Viewer 0.5.1 and Sensor stay unchanged. Keep the factual red/green title. Add one short body with the next relevant confirmed plan boundary: OFF → end of the currently active merged planned outage; ON → first strictly future planned start (skip the current window after early restoration). Show HH:mm today, “завтра” tomorrow, otherwise explicit date, in Europe/Kyiv. No minute countdown or humor.

Use only a fresh error-free verified plan mapped to this one Sensor and the recipient's selected group. Unavailable/stale/ambiguous/unknown-day data never supplies an exact estimate. An off-plan actual OFF does not borrow the next future outage's end as a restoration estimate. Explicit NoOutages today may say “Сьогодні без планових відключень”; unpublished tomorrow is not silently treated as no outages.

Compute context after OAuth from current plan, then recheck Sensor before FCM. Existing queue cancellation remains: ON suppresses future end reminders; OFF suppresses future start reminders. Nothing removes an already shown tray notification. Viewer 0.5.1 already gates its local queue before display; without a network refresh it cannot learn a newly changed remote Sensor state, and stale cached Sensor suppresses directional reminders.

Verify today/tomorrow, early restoration, unplanned OFF, adjacent/night/DST windows, stale/unknown/mapping isolation, payload equality and cancellation. Production smoke creates only an own temporary Viewer session, no Sensor observations or manual schedule import.
