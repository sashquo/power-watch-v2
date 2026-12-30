# Архів · Viewer / Worker 0.4.0

> Документ описує попередню версію. Чинні умови й час сповіщень наведені в [плані приймання](TEST_PLAN.md), порядок оновлення — в [інструкції](RUNBOOK_V2.md).

User request: navy dark UI, one offline state with last successful sync; four separate day metrics (measured on/off, overlap with plan, off outside plan); exact synchronized plan/fact intervals; graphical upcoming window; working background notifications and cached local reminders. Existing source adapters, Sensor app/API, private history and pairing remain intact.

## Contract before implementation

- Timeline/summary/analytics add `actual_on_minutes` (null without measured intervals). Existing `actual_outage_minutes`, `planned_overlap_minutes`, `unplanned_observed_minutes`, `unknown_minutes` retain meaning. Unknown never becomes ON/OFF; planned overlap uses the latest known comparable plan, identified by existing plan_basis.
- FCM actual/test/sensor/schedule notifications carry both notification+data for system tray delivery when backgrounded; foreground uses existing custom renderer. Android channel/icon/tag are explicit. Server acceptance is not proof of display on a physical phone. App force-stop and OS permission restrictions remain platform limits.
- Push-token registration optionally accepts `local_reminders:boolean` as a per-install capability, stored in private session preferences under an internal key. New clients with local scheduling receive planned messages as data, deduped with local alarms; older clients receive system notifications. User notification preferences remain authoritative.
- Planned data includes a stable `dedupe_id` based on group, UTC window and reminder kind, independent from source revision. Local and cloud paths share it. Changed plans cancel local pending alarms. End reminders are suppressed when cached corroborated actual restoration fulfills the window; online delivery rechecks status. Offline reminders explicitly say they use the saved plan, never claim an observed change.
- Status devices add nullable `last_confirmed_restoration_at`: only the latest transition being ON with an immediately preceding OFF observation within 15 minutes and no same-time OFF conflict. The ordinary `last_transition_at` is insufficient; ON heartbeat after an OFF transition must not suppress an end reminder. Server cancellation and Android use the same proof.
- AlarmManager local reminders: one hour before start/end and ten minutes before end, persisted privately. BOOT_COMPLETED, time changes, app upgrade and exact-alarm permission changes rebuild from cache; no network needed for rebuilding. Exact alarms only with optional user-granted SCHEDULE_EXACT_ALARM; otherwise Android inexact mode. Expired reminders are dropped, no retrospective burst after reboot. Disconnect, location change and disabled preferences cancel pending alarms.
- UI keeps all existing detail/history/raw records behind sections, with a shared horizontal viewport for both lanes, a night focus, exact interval list and tappable details. Blue indicates observed ON, muted warm grey OFF, hatched unknown. Future remains unmeasured.

## Validation

Baseline backend: 74 pass. Production audit: one active registered Viewer; real transitions received promptly, FCM accepted power messages, no pending delivery failures in audit. User confirms test pushes arrive but background notifications do not. The existing transport was data-only; notification+data is a targeted delivery change, not proof that every manufacturer background restriction is resolved.

Verify new backend contracts, partial/unknown metrics, cross-path dedupe, cancellation, reboot rebuild, permission fallback, background process death and real FCM on emulator. Build/lint/unit/UI checks and screenshots for online/offline/large fonts. Physical phone confirmation is reported separately, never inferred from emulator.

Sources: https://firebase.google.com/docs/cloud-messaging/android/receive-messages ; https://firebase.google.com/docs/cloud-messaging/android-message-priority ; https://developer.android.com/develop/background-work/services/alarms .

## Executed results (2026-10-15)

80 backend + 17 JVM unit + 24 selected Android tests passed. Background FCM proof and real offline reboot proof each passed as one end-to-end scenario. 21 HTTPS smoke checks; temporary sessions revoked, zero production Sensor observations/imports. Upgrade 0.3.2→0.4.0 preserves both private preference files. Build/signature/OpenAPI/audit pass; lint 0 errors, 22 warnings. Physical 0.4.0 phone remains unverified. Final Worker version ce5ebdf5-8915-48e2-8a6f-de2ede1a3bce. Poll recovered to FRESH at 14:29:11Z without a changed source revision. See STATUS.md for evidence and failed setup attempts.
