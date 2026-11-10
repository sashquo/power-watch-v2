# GitHub workflow — 2026-11-10

After verifying each requested Power Watch update, commit the scoped source and documentation changes and push them to the configured GitHub repository. Check the staged files for credentials, private location settings and generated artifacts before committing. Treat Cloudflare deployments as a separate step.

# Current state — 2026-11-06

The starter/scaffold claims below are historical. Read the current STATUS.md and docs/UPDATE_090.md before describing what exists: Viewer 0.9.0 and Sensor 0.2.1 have installable APKs. Test claims remain limited to their recorded environments. Preserve private location config, Sensor logic, read-only session scopes, cached history and notification gates. The prepared backend Update 5 has not been deployed by this UI update; its separately requested deployment approval is still required.

# Project instructions for coding agents

Read in order: `README.md`, `CODEX_PROMPT.md`, `docs/SPEC.md`, `docs/PROTOCOL.md`, `docs/SOURCE_VALIDATION.md`, `docs/TEST_PLAN.md`, `docs/DEPLOY.md`, `STATUS.md`.

1. This is a starter/handoff, not a production or compiled Android app. Never imply otherwise.
2. Target Google Pixel 3 with LineageOS/Android 15; actual power source detection is `BatteryManager.EXTRA_PLUGGED`, not charging status or battery level.
3. Kyiv grid provider DTEK KEM. Exact schedule group is **unknown/unverified**. The user supplied a private street address in chat; do not include it in source, commits, tickets, diagnostics or public logs. Do not guess the group.
4. YASNO planned-outages endpoint is undocumented and was not directly validated in this environment. Handle errors honestly.
5. Cloudflare Worker + D1 + Telegram backend; device Kotlin foreground monitor. Keep schedule optional and independent from power sensor.
6. Avoid fake alerts on startup, network loss, tentative/emergency schedule, stale API data, and old backfilled events.
7. Run `cd server && npm test`; compile and test Android on actual device before claiming reliability.
8. Add actual device test logs, list of failing/passing scenarios, and update `STATUS.md` as work progresses.

## V2 addendum (2026-10-08): viewer app, primary UI
- Project now includes **two distinct Android apps**: `android/` Pixel sensor, `viewer-android/` Kotlin Compose viewer, plus `server/` Worker + D1.
- READ `docs/DASHBOARD_SPEC.md` and `docs/VIEWER_API.md` FIRST for viewer architecture/feature requirements. Visual dashboard and FCM are now primary; Telegram remains fallback.
- Worker newly has read-only `VIEWER_TOKEN` authorization and GET `/v1/schedule`, `/v1/summary`. Set `VIEWER_TOKEN` separately from `DEVICE_TOKEN` using Wrangler secret management. Test endpoints and denial of viewer POST. Do not release prototype shared viewer token publicly; implement device-pairing sessions.
- Viewer shell exists, is UI-only, not compiled, no FCM or live API yet. Full screen design, exact duration analytics, timeline, push, secure pairing, offline cache and real-device tests are TODO.
- Do not claim completion of Android viewer, FCM, exact schedule group or 7-day prediction without verified data.
