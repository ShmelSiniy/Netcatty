import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../app/src/main/assets/terminal/terminal-suggestions.js', import.meta.url), 'utf8');
const window = {};
runInNewContext(source, { window });
assert.equal(typeof window.netcattySuggestions.track, 'function');
assert.equal(typeof window.netcattySuggestions.match, 'function');
const module = { exports: {} };
runInNewContext(source, { module });
const { track, match } = module.exports;

const start = { typed: '', tracking: true };
const type = (...chunks) => chunks.reduce(track, start);
const snippets = [{ label: 'List', command: 'ls -la /var/log' }];
const commands = (list, typed) => Array.from(match(list, typed), item => item.command);
const suggested = state => (state.tracking ? commands(snippets, state.typed) : []);
const same = (state, typed, tracking) => {
  assert.equal(state.typed, typed);
  assert.equal(state.tracking, tracking);
};

for (const reset of ['\r', '\n', '\x03', '\x15']) {
  same(type('pwd', reset), '', true);
  assert.deepEqual(suggested(type('pwd', reset, 'ls')), ['ls -la /var/log']);
  assert.deepEqual(suggested(type('\t', reset, 'ls')), ['ls -la /var/log']);
}

same(type('lsx', '\x7f'), 'ls', true);
same(type('lsx', '\b'), 'ls', true);
same(type('a\u{1F600}', '\x7f'), 'a', true);
same(type('\x7f'), '', true);
same(type('\t', '\x7f'), '', false);

same(type('ls', '\x1b[A'), '', false);
same(type('ls', '\x1b[A', 'ls'), '', false);
assert.deepEqual(suggested(type('ls', '\x1b[D', 'ls')), []);
assert.deepEqual(suggested(type('ls', '\x1b[A', '\r', 'ls')), ['ls -la /var/log']);

same(type('r\\n x03'), 'r\\n x03', true);
same(type('a'.repeat(256)), 'a'.repeat(256), true);
same(type('a'.repeat(257)), '', false);
same(type('a'.repeat(257), '\r', 'ls'), 'ls', true);
assert.equal(start.typed, '');
assert.equal(start.tracking, true);

for (const command of ['docker ps -a --filter name=web01', 'Get-ChildItem C:\\Temp', 'df -h /dev/sda1 | grep 9', 'echo "x0f \\n"']) {
  assert.deepEqual(commands([{ command }], command.slice(0, 3)), [command]);
}

for (const command of ['ls\nrm -rf x', 'ls\rrm', 'ls\x00', 'ls\x03 x', 'ls\t-a', 'ls\x1b[A', 'ls\x1f', 'ls\x7f']) {
  assert.deepEqual(commands([{ command }], 'ls'), []);
}

const many = ['one', 'two', 'three', 'four', 'five'].map(name => ({ command: 'git ' + name }));
assert.deepEqual(commands(many, 'git'), ['git one', 'git two', 'git three']);

for (const value of [null, undefined, {}, 'ls -la', 5]) assert.deepEqual(commands(value, 'ls'), []);
assert.deepEqual(commands([null, undefined, 1, 'ls -a', {}, { command: 5 }, { command: null }, { command: 'ls -a' }], 'ls'),
  ['ls -a']);
assert.deepEqual(commands(snippets, 'l'), []);
assert.deepEqual(commands(snippets, ''), []);
assert.deepEqual(commands(snippets, 'ls -la /var/log'), []);
assert.deepEqual(commands(snippets, 'LS'), []);
assert.equal(match([{ command: 'a'.repeat(4096) }], 'aa').length, 1);
assert.equal(match([{ command: 'a'.repeat(4097) }], 'aa').length, 0);
assert.equal(match([{ command: 'a'.repeat(300) }], 'a'.repeat(257)).length, 0);
console.log('terminal suggestions: ok');
