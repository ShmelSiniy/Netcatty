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
  const modifiers = { ctrl: false, alt: false };
  function updateModifiers() {
    for (const name of ['ctrl', 'alt']) {
      document.getElementById(name).setAttribute('aria-pressed', String(modifiers[name]));
    }
  }
  for (const name of ['ctrl', 'alt']) {
    document.getElementById(name).addEventListener('click', () => {
      modifiers[name] = !modifiers[name];
      updateModifiers();
      terminal.focus();
    });
  }
  const suggestions = document.getElementById('suggestions');
  let typed = '';
  let tracking = true;
  function showSuggestions() {
    suggestions.replaceChildren();
    if (tracking && typed.length >= 2 && typed.length <= 256) {
      let snippets = [];
      try { snippets = JSON.parse(NetcattyTerminal.snippets()); } catch (_) { /* no saved snippets */ }
      if (!Array.isArray(snippets)) snippets = [];
      snippets.filter(item => item && typeof item.command === 'string'
          && item.command.length > typed.length && item.command.length <= 4096
          && !/[\\x00-\\x1f\\x7f]/.test(item.command) && item.command.startsWith(typed))
        .slice(0, 3).forEach(item => {
          const button = document.createElement('button');
          button.type = 'button';
          button.textContent = (typeof item.label === 'string' ? item.label : 'Snippet') + ': ' + item.command;
          button.addEventListener('click', () => {
            if (!tracking || !item.command.startsWith(typed)) return;
            const remainder = item.command.slice(typed.length);
            NetcattyTerminal.input(remainder);
            typed = item.command;
            showSuggestions();
            terminal.focus();
          });
          suggestions.appendChild(button);
        });
    }
    const hidden = suggestions.childElementCount === 0;
    if (suggestions.hidden !== hidden) {
      suggestions.hidden = hidden;
      refit();
    }
  }
  function sendInput(data) {
    if (modifiers.ctrl && data.length === 1) {
      const code = data.toUpperCase().charCodeAt(0);
      if (code >= 64 && code <= 95) data = String.fromCharCode(code - 64);
      else if (data === ' ') data = '\x00';
      else if (data === '?') data = '\x7f';
    }
    if (modifiers.alt) data = '\x1b' + data;
    modifiers.ctrl = false;
    modifiers.alt = false;
    updateModifiers();
    NetcattyTerminal.input(data);
    for (const char of data) {
      if (char === '\\r' || char === '\\n' || char === '\\x03') {
        typed = '';
        tracking = true;
      } else if (char === '\\x7f' || char === '\\b') {
        if (tracking) typed = Array.from(typed).slice(0, -1).join('');
      } else if (char < ' ' || char === '\\x7f') {
        typed = '';
        tracking = false;
      } else if (tracking) {
        typed += char;
        if (typed.length > 256) { typed = ''; tracking = false; }
      }
    }
    showSuggestions();

  }
  terminal.onData(sendInput);
  terminal.onResize(size => NetcattyTerminal.resize(size.cols, size.rows));
  window.netcattyWrite = base64 => {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    terminal.write(bytes);
  };
  window.netcattyPaste = text => { terminal.paste(text); terminal.focus(); };
  window.netcattyKey = key => { sendInput(key); terminal.focus(); };
  document.querySelectorAll('[data-key]').forEach(button => {
    button.addEventListener('click', () => window.netcattyKey(JSON.parse('"' + button.dataset.key + '"')));
  });
  document.getElementById('keyboard').addEventListener('click', () => terminal.focus());
  let frame;
  function refit() {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => { if (terminal.element.clientWidth && terminal.element.clientHeight) fit.fit(); });
  }
  const terminalArea = document.getElementById('terminal');
  let pinch = null;
  function distance(touches) {
    return Math.hypot(touches[0].clientX - touches[1].clientX,
      touches[0].clientY - touches[1].clientY);
  }
  terminalArea.addEventListener('touchstart', event => {
    if (event.touches.length === 2) {
      pinch = { distance: distance(event.touches), fontSize: terminal.options.fontSize };
      event.preventDefault();
    }
  }, { passive: false });
  terminalArea.addEventListener('touchmove', event => {
    if (!pinch || event.touches.length !== 2 || !pinch.distance) return;
    event.preventDefault();
    const fontSize = Math.max(8, Math.min(32,
      Math.round(pinch.fontSize * distance(event.touches) / pinch.distance)));
    if (fontSize !== terminal.options.fontSize) {
      terminal.options.fontSize = fontSize;
      refit();
    }
  }, { passive: false });
  terminalArea.addEventListener('touchend', event => {
    if (event.touches.length < 2) pinch = null;
  });
  terminalArea.addEventListener('touchcancel', () => { pinch = null; });
  window.addEventListener('resize', refit);
  if (window.visualViewport) window.visualViewport.addEventListener('resize', refit);
  if (window.ResizeObserver) new ResizeObserver(refit).observe(document.getElementById('terminal'));
  fit.fit();
  NetcattyTerminal.ready();
})();
