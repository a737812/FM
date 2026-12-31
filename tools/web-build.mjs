// Builds the website from web/: one real page per language, so search engines can index each one.
//   node tools/web-build.mjs [output folder, _site by default] [--strict]
// web/index.html is the Spanish page and the template; web/i18n/<code>.js has the other languages.
// It stops if a language lacks a text, has one that is not used, or a page links to a file that is
// not there (without --strict, missing videos and high resolution screenshots only give a warning).
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const SITE = "https://uamo11.github.io/OpenManager/";
const REPO = "https://github.com/uamo11/OpenManager";
const LOCALES = {
  es: "es_ES", en: "en_US", zh: "zh_CN", ru: "ru_RU", pt: "pt_BR", id: "id_ID", vi: "vi_VN", fr: "fr_FR",
  de: "de_DE", it: "it_IT", ja: "ja_JP", ko: "ko_KR", tr: "tr_TR", pl: "pl_PL", uk: "uk_UA", ar: "ar_AR"
};
const RTL = new Set(["ar"]);
// Who has none of our languages gets the English page.
const X_DEFAULT = "en";

const web = path.join(path.dirname(fileURLToPath(import.meta.url)), "..", "web");
const args = process.argv.slice(2);
const strict = args.includes("--strict");
const out = path.resolve(args.find((a) => !a.startsWith("--")) || "_site");
if (!path.relative(out, web).startsWith("..")) throw new Error(`${out} contains web/`);

const errors = [];
const warnings = new Set();
function stop() {
  if (!errors.length) return;
  for (const e of errors) console.error("error: " + e);
  process.exit(1);
}

