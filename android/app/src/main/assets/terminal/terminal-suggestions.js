(() => {
  'use strict';

  function track({ typed, tracking }, data) {
    for (const char of data) {
      if (char === '\r' || char === '\n' || char === '\x03' || char === '\x15') {
        typed = '';
        tracking = true;
      } else if (char === '\x7f' || char === '\b') {
        if (tracking) typed = Array.from(typed).slice(0, -1).join('');
      } else if (char < ' ') {
        typed = '';
        tracking = false;
      } else if (tracking) {
        typed += char;
        if (typed.length > 256) {
          typed = '';
          tracking = false;
        }
      }
    }
    return { typed, tracking };
  }

  function match(snippets, typed) {
    if (!Array.isArray(snippets) || typed.length < 2 || typed.length > 256) return [];
    return snippets.filter(item => item && typeof item.command === 'string'
        && item.command.length > typed.length && item.command.length <= 4096
        && !/[\x00-\x1f\x7f]/.test(item.command) && item.command.startsWith(typed))
      .slice(0, 3);
  }

  if (typeof window !== 'undefined') window.netcattySuggestions = { track, match };
  if (typeof module === 'object' && module.exports) module.exports = { track, match };
})();
