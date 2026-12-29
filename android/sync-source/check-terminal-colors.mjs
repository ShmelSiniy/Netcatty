import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const read = name => readFileSync(new URL('../app/src/main/assets/terminal/' + name, import.meta.url), 'utf8');
const source = read('terminal-colors.js');
const window = {};
runInNewContext(source, { window });
assert.equal(typeof window.netcattyColors.css, 'function');
const module = { exports: {} };
runInNewContext(source, { module });
const { backgrounds, css } = module.exports;

const rgb = colour => [1, 3, 5].map(at => parseInt(colour.slice(at, at + 2), 16));
const luminance = colour => rgb(colour).map(v => (v /= 255) <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
  .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
const contrast = (a, b) => (Math.max(luminance(a), luminance(b)) + 0.05) / (Math.min(luminance(a), luminance(b)) + 0.05);

const dark = { background: '#0d1117', white: '#b1bac4', blue: '#58a6ff', red: '#ff7b72' };
assert.deepEqual(Object.keys(backgrounds(dark)), ['1', '4']);
for (const fill of Object.values(backgrounds(dark))) assert.ok(contrast(dark.white, fill) >= 6);
assert.match(css(dark), /\.xterm-bg-4:not\(\.xterm-fg-0\)/);
assert.ok(!css(dark).includes('!important'));
assert.equal(css({ ...dark, background: '#ffffff' }), '');
assert.deepEqual(Object.keys(backgrounds({ ...dark, blue: '#000080' })), ['1']);
for (const bad of [undefined, '#fff', 'rgb(0,0,0)', '#58a6ff80', 5]) {
  assert.equal(css({ ...dark, background: bad }), '');
  assert.equal(css({ ...dark, white: bad }), '');
  assert.deepEqual(Object.keys(backgrounds({ ...dark, blue: bad })), ['1']);
}

const themes = {};
runInNewContext(read('desktop-themes.js'), { window: themes });
// Their white is too dim even against black for darkening alone to reach 4.5.
const dim = ['system-remedy-tilted-dark', 'system-vaporizer-turquoise-dark'];
let count = 0;
for (const [id, theme] of Object.entries(themes.netcattyDesktopThemes)) {
  if (luminance(theme.background) >= 0.2) {
    assert.equal(css(theme), '', id);
    continue;
  }
  const fills = backgrounds(theme);
  for (const [index, name] of [[1, 'red'], [4, 'blue']]) {
    const reached = contrast(theme.white, fills[index] ?? theme[name]);
    assert.ok(reached >= (dim.includes(id) ? 2 : 4.5), id + ' ' + name);
  }
  count++;
}
assert.ok(count > 0);
console.log('terminal colors: ok (' + count + ' dark themes)');