const source = fs.readFileSync(path.join(web, "index.html"), "utf8");
const attr = (tag, name) => (tag.match(new RegExp(`\\s${name}="([^"]*)"`)) || [])[1];
const escText = (s) => s.replace(/&(?!#?\w+;)/g, "&amp;");
const escAttr = (s) => escText(s).replace(/"/g, "&quot;").replace(/</g, "&lt;");
const plain = (s) => s.replace(/<[^>]+>/g, "").replace(/&quot;/g, '"').replace(/&lt;/g, "<").replace(/&amp;/g, "&");

// The languages, their codes and their folders are those of the page's own menu.
const langs = [...source.matchAll(/<a [^>]*\sdata-lang="[^"]+"[^>]*>/g)].map(([tag]) => ({
  key: attr(tag, "data-lang"), code: attr(tag, "lang"), dir: attr(tag, "href").replace(/^\.\//, "")
}));
const url = (lang) => SITE + lang.dir;

// Every translatable place: the text of an element, or its aria-label (and title), alt or content.
const TEXT = /<(\w+)([^>]*?\sdata-i18n="(\w+)"[^>]*)>([\s\S]*?)<\/\1>/g;
const ATTR = /<\w+[^>]*?\sdata-i18n-(label|alt|content)="(\w+)"[^>]*>/g;
const ATTR_NAMES = { label: ["aria-label", "title"], alt: ["alt"], content: ["content"] };

const spanish = {};
function learn(key, text) {
  if (key in spanish && spanish[key] !== text) errors.push(`web/index.html: "${key}" has two texts`);
  spanish[key] = text;
}
for (const [, tag, , key, text] of source.matchAll(TEXT)) {
  if (text.includes(`<${tag}`)) errors.push(`web/index.html: "${key}" has a <${tag}> inside its <${tag}>`);
  learn(key, text);
}
for (const [tag, kind, key] of source.matchAll(ATTR)) learn(key, attr(tag, ATTR_NAMES[kind][0]));
const marked = (source.match(/\sdata-i18n(-\w+)?="/g) || []).length;
const found = [...source.matchAll(TEXT)].length + [...source.matchAll(ATTR)].length;
if (marked !== found) errors.push(`web/index.html: ${marked} texts marked for translation, ${found} understood`);

const texts = { es: spanish };
const tagsOf = (s) => (s.match(/<\/?\w+/g) || []).join(" ");
for (const { key: lang } of langs) {
  if (!LOCALES[lang]) errors.push(`${lang}: not in LOCALES`);
  if (lang === "es") continue;
  const file = path.join(web, "i18n", lang + ".js");
  if (!fs.existsSync(file)) { errors.push(`${lang}: web/i18n/${lang}.js is missing`); continue; }
  const match = fs.readFileSync(file, "utf8").match(/^omLang\("(\w+)", (\{[\s\S]*\})\);\s*$/);
  if (!match || match[1] !== lang) { errors.push(`${lang}: web/i18n/${lang}.js is not omLang("${lang}", {…});`); continue; }
  const dict = (texts[lang] = JSON.parse(match[2]));
  for (const key of Object.keys(spanish)) {
    if (typeof dict[key] !== "string" || !dict[key].trim()) errors.push(`${lang}: "${key}" is missing`);
    else if (tagsOf(dict[key]) !== tagsOf(spanish[key])) errors.push(`${lang}: "${key}" has other tags than the Spanish text`);
  }
  for (const key of Object.keys(dict)) if (!(key in spanish)) errors.push(`${lang}: "${key}" is not used in the page`);
}
stop();

const version = (source.match(/<span id="ver">([^<]*)</) || [])[1] || "";
const size = (source.match(/<b id="apkSize">~?([^<]*)</) || [])[1];
const apk = /^v\d+(\.\d+)+$/.test(version)
  ? `${REPO}/releases/download/${version}/OpenManager-${version}-release.apk`
  : `${REPO}/releases/latest`;

function structuredData(lang, t) {
  const software = {
    "@type": "SoftwareApplication",
    "@id": SITE + "#app",
    name: "OpenManager",
    description: plain(t.desc),
    url: url(lang),
    image: SITE + "icons/icon-512.png",
    applicationCategory: "UtilitiesApplication",
    operatingSystem: "Android 6.0+",
    softwareVersion: version.replace(/^v/, ""),
    fileSize: size,
    downloadUrl: apk,
    installUrl: REPO + "/releases/latest",
    releaseNotes: REPO + "/releases/latest",
    license: "https://www.gnu.org/licenses/gpl-3.0.html",
    isAccessibleForFree: true,
    offers: { "@type": "Offer", price: "0", priceCurrency: "USD" },
    featureList: [...source.matchAll(/data-i18n="(f\w+_t)"/g)].map((m) => plain(t[m[1]])),
    screenshot: ["01_home_dark", "13_apk_dialog", "65_smali", "60_plugins", "61_opencode", "62_mcp", "64_connections"]
      .map((n) => `${SITE}screenshots/${n}.webp`),
    author: { "@type": "Person", name: "uamo11", url: "https://github.com/uamo11" },
    sameAs: REPO
  };
  const site = {
    "@type": "WebSite", "@id": SITE + "#website", name: "OpenManager", url: SITE, inLanguage: langs.map((l) => l.code)
  };
  const faq = {
    "@type": "FAQPage", "@id": url(lang) + "#faq", inLanguage: lang.code,
    mainEntity: Object.keys(spanish).filter((k) => /^q\d+$/.test(k)).map((q) => ({
      "@type": "Question", name: plain(t[q]),
      acceptedAnswer: { "@type": "Answer", text: plain(t["a" + q.slice(1)]) }
    }))
  };
  return JSON.stringify({ "@context": "https://schema.org", "@graph": [software, site, faq] }).replace(/</g, "\\u003c");
}

// The Spanish page is also the site's address: ?lang=fr (old links) and a language picked in the
// menu on an earlier visit lead to that language, but only when the address was typed or saved. Who
// comes from a link or a search result, and any crawler, gets the page they asked for.
function homeScript() {
  const dirs = {};
  for (const l of langs) if (l.dir) dirs[l.key] = dirs[l.code] = l.dir;
  return `<script>(function(){try{var d=${JSON.stringify(dirs)},q=new URLSearchParams(location.search).get("lang"),` +
    `n=performance.getEntriesByType("navigation")[0],` +
    `l=q||(!document.referrer&&n&&n.type==="navigate"&&localStorage.getItem("om_lang_pick"));` +
    `if(l&&d.hasOwnProperty(l))location.replace(d[l]+location.hash)}catch(e){}})()</script>`;
}

function head(lang, t) {
  const image = `${SITE}icons/social-${lang.key === "es" ? "es" : "en"}.jpg`;
  const meta = (kind, name, value) => `<meta ${kind}="${name}" content="${escAttr(value)}">`;
  const alternate = (code, l) => `<link rel="alternate" hreflang="${code}" href="${url(l)}">`;
  return [
    `<link rel="canonical" href="${url(lang)}">`,
    ...langs.map((l) => alternate(l.code, l)),
    alternate("x-default", langs.find((l) => l.key === X_DEFAULT)),
    meta("property", "og:type", "website"),
    meta("property", "og:site_name", "OpenManager"),
    meta("property", "og:locale", LOCALES[lang.key]),
    ...langs.filter((l) => l !== lang).map((l) => meta("property", "og:locale:alternate", LOCALES[l.key])),
    meta("property", "og:url", url(lang)),
    meta("property", "og:title", plain(t.title)),
    meta("property", "og:description", plain(t.desc)),
    meta("property", "og:image", image),
    meta("property", "og:image:type", "image/jpeg"),
    meta("property", "og:image:width", "1200"),
    meta("property", "og:image:height", "630"),
    meta("name", "twitter:card", "summary_large_image"),
    meta("name", "twitter:title", plain(t.title)),
    meta("name", "twitter:description", plain(t.desc)),
    meta("name", "twitter:image", image),
    meta("name", "twitter:image:alt", plain(t.og_alt)),
    `<script type="application/ld+json">${structuredData(lang, t)}</script>`
  ].map((line) => "  " + line).join("\n");
}

const hash = (file) => crypto.createHash("sha256").update(fs.readFileSync(path.join(web, file))).digest("hex").slice(0, 8);
function replaceOnce(html, from, to) {
  if (html.split(from).length !== 2) throw new Error(`web/index.html: expected once: ${from}`);
  return html.replace(from, () => to);
}

function page(lang) {
  const t = texts[lang.key];
  const root = lang.dir ? "../" : "";
  let html = source;
  html = html.replace(TEXT, (_, tag, attrs, key) => `<${tag}${attrs}>${escText(t[key])}</${tag}>`);
  html = html.replace(ATTR, (tag, kind, key) => {
    for (const name of ATTR_NAMES[kind]) tag = tag.replace(new RegExp(`(\\s${name}=")[^"]*"`), (_, start) => start + escAttr(t[key]) + '"');
    return tag;
  });
  html = html.replace(/\sdata-i18n(-\w+)?="\w+"/g, "");
  html = replaceOnce(html, '<html lang="es">', `<html lang="${lang.code}" dir="${RTL.has(lang.key) ? "rtl" : "ltr"}" data-root="${root}">`);
  html = replaceOnce(html, html.match(/ *<!-- build:head[^>]*-->/)[0], head(lang, t));
  if (!lang.dir) html = replaceOnce(html, '<meta charset="UTF-8">', '<meta charset="UTF-8">\n  ' + homeScript());

  // The menu: the flag on its button and the mark on this language.
  const flag = html.match(new RegExp(`data-lang="${lang.key}"[^>]*><svg[^>]*><use href="(#flag-\\w+)"`))[1];
  html = html.replace(/(id="langBtn"[\s\S]*?<use href=")#flag-\w+/, (_, start) => start + flag);
  html = html.replace(/aria-checked="\w+" data-lang="(\w+)"/g, (_, key) => `aria-checked="${key === lang.key}" data-lang="${key}"`);
  if (lang.key !== "es") {
    html = html.replace(/(poster|promo)-es-/g, "$1-en-");
    // The app in the page's language, or in English when the app is not fully translated to it.
    const bar = html.match(/<div class="seg wide langbar"[\s\S]*?<\/div>/)[0];
    const tabs = [...bar.matchAll(/<button [^>]*>/g)].map((m) => m[0]);
    const tab = tabs.find((b) => attr(b, "lang") === lang.code) || tabs.find((b) => attr(b, "lang") === "en");
    html = html.replace(bar, () => bar.replace(/aria-selected="true"/, 'aria-selected="false"')
      .replace(tab, () => tab.replace('aria-selected="false"', 'aria-selected="true"')));
    const shot = (b) => attr(b, "data-src").replace(/^.*\//, "");
    html = html.replace(/<img id="langShot"[^>]*>/, (img) => img.replaceAll(shot(tabs[0]), shot(tab)));
  }

  html = html.replace(/(style\.css|app\.js)\?v=\w+/g, (_, file) => `${file}?v=${hash(file)}`);
  if (root) {
    const local = (u) => (/^(https?:|#|data:)/.test(u) ? u : root + u.replace(/^\.\//, ""));
    html = html.replace(/(\s(?:src|href|data-src)=")([^"]*)"/g, (_, start, u) => start + local(u) + '"');
    html = html.replace(/(\s(?:srcset|imagesrcset)=")([^"]*)"/g, (_, start, set) => start + set.split(", ").map(local).join(", ") + '"');
  }
  return html;
}

fs.rmSync(out, { recursive: true, force: true });
fs.cpSync(web, out, { recursive: true, filter: (f) => path.relative(web, f) !== "i18n" });
for (const lang of langs) {
  fs.mkdirSync(path.join(out, lang.dir), { recursive: true });
  fs.writeFileSync(path.join(out, lang.dir, "index.html"), page(lang));
}

const today = new Date().toISOString().slice(0, 10);
const alternates = [...langs.map((l) => [l.code, l]), ["x-default", langs.find((l) => l.key === X_DEFAULT)]]
  .map(([code, l]) => `    <xhtml:link rel="alternate" hreflang="${code}" href="${url(l)}"/>`).join("\n");
fs.writeFileSync(path.join(out, "sitemap.xml"), `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">
${langs.map((l) => `  <url>\n    <loc>${url(l)}</loc>\n    <lastmod>${today}</lastmod>\n${alternates}\n  </url>`).join("\n")}
</urlset>
`);
// Crawlers only read the robots.txt at the root of the host; this one is for the day the site has
// its own domain, and for the tools that check a site by its address.
fs.writeFileSync(path.join(out, "robots.txt"), `User-agent: *\nAllow: /\n\nSitemap: ${SITE}sitemap.xml\n`);

// Read the pages back: every file they name has to be there, and nothing may be left in Spanish.
for (const lang of langs) {
  const file = path.join(out, lang.dir, "index.html");
  const html = fs.readFileSync(file, "utf8");
  const refs = [...html.matchAll(/\s(?:src|href|data-src|srcset|imagesrcset)="([^"]*)"/g)]
    .flatMap((m) => m[1].split(", ").map((u) => u.split(" ")[0]))
    // The pickers' high resolution files are named by app.js.
    .concat([...html.matchAll(/data-src="([^"]*)"/g)].map((m) => m[1].replace("screenshots/", "screenshots/hd/")))
    .concat([...html.matchAll(/content="(https:[^"]*)"/g)].map((m) => m[1]).filter((u) => u.startsWith(SITE)))
    .map((u) => (u.startsWith(SITE) ? path.join(out, u.slice(SITE.length) || ".") : u));
  for (const ref of new Set(refs)) {
    if (/^(https?:|#|data:)/.test(ref)) {
      if (ref.length > 1 && ref[0] === "#" && !html.includes(`id="${ref.slice(1)}"`)) errors.push(`${lang.key}: no ${ref} in the page`);
      continue;
    }
    const target = path.resolve(path.dirname(file), ref.replace(/[?#].*$/, ""));
    if (fs.existsSync(target)) continue;
    const name = path.relative(out, target);
    if (!strict && /^(video|screenshots\/hd)\//.test(name)) warnings.add(name);
    else errors.push(`${lang.key}: ${name} does not exist`);
  }
  if (lang.key !== "es") {
    for (const [key, text] of Object.entries(spanish)) {
      if (text.length > 25 && texts[lang.key][key] !== text && html.includes(`>${text}<`)) errors.push(`${lang.key}: "${key}" is still in Spanish`);
    }
  }
}
stop();
if (warnings.size) console.warn(`warning: ${warnings.size} files are not there yet: ${[...warnings].join(", ")}`);
console.log(`${langs.length} pages in ${out}, ${Object.keys(spanish).length} texts each, version ${version}`);
