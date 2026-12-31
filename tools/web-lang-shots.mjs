// Renders the built website in several languages with the language menu open, right to left
// included, and checks that nothing is wider than the screen, every page has its language, the
// links between them work and nobody is sent to another page without asking.
//   node tools/web-lang-shots.mjs http://localhost:8000/ web-check [address of web/ without the build]
import puppeteer from "puppeteer-core";

const [base, out, raw] = process.argv.slice(2);
const browser = await puppeteer.launch({
  executablePath: process.env.CHROME, headless: true, args: ["--no-sandbox"]
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = 0;

// [page's folder, width, height, open the menu]
const cases = [
  ["fr/", 412, 900, true], ["de/", 412, 900, false], ["ja/", 412, 900, false], ["ar/", 412, 900, true],
  ["ar/", 1366, 900, true], ["ar/", 1366, 900, false], ["uk/", 320, 700, true], ["ru/", 320, 700, false],
  ["de/", 320, 700, false], ["ko/", 844, 390, true], ["pl/", 1366, 900, false], ["ru/", 900, 900, false],
  ["tr/", 412, 900, false], ["it/", 412, 900, false], ["zh-CN/", 412, 900, false], ["", 1366, 900, true],
  ["", 320, 700, false], ["", 1366, 900, false], ["en/", 1366, 900, false]
];
for (const [dir, w, h, open] of cases) {
  const page = await browser.newPage();
  await page.setViewport({ width: w, height: h, deviceScaleFactor: 1 });
  await page.goto(base + dir, { waitUntil: "networkidle0" });
  await sleep(400);
  if (open) {
    await page.click("#langBtn");
    await sleep(900);
  }
  const info = await page.evaluate(() => {
    const m = document.getElementById("langMenu").getBoundingClientRect();
    return {
      lang: document.documentElement.lang, dir: document.documentElement.dir,
      h1: document.querySelector("h1").textContent.trim(),
      scrollW: document.documentElement.scrollWidth, innerW: innerWidth,
      menu: [Math.round(m.left), Math.round(m.right), Math.round(m.top), Math.round(m.bottom)],
      items: [...document.querySelectorAll("#langMenu [data-lang]")].map((b) => b.getBoundingClientRect().height)
    };
  });
  const lang = dir.replace("/", "") || "es";
  const problems = [];
  if (info.lang !== lang) problems.push(`expected ${lang}`);
  if (info.scrollW > info.innerW) problems.push(`wider than the screen: ${info.scrollW} > ${info.innerW}`);
  if (open && (info.menu[0] < 0 || info.menu[1] > info.innerW)) problems.push(`menu outside the screen: ${info.menu}`);
  if (open && info.items.some((x) => x < 44)) problems.push("menu rows under 44 px");
  if ((info.dir === "rtl") !== (lang === "ar")) problems.push(`direction ${info.dir}`);
  if (lang !== "es" && /Gestor de archivos/.test(info.h1)) problems.push("still in Spanish");
  console.log(`${lang} ${w}x${h} dir=${info.dir} menu=${info.menu} h1="${info.h1}" ${problems.join("; ") || "ok"}`);
  if (problems.length) failed++;
  const name = `${out}/lang_${lang}_${w}`;
  await page.screenshot({ path: `${name}${open ? "_menu" : ""}.png` });
  if (!open) {
    // Bring every section in first: they appear, and their images load, as they come near.
    await page.evaluate(async () => {
      for (let y = 0; y < document.documentElement.scrollHeight; y += 500) {
        scrollTo({ top: y, behavior: "instant" });
        await new Promise((r) => setTimeout(r, 60));
      }
      scrollTo({ top: 0, behavior: "instant" });
    });
    await sleep(400);
    await page.screenshot({ path: `${name}_full.png`, fullPage: true });
  }
  await page.close();
}

// Moving between languages, each time in a clean browser that reads the given languages.
async function check(name, languages, run) {
  const context = await browser.createBrowserContext();
  const page = await context.newPage();
  await page.evaluateOnNewDocument((l) => {
    Object.defineProperty(navigator, "languages", { get: () => l });
    Object.defineProperty(navigator, "language", { get: () => l[0] });
  }, languages);
  const at = () => page.evaluate(() => ({
    path: location.pathname, lang: document.documentElement.lang, offer: document.querySelector(".offer")?.lang || ""
  }));
  const go = async (address) => { await page.goto(address, { waitUntil: "load" }); await sleep(500); return at(); };
  const tap = async (selector) => {
    await page.click(selector);
    await sleep(1200);
    return at();
  };
  const problems = [];
  const expect = (got, path, lang, offer) => {
    const want = JSON.stringify({ path, lang, offer });
    if (JSON.stringify(got) !== want) problems.push(`expected ${want}, got ${JSON.stringify(got)}`);
  };
  try { await run({ page, go, tap, expect }); } catch (e) { problems.push(String(e)); }
  console.log(`${name}: ${problems.join("; ") || "ok"}`);
  if (problems.length) failed++;
  await context.close();
}
await check("a first visit is offered its language, not sent to it", ["en-US", "en"], async ({ go, tap, expect }) => {
  expect(await go(base), "/", "es", "en");
  expect(await tap(".offer a"), "/en/", "en", "");
  expect(await go(base), "/en/", "en", "");
});
await check("closing the offer keeps the page", ["fr-FR"], async ({ go, tap, expect }) => {
  expect(await go(base), "/", "es", "fr");
  expect(await tap(".offer button"), "/", "es", "");
  expect(await go(base), "/", "es", "");
});
await check("the menu goes to the language's address, and it is remembered", ["es-MX"], async ({ page, go, tap, expect }) => {
  expect(await go(base), "/", "es", "");
  await page.click("#langBtn");
  await sleep(900);
  expect(await tap('#langMenu [data-lang="ja"]'), "/ja/", "ja", "");
  expect(await go(base), "/ja/", "ja", "");
  // An address with a language always opens that language.
  expect(await go(base + "de/"), "/de/", "de", "ja");
  await page.click("#langBtn");
  await sleep(900);
  expect(await tap('#langMenu [data-lang="es"]'), "/", "es", "");
  expect(await go(base), "/", "es", "");
});
await check("old links with ?lang", ["es"], async ({ go, expect }) => {
  expect(await go(base + "?lang=pt"), "/pt-BR/", "pt-BR", "es");
});
if (raw) await check("web/ without the build", ["es"], async ({ page, go, tap, expect }) => {
  expect(await go(raw), "/", "es", "");
  expect(await go(raw + "?lang=ar"), "/", "ar", "");
  await page.click("#langBtn");
  await sleep(900);
  expect(await tap('#langMenu [data-lang="uk"]'), "/", "uk", "");
});

await browser.close();
process.exit(failed ? 1 : 0);
