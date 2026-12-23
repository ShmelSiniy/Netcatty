import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../app/src/main/assets/terminal/terminal-keys.js', import.meta.url), 'utf8');
const window = {};
runInNewContext(source, { window });
const module = { exports: {} };
runInNewContext(source, { module });
assert.equal(typeof window.netcattyKeys.encodeKey, 'function');
const { encodeKey } = module.exports;
const none = { ctrl: false, alt: false };
const ctrl = { ctrl: true, alt: false };
const alt = { ctrl: false, alt: true };
const both = { ctrl: true, alt: true };

for (const [name, final] of [['up', 'A'], ['down', 'B'], ['right', 'C'], ['left', 'D'], ['home', 'H'], ['end', 'F']]) {
  assert.equal(encodeKey(name, none, false), `\x1b[${final}`);
  assert.equal(encodeKey(name, none, true), `\x1bO${final}`);
  assert.equal(encodeKey(name, alt, true), `\x1b[1;3${final}`);
  assert.equal(encodeKey(name, ctrl, false), `\x1b[1;5${final}`);
  assert.equal(encodeKey(name, both, true), `\x1b[1;7${final}`);
}
for (const [name, code] of [['insert', 2], ['delete', 3], ['pageup', 5], ['pagedown', 6], ['f5', 15], ['f6', 17],
  ['f7', 18], ['f8', 19], ['f9', 20], ['f10', 21], ['f11', 23], ['f12', 24]]) {
  assert.equal(encodeKey(name, none, true), `\x1b[${code}~`);
  assert.equal(encodeKey(name, ctrl, false), `\x1b[${code};5~`);
}
for (const [name, final] of [['f1', 'P'], ['f2', 'Q'], ['f3', 'R'], ['f4', 'S']]) {
  assert.equal(encodeKey(name, none, false), `\x1bO${final}`);
  assert.equal(encodeKey(name, alt, false), `\x1b[1;3${final}`);
}
for (const [name, value] of [['tab', '\t'], ['enter', '\r'], ['escape', '\x1b'], ['shift+tab', '\x1b[Z']]) {
  assert.equal(encodeKey(name, none, false), value);
  assert.equal(encodeKey(name, ctrl, false), value);
  assert.equal(encodeKey(name, alt, false), `\x1b${value}`);
}
assert.equal(encodeKey('up'), '\x1b[A');
assert.equal(encodeKey('unknown', none, false), null);
assert.equal(encodeKey('toString', none, false), null);
console.log('terminal key encoding: ok');
