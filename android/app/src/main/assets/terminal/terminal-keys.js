(() => {
  'use strict';
  const cursorKeys = { up: 'A', down: 'B', right: 'C', left: 'D', home: 'H', end: 'F' };
  const functionKeys = { f1: 'P', f2: 'Q', f3: 'R', f4: 'S' };
  const tildeKeys = {
    insert: 2, delete: 3, pageup: 5, pagedown: 6,
    f5: 15, f6: 17, f7: 18, f8: 19, f9: 20, f10: 21, f11: 23, f12: 24
  };
  const plainKeys = { tab: '\t', enter: '\r', escape: '\x1b', 'shift+tab': '\x1b[Z' };
  const has = (table, name) => Object.prototype.hasOwnProperty.call(table, name);

  function encodeKey(name, { ctrl = false, alt = false } = {}, applicationCursor = false) {
    const modifier = 1 + (alt ? 2 : 0) + (ctrl ? 4 : 0);
    if (has(cursorKeys, name)) {
      if (modifier > 1) return '\x1b[1;' + modifier + cursorKeys[name];
      return (applicationCursor ? '\x1bO' : '\x1b[') + cursorKeys[name];
    }
    if (has(functionKeys, name)) {
      return modifier > 1 ? '\x1b[1;' + modifier + functionKeys[name] : '\x1bO' + functionKeys[name];
    }
    if (has(tildeKeys, name)) {
      return '\x1b[' + tildeKeys[name] + (modifier > 1 ? ';' + modifier : '') + '~';
    }
    if (has(plainKeys, name)) return (alt ? '\x1b' : '') + plainKeys[name];
    return null;
  }

  if (typeof window !== 'undefined') window.netcattyKeys = { encodeKey };
  if (typeof module === 'object' && module.exports) module.exports = { encodeKey };
})();
