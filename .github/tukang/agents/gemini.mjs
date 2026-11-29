// Gemini through the Gemini API directly (works with any Gemini API key, including the free tier).
// Model: GEMINI_MODEL if set (for example a Pro model), otherwise the newest stable Flash model (not preview).
// Busy (503) or rate limited (429): wait longer each time and retry 3 times, then a lighter model:
// Pro -> Flash -> Flash-Lite (Flash -> Flash-Lite). Only after that is the request reported as failed.
const BASE = "https://generativelanguage.googleapis.com/v1beta";

export const BUSY = new Set([429, 500, 502, 503, 504]);
export const DELAYS_MS = [10_000, 20_000, 40_000];

const strip = (n) => String(n).replace(/^models\//, "");
const ver = (n) => (n.match(/^gemini-([\d.]+)/) || [, "0"])[1].split(".").map(Number);
const newest = (list) => [...list].sort((a, b) => { const x = ver(a), y = ver(b); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (y[i] || 0) - (x[i] || 0); return 0; })[0] || null;
const stable = (names, kind) => names.map(strip).filter((n) => new RegExp(`^gemini-[\\d.]+-${kind}$`).test(n));

/** 0 = Pro (or anything else), 1 = Flash, 2 = Flash-Lite. */
export const tier = (m) => (/flash-lite/.test(m) ? 2 : /flash/.test(m) ? 1 : 0);

/** Default model: the newest stable Flash (not Pro, not preview); else the newest stable Flash-Lite. */
export function pickModel(names) {
  return newest(stable(names, "flash")) || newest(stable(names, "flash-lite"));
}

/** Models to try in order: the chosen one, then the newest stable Flash and Flash-Lite that are lighter. */
export function chain(model, names) {
  const t = tier(model);
  const flash = newest(stable(names, "flash"));
  const lite = newest(stable(names, "flash-lite"));
  return [...new Set([model, t < 1 ? flash : null, t < 2 ? lite : null].filter(Boolean))];
}

/**
 * Calls call(model) down the chain. A busy status is retried after each delay; other errors stop at once.
 * Returns { value, model, switches }; when every model stays busy, throws the last error with .switches.
 */
export async function withFallback(models, call, { delays = DELAYS_MS, sleep = (ms) => new Promise((r) => setTimeout(r, ms)), log = () => {} } = {}) {
  const switches = [];
  let last = null;
  for (const m of models) {
    for (let attempt = 0; ; attempt++) {
      try {
        return { value: await call(m), model: m, switches };
      } catch (e) {
        if (!BUSY.has(e.status)) { e.switches = switches; throw e; }
        last = e;
        if (attempt < delays.length) { log(`${m}: HTTP ${e.status}, cuba semula dalam ${delays[attempt] / 1000}s`); await sleep(delays[attempt]); continue; }
        switches.push(`${m} sibuk (HTTP ${e.status})`);
        break;
      }
    }
  }
  last.switches = switches;
  last.message = `Gemini sibuk atau had kadar dicapai untuk semua model (${switches.join("; ")}). ${last.message}`;
  throw last;
}

export function create(env, { fetchFn = fetch, sleep } = {}) {
  const key = env.GEMINI_API_KEY;
  if (!key) throw new Error("Secret GEMINI_API_KEY tiada dalam repo.");
  const headers = { "x-goog-api-key": key, "content-type": "application/json" };
  const chosen = strip(env.GEMINI_MODEL || "");
  let models = null;
  // What happened, for the issue report: the main model, every model that answered, and each switch.
  const report = { main: "", used: new Set(), switches: [] };
  return {
    name: "Gemini",
    report,
    async model() {
      if (models) return models[0];
      let names = [];
      const r = await fetchFn(`${BASE}/models?pageSize=1000`, { headers });
      if (r.ok) names = ((await r.json()).models || []).filter((m) => (m.supportedGenerationMethods || []).includes("generateContent")).map((m) => strip(m.name));
      else if (!chosen) throw new Error(`Gemini: senarai model gagal (${r.status}) ${(await r.text()).slice(0, 300)}`);
      const main = chosen || pickModel(names);
      if (!main) throw new Error("Gemini: tiada model Flash stabil yang boleh digunakan dengan key ini.");
      models = chain(main, names);
      report.main = main;
      return main;
    },
    async ask({ system, prompt, maxTokens = 32000 }) {
      await this.model();
      const body = JSON.stringify({ systemInstruction: { parts: [{ text: system }] }, contents: [{ role: "user", parts: [{ text: prompt }] }], generationConfig: { maxOutputTokens: maxTokens } });
      const call = async (m) => {
        const r = await fetchFn(`${BASE}/models/${m}:generateContent`, { method: "POST", headers, body });
        const text = await r.text();
        if (!r.ok) throw Object.assign(new Error(`Gemini ${m} HTTP ${r.status}: ${text.slice(0, 400)}`), { status: r.status });
        const j = JSON.parse(text);
        const parts = j.candidates?.[0]?.content?.parts || [];
        const u = j.usageMetadata || {};
        return { text: parts.filter((p) => !p.thought).map((p) => p.text || "").join(""), i: u.promptTokenCount || 0, o: (u.candidatesTokenCount || 0) + (u.thoughtsTokenCount || 0) };
      };
      try {
        const r = await withFallback(models, call, { log: (s) => console.log(s), ...(sleep ? { sleep } : {}) });
        report.used.add(r.model);
        for (const s of r.switches) if (!report.switches.includes(s)) report.switches.push(s);
        return r.value;
      } catch (e) {
        for (const s of e.switches || []) if (!report.switches.includes(s)) report.switches.push(s);
        throw e;
      }
    },
  };
}
