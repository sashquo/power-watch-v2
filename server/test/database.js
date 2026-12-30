import { DatabaseSync } from 'node:sqlite';
import { readFileSync,readdirSync } from 'node:fs';
export class TestDB {
  constructor(){this.queries=0;this.db=new DatabaseSync(':memory:');for(const f of readdirSync(new URL('../migrations/',import.meta.url)).sort())this.db.exec(readFileSync(new URL('../migrations/'+f,import.meta.url),'utf8'));}
  prepare(sql){this.queries++;const db=this.db;let args=[];return {async execute(){return /^\s*(?:SELECT|WITH\b)/i.test(sql)?this.all():this.run();},bind(...v){if(v.length>100)throw new Error('D1 parameter limit exceeded');for(const match of sql.matchAll(/\b(?:LIKE|GLOB)\s*\?/gi)){const index=(sql.slice(0,match.index).match(/\?/g)||[]).length;if(typeof v[index]==='string'&&Buffer.byteLength(v[index])>50)throw new Error('D1 LIKE/GLOB pattern limit exceeded');}args=v;return this;},async first(){return db.prepare(sql).get(...args)??null;},async all(){return {results:db.prepare(sql).all(...args)};},async run(){return {meta:{changes:db.prepare(sql).run(...args).changes}};}};}
  async batch(stmts){this.db.exec('BEGIN');try{const r=[];for(const s of stmts)r.push(await s.execute());this.db.exec('COMMIT');return r;}catch(e){this.db.exec('ROLLBACK');throw e;}}
  get events(){return new Map(this.db.prepare('SELECT * FROM events').all().map(e=>[e.event_id,e]));}
  get notices(){return new Map(this.db.prepare('SELECT * FROM notification_log').all().map(e=>[e.notification_key,e]));}
}
