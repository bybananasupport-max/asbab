import { describe, it, expect } from "vitest";
import * as T from "../../.github/tukang/core.mjs";
import { pickModel } from "../../.github/tukang/agents/gemini.mjs";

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
  it("chooses the newest stable Gemini pro model", () => {
    expect(pickModel(["models/gemini-2.5-flash", "models/gemini-3-pro", "models/gemini-3.5-pro-preview", "models/gemini-2.5-pro"])).toBe("gemini-3-pro");
    expect(pickModel(["models/gemini-3-flash"])).toBe("gemini-3-flash");
  });
});
