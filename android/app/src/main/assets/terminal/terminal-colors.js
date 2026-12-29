(() => {
  'use strict';

  // Red and blue are picked as text colours, but full-screen programs also fill
  // dialogs and panels with them behind light text.
  const filled = { 1: 'red', 4: 'blue' };
  // Dark text (black, bright black and default background) and the block cursor keep their colours.
  const kept = ['fg-0', 'fg-8', 'fg-16', 'fg-257', 'cursor-block']
    .map(name => ':not(.xterm-' + name + ')').join('');

  function parse(colour) {
    return /^#[0-9a-f]{6}$/i.test(colour)
      ? [1, 3, 5].map(at => parseInt(colour.slice(at, at + 2), 16)) : null;
  }

  function luminance(rgb) {
    return rgb.map(value => {
      value /= 255;
      return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    }).reduce((sum, value, i) => sum + value * [0.2126, 0.7152, 0.0722][i], 0);
  }

  function contrast(a, b) {
    const [low, high] = [luminance(a), luminance(b)].sort((x, y) => x - y);
    return (high + 0.05) / (low + 0.05);
  }

  // Darker fills for a dark theme, keyed by ANSI index, where its white is hard to read on them.
  function backgrounds(theme) {
    const result = {};
    const page = parse(theme.background);
    const text = parse(theme.white);
    if (!page || !text || luminance(page) >= 0.2) return result;
    for (const [index, name] of Object.entries(filled)) {
      const colour = parse(theme[name]);
      if (!colour || contrast(text, colour) >= 4.5) continue;
      let dark = colour;
      for (let scale = 0.98; scale > 0.2 && contrast(text, dark) < 6; scale -= 0.02) {
        dark = colour.map(value => Math.round(value * scale));
      }
      result[index] = '#' + dark.map(value => value.toString(16).padStart(2, '0')).join('');
    }
    return result;
  }

  // Selected cells carry an inline background, so it still wins without !important.
  function css(theme) {
    return Object.entries(backgrounds(theme)).map(([index, colour]) =>
      '#terminal .xterm-rows .xterm-bg-' + index + kept + ' { background-color: ' + colour + '; }').join('\n');
  }

  if (typeof window !== 'undefined') window.netcattyColors = { backgrounds, css };
  if (typeof module === 'object' && module.exports) module.exports = { backgrounds, css };
})();
