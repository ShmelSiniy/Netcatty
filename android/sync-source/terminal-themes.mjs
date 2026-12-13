import { TERMINAL_THEMES } from '../../infrastructure/config/terminalThemes.ts';

window.netcattyDesktopThemes = Object.fromEntries(TERMINAL_THEMES.map(({ id, colors }) => {
  const { selection, ...palette } = colors;
  return [id, { ...palette, selectionBackground: selection }];
}));
