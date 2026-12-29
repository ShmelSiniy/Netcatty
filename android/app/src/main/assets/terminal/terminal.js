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
  const strings = typeof NetcattyTerminal.strings === 'function'
    ? JSON.parse(NetcattyTerminal.strings())
    : {};
  const tr = key => strings[key] || key;
  document.documentElement.lang = strings.language || 'en';
  document.getElementById('terminal').setAttribute('aria-label', tr('Terminal'));
  document.getElementById('suggestions').setAttribute('aria-label', tr('Snippet suggestions'));
  document.title = tr('Terminal');
  const fallbackTheme = {
      background: '#0d1117', foreground: '#c9d1d9', cursor: '#58a6ff',
      selectionBackground: '#264f78', black: '#0d1117', red: '#ff7b72',
      green: '#3fb950', yellow: '#d29922', blue: '#58a6ff', magenta: '#bc8cff',
      cyan: '#39c5cf', white: '#b1bac4', brightBlack: '#6e7681',
      brightRed: '#ffa198', brightGreen: '#56d364', brightYellow: '#e3b341',
      brightBlue: '#79c0ff', brightMagenta: '#d2a8ff', brightCyan: '#56d4dd',
      brightWhite: '#f0f6fc'
  };
  const themeFor = override => Object.hasOwn(palettes, override) ? palettes[override]
    : Object.hasOwn(palettes, settings.theme) ? palettes[settings.theme] : fallbackTheme;
  const theme = themeFor(typeof NetcattyTerminal.themeOverride === 'function'
    ? NetcattyTerminal.themeOverride() : '');
  document.body.style.backgroundColor = theme.background;
  const terminal = new Terminal({
    allowProposedApi: true,
    cursorBlink: settings.cursorBlink ?? true,
    cursorStyle: settings.cursorStyle ?? 'block',
    fontFamily: 'monospace',
    fontSize: settings.fontSize ?? 11,
    cols: settings.cols ?? 80,
    rows: settings.rows ?? 24,
    scrollback: settings.scrollback ?? 10000,
    theme
  });
  const fit = new FitAddon.FitAddon();
  terminal.loadAddon(fit);
  terminal.open(document.getElementById('terminal'));
  const fillStyle = document.createElement('style');
  fillStyle.textContent = window.netcattyColors.css(theme);
  document.head.append(fillStyle);
  const modifiers = { ctrl: false, alt: false };
  window.netcattyModifier = name => {
    if (name !== 'ctrl' && name !== 'alt') return;
    modifiers[name] = !modifiers[name];
    NetcattyTerminal.modifiers(modifiers.ctrl, modifiers.alt);
    terminal.focus();
  };
  const suggestions = document.getElementById('suggestions');
  let typed = '';
  let tracking = true;
  function suggestionsAllowed() {
    return tracking && terminal.buffer.active.type === 'normal';
  }
  function showSuggestions() {
    suggestions.replaceChildren();
    if (suggestionsAllowed()) {
      let snippets = [];
      try { snippets = JSON.parse(NetcattyTerminal.snippets()); } catch (_) { /* no saved snippets */ }
      window.netcattySuggestions.match(snippets, typed)
        .forEach(item => {
          const button = document.createElement('button');
          button.type = 'button';
          button.textContent = (typeof item.label === 'string' ? item.label : tr('Snippet')) + ': ' + item.command;
          button.addEventListener('click', () => {
            if (!suggestionsAllowed() || !item.command.startsWith(typed)) return;
            const remainder = item.command.slice(typed.length);
            NetcattyTerminal.input(remainder);
            typed = item.command;
            showSuggestions();
            terminal.focus();
          });
          button.addEventListener('pointerdown', event => event.preventDefault());
          suggestions.appendChild(button);
        });
    }
    const hidden = suggestions.childElementCount === 0;
    if (suggestions.hidden !== hidden) {
      suggestions.hidden = hidden;
      refit();
    }
  }
  function sendInput(data, applyModifiers = true) {
    if (applyModifiers && modifiers.ctrl && !data.startsWith('\x1b')) {
      data = Array.from(data, char => {
        if (char.length !== 1) return char;
        const code = char.toUpperCase().charCodeAt(0);
        if (code >= 64 && code <= 95) return String.fromCharCode(code - 64);
        if (char === ' ') return '\x00';
        if (char === '?') return '\x7f';
        return char;
      }).join('');
    }
    if (applyModifiers && modifiers.alt) data = '\x1b' + data;
    NetcattyTerminal.input(data);
    ({ typed, tracking } = window.netcattySuggestions.track({ typed, tracking }, data));
    showSuggestions();
  }
  terminal.buffer.onBufferChange(showSuggestions);
  // Composition can already be in progress when the toolbar modifier is enabled.
  let composed = '';
  let handledComposition = false;
  let suppressCommit = null;
  const input = terminal.textarea;
  input.addEventListener('compositionstart', () => {
    composed = '';
    handledComposition = false;
    suppressCommit = null;
  }, true);
  function updateComposition(value) {
    if ((handledComposition || modifiers.ctrl || modifiers.alt) && value.startsWith(composed)) {
      const added = value.slice(composed.length);
      if (added) {
        if (!handledComposition && composed) sendInput(composed, false);
        handledComposition = true;
        sendInput(added);
      }
    }
    composed = value;
  }
  input.addEventListener('compositionupdate', event => updateComposition(event.data || ''), true);
  input.addEventListener('compositionend', event => {
    updateComposition(event.data || '');
    if (handledComposition && composed) {
      const value = composed;
      suppressCommit = value;
      // xterm emits the commit in a deferred composition callback.
      setTimeout(() => { if (suppressCommit === value) suppressCommit = null; }, 250);
    }
    handledComposition = false;
    composed = '';
  }, true);
  let userData = false;
  let replaying = false;
  const coreService = terminal._core && terminal._core.coreService;
  const tracksUserInput = Boolean(coreService && typeof coreService.onUserInput === 'function');
  if (tracksUserInput) coreService.onUserInput(() => { userData = true; });
  terminal.onData(data => {
    const fromUser = !tracksUserInput || userData;
    userData = false;
    if (!fromUser) {
      if (replaying) return;
      if (typeof NetcattyTerminal.reply === 'function') {
        NetcattyTerminal.reply(data);
        return;
      }
    }
    if (handledComposition) return;
    if (suppressCommit !== null && data.startsWith(suppressCommit)) {
      data = data.slice(suppressCommit.length);
    }
    suppressCommit = null;
    if (data) sendInput(data);
  });
  terminal.onResize(size => NetcattyTerminal.resize(size.cols, size.rows));
  // Decorations operate on rendered cells and never modify the SSH byte stream.
  let addressDecorations = [];
  let addressTimer;
  const addressPattern = /\b(?:\d{1,3}(?:\.\d{1,3}){3}|(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63})\b/gi;
  function refreshAddresses() {
    addressTimer = undefined;
    for (const decoration of addressDecorations) {
      decoration.dispose();
    }
    addressDecorations = [];
    const buffer = terminal.buffer.active;
    if (buffer.type !== 'normal') return;
    const cursor = buffer.baseY + buffer.cursorY;
    for (let y = buffer.viewportY; y < buffer.viewportY + terminal.rows; y++) {
      const line = buffer.getLine(y);
      if (!line) continue;
      let text = '';
      const columns = [];
      for (let x = 0; x < terminal.cols; x++) {
        const cell = line.getCell(x);
        if (!cell || cell.getWidth() === 0) continue;
        const chars = cell.getChars() || ' ';
        for (let i = 0; i < chars.length; i++) columns.push(x);
        text += chars;
      }
      addressPattern.lastIndex = 0;
      let match;
      while ((match = addressPattern.exec(text)) !== null) {
        const value = match[0];
        if (/^[\d.]+$/.test(value) && (!/^\d+(?:\.\d+){3}$/.test(value)
            || value.split('.').some(part => Number(part) > 255))) continue;
        const start = columns[match.index];
        const end = columns[match.index + value.length - 1];
        const marker = terminal.registerMarker(y - cursor);
        if (!marker) continue;
        const decoration = terminal.registerDecoration({
          marker, x: start, width: end - start + 1,
          foregroundColor: '#58a6ff', layer: 'top'
        });
        if (decoration) {
          decoration.onDispose(() => marker.dispose());
          addressDecorations.push(decoration);
        } else marker.dispose();
      }
    }
  }
  function scheduleAddressRefresh() {
    if (addressTimer === undefined) addressTimer = setTimeout(refreshAddresses, 120);
  }
  terminal.onScroll(scheduleAddressRefresh);
  terminal.onResize(scheduleAddressRefresh);
  window.netcattyWrite = base64 => {
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    terminal.write(bytes, scheduleAddressRefresh);
  };
  window.netcattyReplayBegin = () => { replaying = true; };
  window.netcattyReplayEnd = () => terminal.write('', () => { replaying = false; });
  window.netcattyAiContext = () => {
    const buffer = terminal.buffer.active;
    const lines = [];
    const end = Math.min(buffer.length, buffer.viewportY + terminal.rows);
    for (let i = buffer.viewportY; i < end; i++) {
      const line = buffer.getLine(i);
      if (line) lines.push(line.translateToString(true));
    }
    return lines.join('\n').slice(-12000);
  };
  window.netcattyCaptureAiContext = requestId => {
    // xterm.write is asynchronous; its callback runs after earlier writes are rendered.
    terminal.write('', () => NetcattyTerminal.aiContext(requestId, window.netcattyAiContext()));
  };
  window.netcattyFocus = () => terminal.focus();
  window.netcattySetTheme = override => {
    const next = themeFor(override);
    terminal.options.theme = next;
    fillStyle.textContent = window.netcattyColors.css(next);
    document.body.style.backgroundColor = next.background;
    NetcattyTerminal.palette(String(next.background), String(next.foreground), String(next.cursor));
  };
  window.netcattyPaste = text => { terminal.paste(text); terminal.focus(); };
  window.netcattyPress = (kind, value) => {
    if (composed && !handledComposition) {
      sendInput(composed, false);
      handledComposition = true;
    }
    if (kind === 'key') {
      const data = window.netcattyKeys.encodeKey(value, modifiers,
        terminal.modes.applicationCursorKeysMode);
      if (data) sendInput(data, false);
    } else if (kind === 'text') {
      sendInput(value);
    } else if (kind === 'raw') {
      sendInput(value, false);
    }
    terminal.focus();
  };
  let frame;
  let sizeHeld = false;
  const measurable = () => terminal.element.clientWidth >= 40 && terminal.element.clientHeight >= 20;
  function refit() {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => {
      if (!sizeHeld && measurable()) fit.fit();
    });
  }
  window.netcattyHoldSize = hold => {
    sizeHeld = hold === true;
    if (!sizeHeld) refit();
  };
  window.netcattySetFontSize = size => {
    if (!Number.isInteger(size) || size < 8 || size > 32) return;
    terminal.options.fontSize = size;
    refit();
  };
  const terminalArea = document.getElementById('terminal');
  const screen = terminal.element.querySelector('.xterm-screen');
  const selectionLayer = document.createElement('div');
  selectionLayer.className = 'terminal-selection';
  selectionLayer.hidden = true;
  terminalArea.append(selectionLayer);

  const selectionMenu = document.createElement('div');
  selectionMenu.className = 'terminal-selection-menu';
  selectionLayer.append(selectionMenu);
  function menuButton(label, action) {
    const button = document.createElement('button');
    button.type = 'button';
    button.textContent = label;
    button.addEventListener('click', action);
    button.addEventListener('touchend', event => {
      event.preventDefault();
      const touch = event.changedTouches[0];
      if (touch && button.contains(document.elementFromPoint(touch.clientX, touch.clientY))) {
        button.click();
      }
    }, { passive: false });
    selectionMenu.append(button);
    return button;
  }
  const copy = menuButton(tr('Copy'), () => {
    const text = terminal.getSelection();
    if (text) NetcattyTerminal.copyText(text);
    closeSelection();
  });
  menuButton(tr('Paste'), () => {
    closeSelection();
    NetcattyTerminal.pasteText();
  });

  let menuAnchor;
  let dragging = false;
  function closeSelection() {
    menuAnchor = undefined;
    selectionLayer.hidden = true;
    terminal.clearSelection();
  }

  function cellAt(x, y, edge = false) {
    const rect = screen.getBoundingClientRect();
    const col = (x - rect.left) * terminal.cols / rect.width;
    const row = Math.max(0, Math.min(terminal.rows - 1,
      Math.floor((y - rect.top) * terminal.rows / rect.height)));
    return {
      x: Math.max(0, Math.min(terminal.cols - (edge ? 0 : 1),
        edge ? Math.round(col) : Math.floor(col))),
      y: terminal.buffer.active.viewportY + row
    };
  }

  function openSelection(x, y) {
    const cell = cellAt(x, y);
    const line = terminal.buffer.active.getLine(cell.y);
    const chars = column => line?.getCell(column)?.getChars() || '';
    let start = cell.x;
    if (line?.getCell(start)?.getWidth() === 0 && start) start--;
    let end = start + Math.max(1, line?.getCell(start)?.getWidth() || 1);
    if (/[^\s]/.test(chars(start))) {
      while (start > 0) {
        const previous = line.getCell(start - 1)?.getWidth() === 0 ? start - 2 : start - 1;
        if (previous < 0 || !/[^\s]/.test(chars(previous))) break;
        start = previous;
      }
      while (end < terminal.cols && /[^\s]/.test(chars(end))) {
        end += Math.max(1, line.getCell(end)?.getWidth() || 1);
      }
    }
    menuAnchor = { x, y };
    terminal.select(start, cell.y, end - start);
    updateSelection();
  }

  function makeHandle(edge, label) {
    const handle = document.createElement('button');
    handle.type = 'button';
    handle.className = 'terminal-selection-handle ' + edge;
    handle.setAttribute('aria-label', label);
    selectionLayer.append(handle);
    let offsetX, offsetY;
    handle.addEventListener('pointerdown', event => {
      event.preventDefault();
      event.stopPropagation();
      handle.setPointerCapture(event.pointerId);
      const rect = handle.getBoundingClientRect();
      offsetX = event.clientX - (edge === 'start' ? rect.right : rect.left);
      offsetY = event.clientY - (rect.top - screen.getBoundingClientRect().height / terminal.rows / 2);
      dragging = true;
      updateSelection();
    });
    handle.addEventListener('pointermove', event => {
      if (!handle.hasPointerCapture(event.pointerId)) return;
      const selection = terminal.getSelectionPosition();
      if (!selection) return;
      const index = cell => cell.y * terminal.cols + cell.x;
      const fixed = index(selection[edge === 'start' ? 'end' : 'start']);
      const moved = index(cellAt(event.clientX - offsetX, event.clientY - offsetY, true));
      const start = edge === 'start' ? Math.min(fixed - 1, moved) : fixed;
      const end = edge === 'end' ? Math.max(fixed + 1, moved) : fixed;
      terminal.select(start % terminal.cols, Math.floor(start / terminal.cols), end - start);
      updateSelection();
    });
    handle.addEventListener('lostpointercapture', () => {
      dragging = false;
      updateSelection();
    });
    return handle;
  }
  const startHandle = makeHandle('start', tr('Selection start'));
  const endHandle = makeHandle('end', tr('Selection end'));

  function updateSelection() {
    selectionLayer.hidden = !menuAnchor;
    if (!menuAnchor) return;
    const selection = terminal.getSelectionPosition();
    const rect = screen.getBoundingClientRect();
    const layer = selectionLayer.getBoundingClientRect();
    const viewport = terminal.buffer.active.viewportY;
    const rowHeight = rect.height / terminal.rows;
    function place(handle, point) {
      const row = point ? point.y - viewport : -1;
      handle.hidden = row < 0 || row >= terminal.rows;
      if (handle.hidden) return;
      handle.style.left = Math.max(14, Math.min(layer.width - 14,
        rect.left - layer.left + point.x * rect.width / terminal.cols)) + 'px';
      handle.style.top = (rect.top - layer.top + (row + 1) * rowHeight) + 'px';
    }
    place(startHandle, selection?.start);
    // An exclusive endpoint at column zero belongs visually to the preceding row.
    const end = selection?.end;
    place(endHandle, end?.x === 0 ? { x: terminal.cols, y: end.y - 1 } : end);
    copy.disabled = !terminal.getSelection();
    selectionMenu.hidden = dragging;
    if (dragging) return;
    const anchorX = startHandle.hidden ? menuAnchor.x - layer.left : parseFloat(startHandle.style.left);
    const anchorY = startHandle.hidden ? menuAnchor.y - layer.top : parseFloat(startHandle.style.top) - rowHeight;
    const width = selectionMenu.offsetWidth;
    const height = selectionMenu.offsetHeight;
    selectionMenu.style.left = Math.max(0, Math.min(layer.width - width, anchorX - width / 2)) + 'px';
    selectionMenu.style.top = Math.max(0, Math.min(layer.height - height,
      anchorY >= height + 6 ? anchorY - height - 6 : anchorY + rowHeight + 20)) + 'px';
  }
  terminal.onScroll(updateSelection);
  terminal.onSelectionChange(updateSelection);
  terminal.onResize(closeSelection);
  terminalArea.addEventListener('pointerdown', event => {
    if (menuAnchor && !selectionLayer.contains(event.target)) closeSelection();
  }, true);

  let hold;
  let holdOpened = false;
  function cancelTextHold() {
    if (hold) clearTimeout(hold.timer);
    hold = undefined;
  }
  terminalArea.addEventListener('touchstart', event => {
    cancelTextHold();
    holdOpened = false;
    if (selectionLayer.contains(event.target) || event.touches.length !== 1) return;
    const { clientX, clientY } = event.touches[0];
    hold = { clientX, clientY, timer: setTimeout(() => {
      hold = undefined;
      holdOpened = true;
      openSelection(clientX, clientY);
    }, 500) };
  }, { passive: true });
  terminalArea.addEventListener('touchmove', event => {
    if (!hold) return;
    const touch = event.touches[0];
    if (event.touches.length !== 1 ||
        Math.hypot(touch.clientX - hold.clientX, touch.clientY - hold.clientY) > 10) {
      cancelTextHold();
    }
  }, { passive: true });
  terminalArea.addEventListener('touchend', event => {
    cancelTextHold();
    if (holdOpened && event.cancelable) event.preventDefault();
  }, { capture: true, passive: false });
  terminalArea.addEventListener('touchcancel', cancelTextHold);
  terminalArea.addEventListener('contextmenu', event => {
    event.preventDefault();
    cancelTextHold();
    if (!holdOpened && !selectionLayer.contains(event.target)) {
      holdOpened = true;
      openSelection(event.clientX, event.clientY);
    }
  });
  terminalArea.addEventListener('mousedown', () => { holdOpened = false; });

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
  function endPinch() {
    if (pinch && terminal.options.fontSize !== pinch.fontSize &&
        typeof NetcattyTerminal.fontSize === 'function') {
      NetcattyTerminal.fontSize(terminal.options.fontSize);
    }
    pinch = null;
  }
  terminalArea.addEventListener('touchend', event => {
    if (event.touches.length < 2) endPinch();
  });
  terminalArea.addEventListener('touchcancel', endPinch);
  window.addEventListener('resize', refit);
  if (window.visualViewport) window.visualViewport.addEventListener('resize', refit);
  if (window.ResizeObserver) new ResizeObserver(refit).observe(document.getElementById('terminal'));
  if (measurable()) fit.fit();
  NetcattyTerminal.palette(String(theme.background), String(theme.foreground), String(theme.cursor));
  NetcattyTerminal.ready();
})();
