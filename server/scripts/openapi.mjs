// docs/openapi.json is the canonical document. Never reconstruct it from a
// partial route list. The inventory only protects against accidental deletion.
import {readFileSync, writeFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';
import assert from 'node:assert/strict';

const inventory = {
  get: ['health', 'v1/status', 'v1/events', 'v1/schedule', 'v1/timeline', 'v1/summary', 'v1/analytics',
    'v1/schedule/revisions', 'v1/schedule/archive', 'v1/schedule/stability', 'v1/changes', 'v1/changes/{id}',
    'v1/energy', 'v1/viewer/preferences', 'v1/viewer/location', 'internal/ecoflow/mqtt-credentials',
    ...['status','telemetry','history','events','analytics','autonomy','studio','studio/live','studio/ac']
      .map(route => 'v1/ecoflow/' + route)],
  post: ['v1/events', 'v1/admin/pairing-code', 'v1/admin/schedule', 'v1/viewer/pair', 'v1/viewer/push-token',
    'v1/viewer/test-push', 'v1/viewer/address-lookup', 'internal/ecoflow/relay', 'internal/ecoflow/live',
    'internal/ecoflow/ingest'],
  patch: ['v1/viewer/location', 'v1/viewer/preferences'],
  delete: ['v1/viewer/session', 'v1/viewer/push-token']
};

export function resolveRef(spec, ref) {
  assert.ok(typeof ref === 'string' && ref.startsWith('#/'), 'Expected local reference: ' + ref);
  return ref.slice(2).split('/').reduce((value, part) => {
    const key = decodeURIComponent(part).replace(/~1/g, '/').replace(/~0/g, '~');
    assert.ok(value && Object.hasOwn(value, key), 'Unresolved reference: ' + ref);
    return value[key];
  }, spec);
}

function visit(spec, value, location) {
  if (!value || typeof value !== 'object') return;
  if (Object.hasOwn(value, '$ref')) resolveRef(spec, value.$ref);
  if (Array.isArray(value.required) && value.properties) {
    for (const key of value.required) {
      assert.ok(Object.hasOwn(value.properties, key), location + ' missing property ' + key);
    }
  }
  for (const [name, child] of Object.entries(value)) visit(spec, child, location + '/' + name);
}

function checkSecurity(spec, entries, name) {
  assert.ok(Array.isArray(entries), name + ' missing security');
  for (const entry of entries) {
    for (const key of Object.keys(entry)) {
      assert.ok(Object.hasOwn(spec.components.securitySchemes, key), name + ' unknown security ' + key);
    }
  }
}

// Project invariants, intentionally narrower than a full OpenAPI linter.
export function validate(spec) {
  assert.match(spec.openapi, /^3\.1\./);
  assert.ok(spec.info.title && spec.info.version);
  visit(spec, spec, '#');
  checkSecurity(spec, spec.security, 'Default');
  for (const [method, paths] of Object.entries(inventory)) {
    for (const path of paths) assert.ok(spec.paths['/' + path]?.[method], 'Missing ' + method + ' /' + path);
  }
  for (const [path, item] of Object.entries(spec.paths)) {
    if (path.startsWith('x-')) continue;
    assert.ok(path.startsWith('/'), 'Invalid path ' + path);
    for (const [method, operation] of Object.entries(item)) {
      if (!['get','post','patch','delete','head','options','put','trace'].includes(method)) continue;
      const name = method + ' ' + path;
      checkSecurity(spec, operation.security ?? spec.security, name);
      const params = new Set();
      for (const param of [...(item.parameters ?? []), ...(operation.parameters ?? [])]) {
        const key = param.in + ':' + param.name;
        assert.ok(param.name && param.schema && !params.has(key), name + ' invalid parameter ' + key);
        params.add(key);
        if (param.in === 'path') assert.ok(param.required && path.includes('{' + param.name + '}'), name);
      }
      for (const [, key] of path.matchAll(/\{([^}]+)\}/g)) {
        assert.ok(params.has('path:' + key), name + ' missing parameter ' + key);
      }
      if (['post','patch'].includes(method) && path !== '/v1/admin/pairing-code') {
        const body = operation.requestBody;
        assert.ok(body?.required && body.content['application/json']?.schema, name + ' missing JSON body');
        assert.ok(body['x-max-bytes'] > 0 && operation.responses[413], name + ' missing size limit');
      }
      const codes = Object.keys(operation.responses);
      assert.ok(codes.some(code => /^2\d\d$/.test(code)), name + ' missing success');
      for (const code of codes) {
        if (code.startsWith('x-')) continue;
        const response = operation.responses[code];
        assert.ok(/^[1-5]\d\d$/.test(code) && response.description, name + ' invalid response ' + code);
        if (['204','304'].includes(code)) assert.ok(!response.content, name + ' unexpected response body');
        else assert.ok(response.content?.['application/json']?.schema, name + ' missing JSON response ' + code);
      }
    }
  }
}

export function formatDocument(input) {
  const spec = JSON.parse(input);
  // JSON.parse keeps only the last occurrence. Check object keys in the
  // original valid JSON before formatting can silently erase an operation.
  const keys = [];
  for (const [token] of input.matchAll(/"(?:\\.|[^"\\])*"\s*:?|[{}]/g)) {
    if (token === '{') keys.push(new Set());
    else if (token === '}') keys.pop();
    else if (token.endsWith(':')) {
      const key = JSON.parse(token.slice(0, -1));
      assert.ok(!keys.at(-1).has(key), 'Duplicate key ' + key);
      keys.at(-1).add(key);
    }
  }
  validate(spec);
  return JSON.stringify(spec, null, 2) + '\n';
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const file = new URL('../../docs/openapi.json', import.meta.url);
  const input = readFileSync(file, 'utf8').replaceAll('\r\n', '\n');
  const output = formatDocument(input);
  if (process.argv.includes('--check')) {
    if (input !== output) throw new Error('Run node scripts/openapi.mjs to normalize docs/openapi.json');
  } else if (input !== output) {
    writeFileSync(file, output);
  }
  console.log('OpenAPI contract checked.');
}
