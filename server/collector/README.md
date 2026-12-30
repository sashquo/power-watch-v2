# EcoFlow MQTT collector

This is the long-running, read-only bridge for the EcoFlow DELTA 3 Max in Power Watch. Deploy it as one continuously supervised Node.js process with a private persistent disk. The Worker runs its own REST polling through the official European EcoFlow API and can continue during a collector or broker interruption.

## Run

Requires Node.js 24 or later. Run the following from this directory after configuring the environment in the process supervisor or secrets facility.

```sh
npm ci
npm test
npm start
```

| Environment variable | Value |
| --- | --- |
| `ECOFLOW_ENABLED` | Set to `true` to start the collector. Disabled by default. |
| `POWER_WATCH_ORIGIN` | HTTPS origin of the configured Power Watch Worker, without a path, credentials, or query. |
| `ECOFLOW_SERIAL` | Serial for the same station configured in the Worker. |
| `ECOFLOW_INGEST_TOKEN` | The same dedicated 32–128 character Cloudflare secret configured for the Worker. Its allowed characters are letters, digits, underscore and hyphen. |
| `ECOFLOW_SPOOL_PATH` | SQLite file on private persistent storage. Defaults to `ecoflow-official-<scope>.sqlite` in the current working directory. Use one process for each spool. |
| `ECOFLOW_MQTT_CLIENT_ID` | Optional stable client ID of up to 23 characters for this station and Worker. The default is derived from the Worker origin and station serial. Use one collector per client ID. |

Configure the access key and secret key on the Worker. The collector obtains the broker credentials through the authenticated Worker endpoint and retains them in memory for the connection. It requests MQTT 3.1.1 with TLS certificate verification and subscribes to the two read-only topics `/open/{account}/{serial}/quota` and `/open/{account}/{serial}/status`. It requests a persistent session and QoS 1, renews credentials and subscribes again on every reconnect, and backs off from 1 to 60 seconds. Even longer wait hints from HTTP `Retry-After` take precedence, up to one day.

## Approved MQTT source for DELTA 3 Max Plus

Use this mode when an authorized source already publishes telemetry to a broker you operate or are allowed to use. Home Assistant is optional. Configure ACLs so the collector can only subscribe to the single telemetry topic. The collector connects using `mqtts://` with certificate verification, subscribes at QoS 1, and forwards readings to `POST /internal/ecoflow/relay`. It skips retained reports and other topics.

| Environment variable | Value |
| --- | --- |
| `ECOFLOW_ENABLED` | `true` |
| `ECOFLOW_COLLECTOR_PROVIDER` | `relay`. Set `ECOFLOW_PROVIDER=relay` separately on the Worker. |
| `POWER_WATCH_ORIGIN` | HTTPS origin of the Worker. |
| `ECOFLOW_RELAY_SOURCE_ID` | Same ID as on the Worker. Use 3–48 lowercase letters, digits or hyphens. Begin with a letter. |
| `ECOFLOW_RELAY_TOKEN` | Dedicated Worker relay token. Store it in the host's secrets facility. |
| `ECOFLOW_RELAY_MQTT_URL` | TLS broker URL such as `mqtts://broker.example:8883`. |
| `ECOFLOW_RELAY_MQTT_TOPIC` | Exact telemetry topic such as `power-watch/station/telemetry`. |
| `ECOFLOW_RELAY_MQTT_USERNAME`, `ECOFLOW_RELAY_MQTT_PASSWORD` | Optional broker credentials. Store separately from the Worker token. |
| `ECOFLOW_SPOOL_PATH` | Private persistent SQLite path. Defaults to `ecoflow-relay-spool.sqlite`. Use a separate path for each Worker origin, source ID, broker and topic. |

A producer publishes just the JSON measurement, for example `{"observed_at":"2026-12-28T10:00:00Z","metrics":{"battery_soc_pct":78,"ac_input_w":0,"output_total_w":41},"online":true}`. Set `observed_at` to the actual measurement time in UTC. Optional `extra` carries bounded device fields, and an explicit offline reading uses `"online":false` and empty `metrics`. Use broker QoS 1 if disconnected readings need to survive. See the [EcoFlow relay setup and field rules](../../docs/ECOFLOW-RELAY.md).

