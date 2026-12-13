(() => {
  'use strict';
  if (typeof Terminal !== 'function' || typeof FitAddon !== 'object' ||
      typeof structuredClone !== 'function' || typeof WeakRef !== 'function') {
    NetcattyTerminal.webViewTooOld();
    return;
  }
  const settings = typeof NetcattyTerminal.preferences === 'function'
    ? JSON.parse(NetcattyTerminal.preferences())
    : {};
  const palettes = window.netcattyDesktopThemes || {};
  const theme = Object.hasOwn(palettes, settings.theme)
    ? palettes[settings.theme]
    : {
      background: '#0d1117', foreground: '#c9d1d9', cursor: '#58a6ff',
      selectionBackground: '#264f78', black: '#0d1117', red: '#ff7b72',
      green: '#3fb950', yellow: '#d29922', blue: '#58a6ff', magenta: '#bc8cff',
      cyan: '#39c5cf', white: '#b1bac4', brightBlack: '#6e7681',
      brightRed: '#ffa198', brightGreen: '#56d364', brightYellow: '#e3b341',
      brightBlue: '#79c0ff', brightMagenta: '#d2a8ff', brightCyan: '#56d4dd',
      brightWhite: '#f0f6fc'
    };
  document.body.style.backgroundColor = theme.background;
  const terminal = new Terminal({
    cursorBlink: settings.cursorBlink ?? true,
    cursorStyle: settings.cursorStyle ?? 'block',
    fontFamily: 'monospace',
    fontSize: settings.fontSize ?? 14,
    scrollback: settings.scrollback ?? 10000,
    theme
  });
  const fit = new FitAddon.FitAddon();
  terminal.loadAddon(fit);
  terminal.open(document.getElementById('terminal'));
  terminal.onData(data => NetcattyTerminal.input(data));
  terminal.onResize(size => NetcattyTerminal.resize(size.cols, size.rows));
  window.netcattyWrite = base64 => {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    terminal.write(bytes);
  };
  window.netcattyKey = key => { NetcattyTerminal.input(key); terminal.focus(); };
  document.querySelectorAll('[data-key]').forEach(button => {
    button.addEventListener('click', () => window.netcattyKey(JSON.parse('"' + button.dataset.key + '"')));
  });
  document.getElementById('keyboard').addEventListener('click', () => terminal.focus());
  let frame;
  function refit() {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => { if (terminal.element.clientWidth && terminal.element.clientHeight) fit.fit(); });
  }
  window.addEventListener('resize', refit);
  if (window.visualViewport) window.visualViewport.addEventListener('resize', refit);
  if (window.ResizeObserver) new ResizeObserver(refit).observe(document.getElementById('terminal'));
  fit.fit();
  NetcattyTerminal.ready();
})();
