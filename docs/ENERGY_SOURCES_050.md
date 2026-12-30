# Архів · Energy sources — checked 2026-10-18

The user chose to connect API accounts/keys **after the APK**. No subscription, registration, trial or paid API was activated. Source keys stay in backend secrets; none belongs in Android. Availability below is an observed check, not a promise of future availability or Ukrainian coverage.

## ENTSO-E Transparency

Official portal: https://transparency.entsoe.eu/ . Official request documentation: https://transparencyplatform.zendesk.com/hc/en-us/articles/15696643163924-Request-Methods . The platform describes free access with registration; Web API calls require a personal security token/API access. A normal unauthenticated request to the documented API returned HTTP 401. No authenticated Ukrainian load/generation/border-flow series was tested. Reuse permissions for the exact datasets and Ukrainian zone must be confirmed before enabling collection; free website access is not treated as proof of unlimited redistribution rights. API status in this build: NOT_CONFIGURED, numbers null.

## Energy Map

Pricing: https://energy-map.info/uk/pricing ; terms: https://energy-map.info/uk/terms-of-service ; API page: https://energy-map.info/uk/docs/api/ . Public pricing on the check date: starter free, data through April 2026 and 10 API requests/month; expanded 800 UAH/month with 25 API requests/month; maximum 2500 UAH/month, unlimited API requests per the public table. The docs page could be opened but did not expose a usable authenticated contract in this environment. No key, exact dataset entitlement, account API access or contemporary numeric data verified. A limited content licence is not assumed to permit arbitrary republication. This build does not call a guessed endpoint and reports NOT_CONFIGURED.

## Ukrenergo

Public page: https://ua.energy/novyny/ . Web search reader returned 403, whereas a normal local HTTP request returned HTTP 200 and article metadata. The page advertises a WordPress REST index in its Link header, but the tested REST posts URL returned an HTML page, NOT JSON. RSS also returned an empty HTML wrapper. Neither is shipped as a working API.

The implemented public-page adapter recognises the actually observed article / entry-title / date_post structure. The first production direct HTTP check returned 403, so the adapter uses the existing ordinary Cloudflare Browser Run resource, once per hour; schedule fetching takes priority. No cookies, CAPTCHA solving, stealth or custom browser identity. Challenge/format/quota errors remain errors. It extracts at most ten headlines, dates and same-origin HTTPS source links; article bodies, images and excerpts are not copied. Publication dates are day-precision and never assigned a fabricated hour. A real local check parsed ten records; newest publication was 2026-10-16. Title keywords only group system-related notices separately from optional corporate news; they are not a restriction-status classifier. These are official publications, not a measurement of today's load or proof that a specific restriction remains active. No general open-content licence was verified; only minimal attributed source references are exposed, not full article republication. Backend deployment checks are reported separately in STATUS. No paid browser tier is enabled; availability is subject to the existing account quota.

## Electricity Maps

Docs: https://app.electricitymaps.com/docs ; coverage: https://app.electricitymaps.com/coverage ; current terms: https://help.electricitymaps.com/en/articles/11750446-terms-of-service . Official docs advertise a time-limited trial. Terms distinguish personal/non-commercial use, commercial use and restricted third-party data; trial access is not treated as production permission. No trial or paid account was created. Exact price/entitlement for the user's account and Ukraine, authenticated API access, available signals and freshness were not validated. Absence of Ukraine text in a static coverage page is not proof that it is unsupported. This optional source remains NOT_CONFIGURED. It will be considered only after explicit access and dataset validation.

## Honest UI and failure behavior

Load, generation, imports and exports are UNAVAILABLE with value null and empty series until real access is validated. Import volume and local plan instability never imply a national deficit. No health/crisis index is calculated. Source errors retain last good news metadata, mark STALE and keep original publication dates. Numeric source integration/coverage tests are deferred by the user's choice, rather than claimed complete using mocked data.