## Local NUT source

With Node.js 24 or later and `upsd` listening on `127.0.0.1:3493`, set `ECOFLOW_NUT_UPS` to the configured UPS name. The default NUT client is `upsc.exe` on Windows and `upsc` elsewhere. Set `ECOFLOW_NUT_UPSC` to its absolute path if it is outside `PATH`.

Run `node nut-provider.js --check` for one sanitized local reading without a relay token. Once the local read succeeds, set `ECOFLOW_WORKER_URL`, `ECOFLOW_RELAY_SOURCE_ID` and `ECOFLOW_RELAY_TOKEN`. Run `node nut-provider.js --once` to send one reading or `node nut-provider.js` for continuous collection. Follow the [Windows setup](../../docs/ECOFLOW-RELAY.md#windows) for the read-only driver and server.

## Spool and recovery

Official records are bound to the provider, format version, Worker origin and station. Rotating a token retains this scope. Keep any previous unscoped `ecoflow-spool.sqlite` private and separate. Do not repoint it at another Worker. A scope mismatch suspends delivery and leaves the original rows in place. Only recover an older queue after independently checking its destination.

Official REST quota snapshots and MQTT frames without a verified observation time are archived only. The bundled MQTT bridge recognizes the status timestamp in milliseconds. It does not assign measurement semantics to an undocumented quota timestamp. A status can confirm connectivity without a new measurement.

NUT supplies `discharge_remaining_s` in seconds and the whole-minute compatibility field. The Worker subtracts elapsed time from the estimate. A future timestamp after a clock correction is quarantined as `nut_clock_invalid`. Inspect these rows on the private host and verify the clock before replay. A single permanently rejected packet is isolated. Network and authorization failures retain the pending queue.

Each incoming telemetry frame accepted by the selected provider is queued in a local SQLite transaction before acknowledgement. QoS 1 publishes flagged by the broker as duplicate can be identified using a bounded receipt cache for the current broker session. Delivery uses stable per-sample IDs so HTTP retries can be deduplicated by the Worker. The collector removes a batch only after the Worker acknowledges the entire batch. Identical reports with distinct identities are preserved. Disconnected reports may be lost with QoS 0 or when the broker expires a session.

Each request can carry up to 24 samples and 256 KiB including its envelope, with one delivery attempt per five seconds during normal operation. A bounded queue holds up to 10,000 samples or 64 MiB of sample JSON, including quarantined rows. This is a logical payload limit. Allocate at least 256 MiB of private disk space for SQLite pages, indexes, the WAL and system overhead. The collector retries with backoff during HTTP failures. Monitor `spool_write_failed` for disk or queue exhaustion and `spool_packet_quarantined` for reports that require inspection.

Reports whose envelope exceeds 96 KiB or whose required observation time is invalid are quarantined in SQLite for operator inspection. The Worker accepts delayed reports within seven days. If the queue is full or the disk write fails, the bridge disconnects without acknowledging the MQTT message at QoS 1. In official mode, retained reports are archived without updating fresh state. Official status reports with an accepted upstream timestamp retain both observation and receipt time.

Use SQLite to inspect the private spool using `SELECT seq, bytes, issue FROM queue WHERE issue IS NOT NULL ORDER BY seq;`. The `sample_json` column holds record details. For malformed relay packets, it contains only receipt metadata. Quarantined records count toward capacity until archived or removed by the operator. Handle spool copies as private data and keep protocol debugging disabled in production.

[EcoFlow Developer documentation](https://developer-eu.ecoflow.com/us/document/generalInfo) · [Cloudflare Worker TCP sockets](https://developers.cloudflare.com/workers/runtime-apis/tcp-sockets/) · [Cloudflare Worker execution limits](https://developers.cloudflare.com/workers/platform/limits/#duration)
