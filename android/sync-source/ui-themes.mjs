import { readFileSync, writeFileSync } from 'node:fs';

const source = readFileSync(new URL('../../infrastructure/config/uiThemes.ts', import.meta.url), 'utf8');
const darkStart = source.indexOf('export const CORE_DARK_UI_THEMES');
const lightStart = source.indexOf('export const CORE_LIGHT_UI_THEMES');
const rows = { light: [], dark: [] };
const pattern = /defineUiTheme\(\s*"([^"]+)",\s*"([^"]+)",\s*\{([^}]*)\}/g;
for (const match of source.matchAll(pattern)) {
  if (match.index < lightStart) continue;
  const tokens = Object.fromEntries([...match[3].matchAll(/(\w+):\s*"([^"]*)"/g)].map((item) => [item[1], item[2]]));
  rows[match.index < darkStart ? 'light' : 'dark'].push([
    match[1], match[2], tokens.background, tokens.foreground, tokens.card, tokens.primary,
    tokens.primaryForeground, tokens.secondary, tokens.mutedForeground, tokens.destructive,
    tokens.destructiveForeground ?? tokens.primaryForeground, tokens.border, tokens.accent ?? tokens.primary,
  ]);
}
const accentSource = readFileSync(new URL('../../components/settings/tabs/SettingsAppearanceTab.tsx', import.meta.url), 'utf8');
const accentBlock = accentSource.slice(accentSource.indexOf('const ACCENT_COLORS'), accentSource.indexOf('const THEME_OPTIONS'));
const accents = [...accentBlock.matchAll(/value:\s*"([^"]+)"/g)].map((item) => item[1]);
const table = (name, values) => `    static final String[][] ${name} = {\n${values
  .map((row) => `            {${row.map((value) => JSON.stringify(value)).join(', ')}},`).join('\n')}\n    };\n`;
writeFileSync(new URL('../app/src/main/java/io/github/shmelsiniy/netcatty/android/UiThemes.java', import.meta.url),
  `package io.github.shmelsiniy.netcatty.android;\n\nfinal class UiThemes {\n${table('LIGHT', rows.light)}\n${table('DARK', rows.dark)}\n`
  + `    static final String[] ACCENTS = {${accents.map((value) => JSON.stringify(value)).join(', ')}};\n\n    private UiThemes() {}\n}\n`);
console.log(`light ${rows.light.length}, dark ${rows.dark.length}, accents ${accents.length}`);
