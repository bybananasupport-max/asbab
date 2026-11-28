import { describe, it, expect } from "vitest";
import * as T from "../../.github/tukang/core.mjs";
import { pickModel, chain, withFallback, create } from "../../.github/tukang/agents/gemini.mjs";

describe("tukang agent (Phase 7.2, option C)", () => {
  it("never touches forbidden files, .github, or paths outside the repo", () => {
    for (const p of ["CLAUDE.md", "AGENTS.md", "GEMINI.md", "app/www/upgrade.js", "app/test/upgrade.test.js", ".github/workflows/tukang.yml", ".github/tukang/run.mjs", "../x", "/CLAUDE.md"])
      expect(T.forbidden(p), p).toBe(true);
    expect(T.forbidden("app/www/views.js")).toBe(false);
    const r = T.checkEdits([{ path: "app/www/app.js", content: "x" }, { path: ".github/workflows/android.yml", content: "x" }]);
    expect(r).toMatchObject({ ok: false, blocked: [".github/workflows/android.yml"] });
    expect(r.allowed.map((f) => f.path)).toEqual(["app/www/app.js"]);
  });
  it("reads the request from the issue Asbab opened, and fixes from comments", () => {
    const body = "Tolong laksanakan.\n- Tahap risiko: **tinggi**.\n- Kerja dalam branch `asbab/minta-ab12` dan buka pull request.\n(Permintaan Asbab #ab12)";
    expect(T.parseIssue(body)).toMatchObject({ id: "ab12", branch: "asbab/minta-ab12", risk: "tinggi" });
    expect(T.parseFix("/tukang pembetulan\n\nButang terlalu kecil")).toBe("Butang terlalu kecil");
    expect(T.parseFix("bukan arahan")).toBe("");
  });
  it("parses picked files and edits", () => {
    expect(T.parsePick('["app/www/app.js","tiada.js","../x"]', ["app/www/app.js"])).toEqual(["app/www/app.js"]);
    const p = T.parseFiles("RANCANGAN: x\nRINGKASAN: Tambah butang\n=== FILE: app/www/a.js ===\nconst a = 1;\n=== END FILE ===");
    expect(p).toEqual({ files: [{ path: "app/www/a.js", content: "const a = 1;\n" }], summary: "Tambah butang" });
  });
  it("tests what changed: unit tests always, syntax for web files, Gradle for Android code", () => {
    expect(T.testPlan(["app/www/app.js"]).map((s) => s.name)).toEqual(["Ujian unit (npm test)", "Semak sintaks app/www/app.js"]);
    expect(T.testPlan(["app/android/app/src/main/java/com/bybanana/asbab/Overlay.kt"]).pop().cmd).toContain("gradlew");
    expect(T.MAX_ROUNDS).toBe(3);
  });
  it("reports failures in Malay and marks the builder's cost", () => {
    const rep = T.failureReport([{ failedStep: "Ujian unit (npm test)", error: "1 failed" }, { blocked: ["CLAUDE.md"] }, { noFiles: true }]);
    expect(rep).toContain("berhenti selepas 3 pusingan");
    expect(rep).toContain("Cuba ubah fail dilarang: CLAUDE.md");
    expect(T.costMarker({ i: 10, o: 5 }, "gemini-x")).toBe('<!-- asbab-kos {"i":10,"o":5,"model":"gemini-x"} -->');
  });
  const NAMES = ["models/gemini-2.5-flash", "models/gemini-3-pro", "models/gemini-3.5-pro-preview", "models/gemini-2.5-pro",
    "models/gemini-3-flash", "models/gemini-3.5-flash-preview", "models/gemini-2.5-flash-lite", "models/gemini-3-flash-lite"];
  const busyErr = (status) => Object.assign(new Error(`HTTP ${status}`), { status });

  it("defaults to the newest stable Flash model, never Pro or preview", () => {
    expect(pickModel(NAMES)).toBe("gemini-3-flash");
    expect(pickModel(["models/gemini-3-pro", "models/gemini-3-flash-lite"])).toBe("gemini-3-flash-lite");
    expect(pickModel(["models/gemini-3-pro"])).toBe(null);
  });

  it("falls back Pro -> Flash -> Flash-Lite, and Flash -> Flash-Lite", () => {
    expect(chain("gemini-3-pro", NAMES)).toEqual(["gemini-3-pro", "gemini-3-flash", "gemini-3-flash-lite"]);
    expect(chain("gemini-3-flash", NAMES)).toEqual(["gemini-3-flash", "gemini-3-flash-lite"]);
    expect(chain("gemini-3-flash-lite", NAMES)).toEqual(["gemini-3-flash-lite"]);
  });

  it("retries a busy model 3 times with growing waits, then the next model", async () => {
    const calls = [], waits = [];
    const r = await withFallback(["gemini-3-flash", "gemini-3-flash-lite"], async (m) => { calls.push(m); if (m === "gemini-3-flash") throw busyErr(503); return "ok"; },
      { sleep: async (ms) => waits.push(ms) });
    expect(r).toEqual({ value: "ok", model: "gemini-3-flash-lite", switches: ["gemini-3-flash sibuk (HTTP 503)"] });
    expect(calls).toEqual(["gemini-3-flash", "gemini-3-flash", "gemini-3-flash", "gemini-3-flash", "gemini-3-flash-lite"]);
    expect(waits).toEqual([10000, 20000, 40000]);
  });

  it("a busy Pro model set in GEMINI_MODEL goes to Flash, then Flash-Lite, before failing", async () => {
    const calls = [];
    const busy = new Set(["gemini-3-pro", "gemini-3-flash"]);
    const r = await withFallback(chain("gemini-3-pro", NAMES), async (m) => { calls.push(m); if (busy.has(m)) throw busyErr(m === "gemini-3-pro" ? 429 : 503); return m; }, { sleep: async () => {} });
    expect(r.model).toBe("gemini-3-flash-lite");
    expect(r.switches).toEqual(["gemini-3-pro sibuk (HTTP 429)", "gemini-3-flash sibuk (HTTP 503)"]);
    expect(calls.filter((m) => m === "gemini-3-pro")).toHaveLength(4);
    expect(calls.filter((m) => m === "gemini-3-flash")).toHaveLength(4);

    busy.add("gemini-3-flash-lite");
    const err = await withFallback(chain("gemini-3-pro", NAMES), async (m) => { if (busy.has(m)) throw busyErr(503); }, { sleep: async () => {} }).catch((e) => e);
    expect(err.status).toBe(503);
    expect(err.switches).toHaveLength(3);
    expect(err.message).toContain("semua model");
  });

  it("does not retry other errors", async () => {
    let n = 0;
    const err = await withFallback(["gemini-3-flash", "gemini-3-flash-lite"], async () => { n++; throw busyErr(400); }, { sleep: async () => {} }).catch((e) => e);
    expect(err.status).toBe(400);
    expect(n).toBe(1);
  });

  it("the agent reports which models answered, for the issue", async () => {
    const list = { models: NAMES.map((name) => ({ name, supportedGenerationMethods: ["generateContent"] })) };
    const fetchFn = async (url) => {
      const res = (status, body) => ({ ok: status < 300, status, json: async () => body, text: async () => JSON.stringify(body) });
      if (url.endsWith("pageSize=1000")) return res(200, list);
      if (url.includes("gemini-3-pro:")) return res(503, { error: { code: 503, status: "UNAVAILABLE" } });
      return res(200, { candidates: [{ content: { parts: [{ text: "siap" }] } }], usageMetadata: { promptTokenCount: 5, candidatesTokenCount: 2 } });
    };
    const agent = create({ GEMINI_API_KEY: "x", GEMINI_MODEL: "gemini-3-pro" }, { fetchFn, sleep: async () => {} });
    const out = await agent.ask({ system: "s", prompt: "p" });
    expect(out).toEqual({ text: "siap", i: 5, o: 2 });
    expect(agent.report.main).toBe("gemini-3-pro");
    expect([...agent.report.used]).toEqual(["gemini-3-flash"]);
    const line = T.modelLine(agent.report);
    expect(line).toContain("**Model:** gemini-3-pro (tidak menjawab)");
    expect(line).toContain("**Model sandaran yang digunakan:** gemini-3-flash");
    expect(line).toContain("gemini-3-pro sibuk (HTTP 503)");
    expect(T.successComment("u", "s", 1, { i: 1, o: 1 }, agent.report)).toContain("gemini-3-flash");
    expect(T.failureReport([{ noFiles: true }], agent.report)).toContain("**Model:** gemini-3-pro");
    expect(T.modelLine({ main: "gemini-3-flash", used: new Set(["gemini-3-flash"]), switches: [] })).toBe("**Model:** gemini-3-flash");
  });
});
