import { readFileSync, readdirSync, writeFileSync, mkdirSync } from 'node:fs';

const strict = process.argv.includes('--strict');
const update = process.argv.includes('--update');
const root = new URL('./app/src/main/', import.meta.url);
const javaRoot = new URL('java/io/github/shmelsiniy/netcatty/android/', root);
const assetRoot = new URL('assets/terminal/', root);
const dictionaryUrl = new URL('assets/i18n/ru.json', root);
const keys = new Map();
const failures = [];

function literal(source, start) {
  const quote = source[start];
  let value = '';
  for (let i = start + 1; i < source.length; i++) {
    const char = source[i];
    if (char === quote) return { value, end: i + 1 };
    if (char !== '\\') {
      value += char;
      continue;
    }
    const next = source[++i];
    if (next === 'u') {
      value += String.fromCharCode(parseInt(source.slice(i + 1, i + 5), 16));
      i += 4;
    } else value += { n: '\n', t: '\t', r: '\r' }[next] ?? next;
  }
  throw new Error('Unterminated literal');
}

function skip(source, index) {
  while (/\s/.test(source[index])) index++;
  return index;
}

function collect(name, source, pattern, quotes) {
  for (const match of source.matchAll(pattern)) {
    let index = skip(source, match.index + match[0].length);
    if (!quotes.includes(source[index])) continue;
    let key = '';
    for (;;) {
      const part = literal(source, index);
      key += part.value;
      index = skip(source, part.end);
      if (source[index] !== '+') break;
      index = skip(source, index + 1);
      if (!quotes.includes(source[index])) {
        failures.push(`${name}: non-literal concatenation in a translation key starting "${key}"`);
        break;
      }
    }
    if (!keys.has(key)) keys.set(key, name);
  }
}

for (const name of readdirSync(javaRoot).filter((file) => file.endsWith('.java') && file !== 'Tr.java')) {
  collect(name, readFileSync(new URL(name, javaRoot), 'utf8'), /\bTr\.(?:t|f|n)\(/g, ['"']);
}
for (const name of readdirSync(assetRoot).filter((file) => file.endsWith('.js') && file !== 'desktop-themes.js')) {
  collect(name, readFileSync(new URL(name, assetRoot), 'utf8'), /(?<![\w.])tr\(/g, ["'", '"']);
}

let dictionary = {};
try {
  dictionary = JSON.parse(readFileSync(dictionaryUrl, 'utf8'));
} catch (error) {
  if (!update) failures.push(`ru.json: ${error.message}`);
}

if (update) {
  for (const key of keys.keys()) dictionary[key] ??= '';
  mkdirSync(new URL('./', dictionaryUrl), { recursive: true });
  writeFileSync(dictionaryUrl, `${JSON.stringify(dictionary, null, 2)}\n`);
}

const specifiers = (value) => {
  let position = 0;
  return [...value.matchAll(/%(?:(\d+)\$)?[-#+0,(]*\d*(?:\.\d+)?([a-zA-Z%])/g)]
    .filter((match) => match[2] !== '%' && match[2] !== 'n')
    .map((match) => `${match[1] ?? ++position}${match[2]}`)
    .sort()
    .join(',');
};

let empty = 0;
for (const [key, name] of keys) {
  if (!Object.hasOwn(dictionary, key)) failures.push(`${name}: missing from ru.json: ${JSON.stringify(key)}`);
  else if (!dictionary[key]) {
    empty++;
    if (strict) failures.push(`${name}: empty translation: ${JSON.stringify(key)}`);
  } else if (specifiers(key) !== specifiers(dictionary[key])) {
    failures.push(`ru.json: format specifiers differ for ${JSON.stringify(key)}`);
  }
}
const unused = Object.keys(dictionary).filter((key) => !keys.has(key));

for (const failure of failures) console.error(failure);
for (const key of unused) console.warn(`unused key: ${JSON.stringify(key)}`);
console.log(`${keys.size} keys, ${empty} empty, ${unused.length} unused, ${failures.length} failures`);
process.exit(failures.length ? 1 : 0);
