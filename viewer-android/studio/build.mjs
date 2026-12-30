import { build } from 'esbuild';
import { readFile, writeFile, copyFile, mkdir } from 'node:fs/promises';
import { resolve, join } from 'node:path';

const destination = resolve(process.argv[2]);
const reference = process.argv[3]; // Optional, unmodified extracted ZIP for instrumentation only
await mkdir(destination, {recursive:true});
const read = name => readFile(name, 'utf8');
const output = (name, data) => writeFile(join(destination, name), data);
const css = [];
const licenses = [];
for (const pkg of ['react','react-dom','scheduler','htm','@fontsource-variable/unbounded','@fontsource-variable/jetbrains-mono']) {
  const dir = 'node_modules/'+pkg;
  licenses.push(pkg+'\n'+await read(dir+'/LICENSE'));
  if (!pkg.startsWith('@fontsource-')) continue;
  const faces = await read(dir+'/index.css');
  css.push(faces.replaceAll(" Variable'", "'").replaceAll('./files/', './'));
  for (const [,file] of faces.matchAll(/url\(\.\/files\/([\w.-]+)\)/g)) {
    await copyFile(dir+'/files/'+file, join(destination,file));
  }
}
await output('licenses.txt', licenses.join('\n'));
await output('fonts.css', css.join('\n'));
for (const file of ['studio.css','orbit.css','compact.css','power-watch.svg']) {
  await copyFile(join(reference || '.',file), join(destination,file));
}
const options = {outfile:join(destination,'app.js'), bundle:true, minify:true,
  define:{'process.env.NODE_ENV':'"production"'}, target:'chrome105'};
if (!reference) {
  for (const file of ['index.html','live.css']) await copyFile(file,join(destination,file));
  await build({...options,entryPoints:['app.js']});
  // Reject the mockup's drawer or controls even if reintroduced by a future ZIP import.
  const bundle = await read(options.outfile);
  if (/simulator|Симуляція|\bid[:=]["'](?:capacity|reserve|load)["']|\bclass(?:Name)?[:=]["'](?:availability|sliders|modes)["']/i.test(bundle)) {
    throw new Error('Preview controls found in the production bundle');
  }
} else {
  // Substitute only offline dependencies. Reference is never included in the Viewer APK.
  const original = await read(join(reference,'index.html'));
  const [page, module] = original.split('<script type="module">');
  const js = module.split('</script>')[0].replaceAll(/https:\/\/esm.sh\/([a-z-]+)@[\d.]+/g,'$1');
  await output('index.html', page.replace(/<link rel="preconnect"[\s\S]*?rel="stylesheet" \/>/,
    '<link rel="stylesheet" href="fonts.css">').replace('<script src="./studio.js"></script>', '')+
    '<script defer src="./app.js"></script></body></html>');
  await build({...options,stdin:{contents:await read(join(reference,'studio.js'))+'\n'+js,resolveDir:process.cwd()}});
}
