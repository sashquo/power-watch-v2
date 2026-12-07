# Provider recovery — 2026-12-07

When the DTEK browser request fails, the Worker may use the existing public YASNO planned-outages endpoint for the privately verified group. It accepts a fallback only when today's Kyiv date has a complete published plan and a valid recent source timestamp. Waiting, emergency, incomplete, wrong-date and missing-group responses preserve the previous cache as STALE. A successful DTEK response remains authoritative.

Fallback days, slots, revisions and source checks identify YASNO. Both sources use the existing API and Sensor remains the sole source of measured power state. Source checks continue under the existing shared lease, including when fallback succeeds. A subsequent valid DTEK poll restores DTEK provenance.

# Worker 0.3.3: direct DTEK individual plans

The existing Viewer 0.3.2 and Sensor APIs remain compatible. No Android change is required.

`SCHEDULE_PROVIDER=DTEK` selects the official Kyiv DTEK shutdown page through a Cloudflare Browser Run binding `SCHEDULE_BROWSER`. Normal page rendering only: no supplied cookies, stealth, challenge solving or access-control bypass. The fixed public page supplies `DisconSchedule.fact` JSON and publication flags. Never execute extracted JavaScript. The privately verified address mapping identifies its exact `GPV` key; never substitute a neighbouring group.

The normalized schedule retains existing day statuses and UTC slots, with `source=DTEK` in days, slots and revisions. `provider` names the actual source. Exactly 24 valid hourly values are required per published day/group. `yes/no/first/second` map to full/half-hour windows; uncertain or incomplete data must not produce exact reminders. Missing tomorrow is `WaitingForSchedule`, never an extrapolated copy of today. Validate local-midnight epochs, Kyiv date/DST and source update timestamp. A stale source day must not be relabelled today.

Publication is an indicative plan, independent from observed Sensor state. A regional emergency banner does not erase a still-published individual plan; explicit `showTableFact=false` disables it. Browser/format/quota failures preserve the last good cached plan, mark it STALE and suppress exact reminders. Never silently replace the individual plan with YASNO's empty emergency response. Polling remains bounded by the shared D1 lease and 20-minute interval (72 normal page renders per UTC day), failed attempts retry no more often than 5 minutes for this provider (including authenticated reads). No paid plan is enabled. Browser Run Free quota exhaustion is an honest source failure, not an empty schedule.

Acceptance: published half-hour plan appears in schedule, timeline, summary and comparison for default and selected groups; unchanged polls advance checked time without a new revision; changed plans cancel obsolete reminders; tomorrow and failed/disabled publication remain honest; no Sensor events or device configuration are modified.

Browser navigation is bounded to 6 seconds and extraction to 5 seconds, with images/fonts/media omitted. These bounds and the 20-minute lease avoid retry storms and reduce browser usage. The platform still enforces its Free quota (10 browser minutes/day); quota errors keep the cache and suppress reminders. See https://developers.cloudflare.com/browser-run/limits/ and https://developers.cloudflare.com/browser-run/pricing/. No paid plan or subscription was created.
