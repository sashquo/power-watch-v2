import {DatabaseSync} from 'node:sqlite';
import {Buffer} from 'node:buffer';

export const REQUEST_BYTES = 256 * 1024;
export const SAMPLE_BYTES = 96 * 1024;
export const BATCH_SIZE = 24;
export const SPOOL_LIMITS = Object.freeze({rows:10_000, bytes:64 * 1024 * 1024});
const MAX_RECEIPTS = 4096;

export function openSpool(path, limits = SPOOL_LIMITS) {
  const db = new DatabaseSync(path);
  db.exec(`
    PRAGMA journal_mode=WAL;
    PRAGMA synchronous=FULL;
    PRAGMA busy_timeout=3000;
    CREATE TABLE IF NOT EXISTS queue (
      seq INTEGER PRIMARY KEY,
      event_id TEXT NOT NULL UNIQUE,
      sample_json TEXT NOT NULL,
      bytes INTEGER NOT NULL,
      issue TEXT
    );
    CREATE TABLE IF NOT EXISTS receipts (
      seq INTEGER PRIMARY KEY,
      channel TEXT NOT NULL,
      packet_id INTEGER NOT NULL,
      digest TEXT NOT NULL,
      UNIQUE(channel, packet_id)
    );
    CREATE INDEX IF NOT EXISTS queue_ready ON queue(seq) WHERE issue IS NULL;
    CREATE TABLE IF NOT EXISTS usage (
      singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
      rows INTEGER NOT NULL,
      bytes INTEGER NOT NULL
    );
    INSERT OR IGNORE INTO usage SELECT 1, COUNT(*), COALESCE(SUM(bytes),0) FROM queue;
    CREATE TRIGGER IF NOT EXISTS queue_added AFTER INSERT ON queue BEGIN
      UPDATE usage SET rows = rows + 1, bytes = bytes + NEW.bytes WHERE singleton = 1;
    END;
    CREATE TRIGGER IF NOT EXISTS queue_removed AFTER DELETE ON queue BEGIN
      UPDATE usage SET rows = rows - 1, bytes = bytes - OLD.bytes WHERE singleton = 1;
    END;
  `);
  const usage = db.prepare('SELECT rows, bytes FROM usage WHERE singleton = 1');
  const add = db.prepare('INSERT INTO queue(event_id, sample_json, bytes, issue) VALUES (?,?,?,?)');
  const pending = db.prepare('SELECT seq, sample_json FROM queue WHERE issue IS NULL ORDER BY seq LIMIT ?');
  const remove = db.prepare('DELETE FROM queue WHERE seq = ?');
  const mark = db.prepare('UPDATE queue SET issue = ? WHERE seq = ?');
  const receipt = db.prepare('SELECT digest FROM receipts WHERE channel = ? AND packet_id = ?');
  const clearReceipt = db.prepare('DELETE FROM receipts WHERE channel = ? AND packet_id = ?');
  const clearReceipts = db.prepare('DELETE FROM receipts');
  const addReceipt = db.prepare('INSERT INTO receipts(channel, packet_id, digest) VALUES (?,?,?)');
  const trimReceipts = db.prepare('DELETE FROM receipts WHERE seq <= ? - ?');

  function transaction(action) {
    db.exec('BEGIN IMMEDIATE');
    try {
      const result = action();
      db.exec('COMMIT');
      return result;
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
  }

  return {
    append(sample, packetInfo, packetIssue = null) {
      const json = JSON.stringify(sample);
      const bytes = Buffer.byteLength(json);
      const issue = bytes > SAMPLE_BYTES ? 'sample_too_large' : packetIssue;
      return transaction(() => {
        if (packetInfo?.dup && receipt.get(sample.channel, packetInfo.id)?.digest === packetInfo.digest) {
          return 'duplicate';
        }
        const size = usage.get();
        if (size.rows >= limits.rows || size.bytes + bytes > limits.bytes) {
          throw new Error(bytes > limits.bytes ? 'packet_exceeds_spool_capacity' : 'spool_full');
        }
        add.run(sample.id, json, bytes, issue);
        if (packetInfo) {
          clearReceipt.run(sample.channel, packetInfo.id);
          const {lastInsertRowid} = addReceipt.run(sample.channel, packetInfo.id, packetInfo.digest);
          trimReceipts.run(lastInsertRowid, MAX_RECEIPTS);
        }
        return issue ?? 'queued';
      });
    },
    nextBatch() {
      let bytes = Buffer.byteLength('{"samples":[]}');
      const batch = [];
      for (const row of pending.all(BATCH_SIZE)) {
        bytes += Buffer.byteLength(row.sample_json) + (batch.length ? 1 : 0);
        if (bytes > REQUEST_BYTES) break;
        batch.push(row);
      }
      return batch;
    },
    accept(rows) {
      transaction(() => {
        for (const row of rows) remove.run(row.seq);
      });
    },
    quarantine(row, reason) {
      mark.run(reason, row.seq);
    },
    resetReceipts: () => clearReceipts.run(),
    usage: () => usage.get(),
    close: () => db.close(),
  };
}
