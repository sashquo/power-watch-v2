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
| `ECOFLOW_SPOOL_PATH` | SQLite file on private persistent storage. Defaults to `ecoflow-spool.sqlite` in the current working directory. Use one process for each spool. |
| `ECOFLOW_MQTT_CLIENT_ID` | Optional stable client ID of up to 23 characters for this station and Worker. The default is derived from the Worker origin and station serial. Use one collector per client ID. |

Configure the access key and secret key on the Worker. The collector obtains the broker credentials through the authenticated Worker endpoint and retains them in memory for the connection. It requests MQTT 3.1.1 with TLS certificate verification and subscribes to the two read-only topics `/open/{account}/{serial}/quota` and `/open/{account}/{serial}/status`. It requests a persistent session and QoS 1, renews credentials and subscribes again on every reconnect, and backs off from 1 to 60 seconds. Even longer wait hints from HTTP `Retry-After` take precedence, up to one day.

## Spool and recovery

Every MQTT frame is queued in a local SQLite transaction before acknowledgement. QoS 1 publishes flagged by the broker as duplicate can be identified using a bounded receipt cache for the current broker session. Delivery uses stable per-sample IDs so HTTP retries can be deduplicated by the Worker. The collector removes a batch only after the Worker acknowledges the entire batch. Identical reports with distinct identities are preserved. EcoFlow controls the broker's session retention and publisher QoS. If it uses QoS 0 or expires the session, disconnected reports may be lost.

Each request can carry up to 24 samples and 256 KiB including its envelope, with one delivery attempt per five seconds during normal operation. There is no sampling or field allowlist. A bounded queue holds up to 10,000 samples or 64 MiB of sample JSON, including quarantined rows. This is a logical payload limit. Allocate at least 256 MiB of private disk space for SQLite pages, indexes, the WAL and system overhead. The collector retries with backoff during HTTP failures. Monitor `spool_write_failed` for disk or queue exhaustion and `spool_packet_quarantined` for reports that require inspection.

Reports whose envelope exceeds 96 KiB and status reports with invalid or out-of-range vendor times are quarantined in SQLite for operator inspection. The Worker accepts delayed reports within seven days. A packet larger than the entire spool cannot be persisted. If the queue is full or the disk write fails, the bridge disconnects without acknowledging the MQTT message at QoS 1. Retained reports are archived without updating fresh state. Other reports carry the collector's UTC receipt time. For status reports with an accepted upstream Unix millisecond timestamp, both times are recorded.

Use SQLite to inspect the private spool using `SELECT seq, bytes, issue FROM queue WHERE issue IS NOT NULL ORDER BY seq;`. Needed raw contents are in `sample_json`. Quarantined records count toward capacity until archived or removed by the operator. Handle spool copies as private data and keep protocol debugging disabled in production.

[EcoFlow Developer documentation](https://developer-eu.ecoflow.com/us/document/generalInfo) · [Cloudflare Worker TCP sockets](https://developers.cloudflare.com/workers/runtime-apis/tcp-sockets/) · [Cloudflare Worker execution limits](https://developers.cloudflare.com/workers/platform/limits/#duration)
