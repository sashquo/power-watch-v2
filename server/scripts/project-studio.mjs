// Offline replay only. Import the Viewer /history pages into a throwaway
// migrated SQLite database and use the same query and projection as the Worker.
import {readFileSync} from 'node:fs';
import {TestDB} from '../test/database.js';
import {RELAY_DEVICE, RELAY_MODEL} from '../src/ecoflow-relay.js';
import {studioWindow} from '../src/ecoflow-studio.js';

function requirePage(valid) {
  if (!valid) throw new Error('Expected all relay history pages in order for one UTC range');
}

async function replay(files) {
  if (!files.length) throw new Error('Usage: node scripts/project-studio.mjs history-1.json [history-2.json ...]');
  const db = new TestDB();
  try {
    const save = db.db.prepare(`INSERT INTO ecoflow_telemetry
      (id,device_id,source,observed_at,received_at,timestamp_basis,online,retained,fields_json)
      VALUES (?,?,'relay',?,?,'relay',?,?,?)`);
    let from, to;
    for (const [index, path] of files.entries()) {
      const page = JSON.parse(readFileSync(path, 'utf8').replace(/^\uFEFF/, ''));
      if (!index) {
        from = page.from;
        to = page.to;
        requirePage(Date.parse(from) < Date.parse(to));
        db.db.prepare('INSERT INTO ecoflow_devices(device_id,model,created_at) VALUES(?,?,?)')
          .run(RELAY_DEVICE, RELAY_MODEL, from);
      }
      requirePage(page.provider === 'relay' && page.device_id === RELAY_DEVICE &&
        page.api_version === 1 && Array.isArray(page.items) && page.from === from && page.to === to &&
        (index < files.length - 1 ? !!page.next_cursor : page.next_cursor === null));
      for (const item of page.items) {
        requirePage(item.source === 'relay' && item.timestamp_basis === 'relay' && item.device_id === RELAY_DEVICE &&
          [true, false, null].includes(item.online) && typeof item.retained === 'boolean' &&
          item.observed_at >= from && item.observed_at < to);
        save.run(item.id, RELAY_DEVICE, item.observed_at, item.received_at,
          item.online === null ? null : Number(item.online), Number(item.retained), JSON.stringify(item.fields));
      }
    }
    return await studioWindow(db, Date.parse(to));
  } finally {
    db.db.close();
  }
}

try {
  console.log(JSON.stringify(await replay(process.argv.slice(2))));
} catch {
  console.error('Replay failed. Provide all pages of one relay history range in order.');
  process.exitCode = 1;
}
