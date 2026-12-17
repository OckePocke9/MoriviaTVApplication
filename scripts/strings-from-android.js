#!/usr/bin/env node
// Makes Morivia/Resources/Localizable.xcstrings from the Android app's strings.xml files, so both apps
// show the same texts in the same 47 languages. Keys stay the Android keys. Never edit the catalog by hand:
// change the Android strings and run  node scripts/strings-from-android.js
// Placeholders stay in Android's form (%1$s, %1$d, %%); L() in Design/Strings.swift fills them in.
// Plurals become plural variations with %lld, read with Lp().
const fs = require("fs");
const path = require("path");

const here = path.resolve(__dirname, "..");
const res = path.resolve(here, "../MoriviaTVAndroidTV/app/src/main/res");
const out = path.join(here, "Morivia/Resources/Localizable.xcstrings");

/** Android resource folder → Apple language code. */
function languageOf(dir) {
  if (dir === "values") return "en";
  const m = /^values-(.+)$/.exec(dir);
  if (!m) return null;
  const q = m[1];
  if (q === "b+sr+Latn") return "sr-Latn";
  if (/^v\d+$/.test(q)) return null; // values-v31 holds no texts
  const r = /^([a-z]{2,3})-r([A-Z]{2})$/.exec(q);
  if (r) return `${r[1]}-${r[2]}`;
  return /^[a-z]{2,3}$/.test(q) ? q : null;
}

function unescape(raw) {
  let s = raw.trim();
  if (s.length >= 2 && s.startsWith('"') && s.endsWith('"') && !s.endsWith('\\"')) s = s.slice(1, -1);
  s = s
    .replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
    .replace(/&#x([0-9a-fA-F]+);/g, (_, n) => String.fromCodePoint(parseInt(n, 16)))
    .replace(/&amp;/g, "&");
  return s.replace(/\\(u[0-9a-fA-F]{4}|.)/g, (_, c) => {
    if (c[0] === "u" && c.length === 5) return String.fromCharCode(parseInt(c.slice(1), 16));
    return { n: "\n", t: "\t", "'": "'", '"': '"', "@": "@", "?": "?", "\\": "\\" }[c] ?? c;
  });
}

function read(file) {
  const xml = fs.readFileSync(file, "utf8").replace(/<!--[\s\S]*?-->/g, "");
  const strings = {};
  const plurals = {};
  const untranslatable = new Set();
  for (const m of xml.matchAll(/<string\s+name="([^"]+)"([^>]*)>([\s\S]*?)<\/string>/g)) {
    strings[m[1]] = unescape(m[3]);
    if (/translatable="false"/.test(m[2])) untranslatable.add(m[1]);
  }
  for (const m of xml.matchAll(/<plurals\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/plurals>/g)) {
    const items = {};
    for (const i of m[2].matchAll(/<item\s+quantity="([a-z]+)"\s*>([\s\S]*?)<\/item>/g)) {
      items[i[1]] = unescape(i[2]).replace(/%(\d+\$)?d/g, (_, p) => `%${p ?? ""}lld`);
    }
    plurals[m[1]] = items;
  }
  return { strings, plurals, untranslatable };
}

const dirs = fs.readdirSync(res).filter((d) => fs.existsSync(path.join(res, d, "strings.xml")));
const languages = dirs.map((d) => [d, languageOf(d)]).filter(([, l]) => l);
const base = read(path.join(res, "values/strings.xml"));
const catalog = { sourceLanguage: "en", strings: {}, version: "1.0" };
const unit = (value) => ({ stringUnit: { state: "translated", value } });

for (const key of Object.keys(base.strings).sort()) {
  catalog.strings[key] = { extractionState: "manual", localizations: {} };
}
for (const key of Object.keys(base.plurals).sort()) {
  catalog.strings[key] = { extractionState: "manual", localizations: {} };
}

for (const [dir, lang] of languages.sort((a, b) => a[1].localeCompare(b[1]))) {
  const t = read(path.join(res, dir, "strings.xml"));
  for (const key of Object.keys(base.strings)) {
    if (lang !== "en" && base.untranslatable.has(key)) continue;
    const value = t.strings[key];
    if (value === undefined) continue;
    catalog.strings[key].localizations[lang] = unit(value);
  }
  for (const key of Object.keys(base.plurals)) {
    const items = t.plurals[key];
    if (!items) continue;
    const plural = {};
    for (const [q, v] of Object.entries(items)) plural[q] = unit(v);
    catalog.strings[key].localizations[lang] = { variations: { plural } };
  }
}

fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, JSON.stringify(catalog, null, 2) + "\n");
const missing = languages.length - 1;
console.log(`${Object.keys(catalog.strings).length} keys, ${languages.length} languages (${missing} besides English) → ${path.relative(here, out)}`);
console.log(languages.map(([, l]) => l).join(" "));
