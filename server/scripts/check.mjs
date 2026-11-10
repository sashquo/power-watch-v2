import {readdirSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
for(const name of readdirSync(new URL('../src/',import.meta.url)).filter(n=>n.endsWith('.js')))execFileSync(process.execPath,['--check',new URL('../src/'+name,import.meta.url).pathname.replace(/^\/(\w:)/,'$1')],{stdio:'inherit'});
console.log('Worker JavaScript syntax checked.');
