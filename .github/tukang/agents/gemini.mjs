// Gemini through the Gemini API directly (works with any Gemini API key, including the free tier).
// Model: GEMINI_MODEL if set, otherwise the newest stable "pro" model the key can use (else the newest "flash").
const BASE = "https://generativelanguage.googleapis.com/v1beta";

export function pickModel(names) {
  const stable = names.map((n) => n.replace(/^models\//, "")).filter((n) => /^gemini-[\d.]+-(pro|flash)$/.test(n));
  const ver = (n) => n.match(/^gemini-([\d.]+)/)[1].split(".").map(Number);
  const newest = (list) => list.sort((a, b) => { const x = ver(a), y = ver(b); for (let i = 0; i < 3; i++) if ((x[i] || 0) !== (y[i] || 0)) return (y[i] || 0) - (x[i] || 0); return 0; })[0];
  return newest(stable.filter((n) => n.endsWith("-pro"))) || newest(stable.filter((n) => n.endsWith("-flash"))) || null;
}

export function create(env) {
  const key = env.GEMINI_API_KEY;
  if (!key) throw new Error("Secret GEMINI_API_KEY tiada dalam repo.");
  const headers = { "x-goog-api-key": key, "content-type": "application/json" };
  let model = env.GEMINI_MODEL || "";
  return {
    name: "Gemini",
    async model() {
      if (model) return model;
      const r = await fetch(`${BASE}/models?pageSize=1000`, { headers });
      if (!r.ok) throw new Error(`Gemini: senarai model gagal (${r.status}) ${(await r.text()).slice(0, 300)}`);
      model = pickModel(((await r.json()).models || []).filter((m) => (m.supportedGenerationMethods || []).includes("generateContent")).map((m) => m.name));
      if (!model) throw new Error("Gemini: tiada model pro atau flash yang boleh digunakan dengan key ini.");
      return model;
    },
    async ask({ system, prompt, maxTokens = 32000 }) {
      const m = await this.model();
      const body = { systemInstruction: { parts: [{ text: system }] }, contents: [{ role: "user", parts: [{ text: prompt }] }], generationConfig: { maxOutputTokens: maxTokens } };
      for (let attempt = 0; attempt < 3; attempt++) {
        const r = await fetch(`${BASE}/models/${m}:generateContent`, { method: "POST", headers, body: JSON.stringify(body) });
        if (r.status === 429 || r.status >= 500) { await new Promise((res) => setTimeout(res, 15000 * (attempt + 1))); continue; }
        const j = await r.json();
        if (!r.ok) throw new Error(`Gemini ${r.status}: ${JSON.stringify(j).slice(0, 400)}`);
        const parts = j.candidates?.[0]?.content?.parts || [];
        const u = j.usageMetadata || {};
        return { text: parts.filter((p) => !p.thought).map((p) => p.text || "").join(""), i: u.promptTokenCount || 0, o: (u.candidatesTokenCount || 0) + (u.thoughtsTokenCount || 0) };
      }
      throw new Error("Gemini sibuk atau had kadar dicapai selepas 3 cubaan.");
    },
  };
}
