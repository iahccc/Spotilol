const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const INJECTIONS_DIR = path.resolve(
  __dirname,
  '../app/src/main/java/com/project/lol/webview/injections'
);

function readInjectionSource(file) {
  return fs.readFileSync(path.join(INJECTIONS_DIR, file), 'utf8');
}

function extractInjection(file) {
  const source = readInjectionSource(file);
  const single = source.match(/const val CONTENT\s*=\s*"""([\s\S]*?)"""/);
  if (single) return single[1];
  const parts = [...source.matchAll(/private const val PART_\d+\s*=\s*"""([\s\S]*?)"""/g)].map(
    (m) => m[1]
  );
  assert.ok(parts.length > 0, `Missing JS injection in ${file}`);
  return parts.join('');
}

module.exports = { INJECTIONS_DIR, readInjectionSource, extractInjection };
